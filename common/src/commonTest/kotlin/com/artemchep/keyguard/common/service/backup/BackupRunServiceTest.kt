package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.LockReason
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.session.VaultSessionLocker
import com.artemchep.keyguard.common.service.vault.SessionReadRepository
import com.artemchep.keyguard.common.service.vault.testDomainSessionAccess
import com.artemchep.keyguard.common.service.vault.testVaultSession
import com.artemchep.keyguard.common.usecase.ClearVaultSession
import com.artemchep.keyguard.common.usecase.GetVaultLockAfterTimeout
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.feature.localization.TextHolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

class BackupRunServiceTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `cancelling run clears in-memory current run`() = runTest {
        val repository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(),
            json = json,
        )
        val service = service(
            repository = repository,
            scope = backgroundScope,
        )
        val progressReported = CompletableDeferred<Unit>()

        val job = backgroundScope.launch {
            service.runManual(
                progressReporter = BackupProgressReporter {
                    progressReported.complete(Unit)
                    awaitCancellation()
                },
            )
        }

        progressReported.await()
        assertNotNull(repository.getStatus().first().currentRun)

        job.cancelAndJoin()

        assertEquals(null, repository.getStatus().first().currentRun)
    }

    @Test
    fun `unconfigured backup skips without resolving a runner`() = runTest {
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(), json)
        val result = service(repository, backgroundScope).runManual()

        assertEquals("backup_not_configured", result.lastSkippedReason)
        assertEquals(null, result.currentRun)
    }

    @Test
    fun `retirement after configuration access skips runner resolution`() = runTest {
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(), json)
        repository.setConfig(
            BackupConfig(enabled = true, store = BackupStoreConfig.Local("/unused-backup-directory")),
        ).bind()
        val session = session(repository)
        try {
            val service = service(repository, backgroundScope, session)
            val result = service.runManual(
                progressReporter = BackupProgressReporter { session.session.retire() },
            )

            assertEquals("vault_locked", result.lastSkippedReason)
            assertEquals(null, result.currentRun)
        } finally {
            session.session.close()
        }
    }

    @Test
    fun `encryption upgrade ends with a successful backup status`() = runTest {
        val repository = configuredRepository()
        val backups = MemoryBackupRepository()
        repository.setStatus(BackupStatus(repositoryEncryption = BackupRepositoryEncryption.ZipAes)).bind()

        val status = service(repository, backgroundScope, session(repository, backups)).upgradeEncryption()

        assertEquals(1, backups.upgradeCalls)
        assertNotNull(status.lastSnapshotId)
        assertNotNull(status.lastStats)
        assertEquals(null, status.lastErrorMessage)
        assertEquals(BackupRepositoryEncryption.Age, status.repositoryEncryption)
        assertEquals(false, status.isDirty)
        assertEquals(false, status.canUpgradeEncryption(repository.getConfig().first()))
    }

    @Test
    fun `backup failure after the upgrade still records age encryption`() = runTest {
        val repository = configuredRepository()
        val backups = MemoryBackupRepository().apply {
            failWriteSnapshot = IllegalStateException("snapshot")
        }
        repository.setStatus(BackupStatus(repositoryEncryption = BackupRepositoryEncryption.ZipAes)).bind()

        val status = service(repository, backgroundScope, session(repository, backups)).upgradeEncryption()

        assertEquals("snapshot", status.lastErrorMessage)
        assertEquals(BackupRepositoryEncryption.Age, status.repositoryEncryption)
    }

    @Test
    fun `a readable failure records its title`() = runTest {
        val repository = configuredRepository()
        val backups = MemoryBackupRepository().apply {
            failWriteSnapshot = object : IllegalStateException("raw"), Readable {
                override val title: TextHolder = TextHolder.Value("localized")
            }
        }

        val status = service(repository, backgroundScope, session(repository, backups)).runManual()

        assertEquals("localized", status.lastErrorMessage)
    }

    @Test
    fun `interrupted upgrade is recorded so it can be resumed`() = runTest {
        val repository = configuredRepository()
        val backups = MemoryBackupRepository().apply {
            age = true
            upgradePending = true
        }
        repository.setStatus(BackupStatus(repositoryEncryption = BackupRepositoryEncryption.Age)).bind()
        val service = service(repository, backgroundScope, session(repository, backups))

        val failed = service.runManual()
        assertEquals(BackupRepositoryEncryption.UpgradePending, failed.repositoryEncryption)
        assertEquals(true, failed.canUpgradeEncryption(repository.getConfig().first()))
        assertEquals(true, failed.failedOnPendingEncryptionUpgrade)

        val resumed = service.upgradeEncryption()
        assertNotNull(resumed.lastSnapshotId)
        assertEquals(BackupRepositoryEncryption.Age, resumed.repositoryEncryption)
        assertEquals(false, resumed.failedOnPendingEncryptionUpgrade)
    }

    private suspend fun configuredRepository() = BackupConfigRepositoryImpl(JsonKeyValueStore(), json).apply {
        setConfig(
            BackupConfig(
                enabled = true,
                store = BackupStoreConfig.Local("/unused-backup-directory"),
                password = Password("password"),
            ),
        ).bind()
    }

    private fun service(
        repository: BackupConfigRepository,
        scope: CoroutineScope,
        activeSession: MasterSession.Key = session(repository),
    ): BackupRunService {
        return BackupRunService(
            backupConfigSessionAccess = testDomainSessionAccess(),
            backupRunnerSessionAccess = testDomainSessionAccess(),
            getVaultSession = TestGetVaultSession(activeSession),
            sessionReadRepository = TestSessionReadRepository(activeSession),
            vaultSessionLocker = VaultSessionLocker(
                getVaultLockAfterTimeout = TestGetVaultLockAfterTimeout,
                clearVaultSession = TestClearVaultSession,
                scope = scope,
            ),
            diagnostics = BackupDiagnostics.NoOp,
        )
    }

    private fun session(
        repository: BackupConfigRepository,
        backups: BackupRepository? = null,
    ) = MasterSession.Key(
        masterKey = MasterKey(
            version = MasterKdfVersion.V0,
            byteArray = byteArrayOf(1, 2, 3),
        ),
        session = testVaultSession {
            scoped<BackupConfigRepository> {
                repository
            }
            if (backups != null) {
                scoped<BackupRunner> {
                    testBackupRunner(backups)
                }
            }
        },
        origin = MasterSession.Key.Authenticated,
        createdAt = Instant.fromEpochMilliseconds(1L),
    )

    private class TestGetVaultSession(
        private val session: MasterSession,
    ) : GetVaultSession {
        override val valueOrNull: MasterSession
            get() = session

        override fun invoke(): Flow<MasterSession> = flowOf(session)
    }

    private class TestSessionReadRepository(
        private val session: MasterSession?,
    ) : SessionReadRepository {
        override fun get(): Flow<MasterSession?> = flowOf(session)
    }

    private data object TestGetVaultLockAfterTimeout : GetVaultLockAfterTimeout {
        override fun invoke(): Flow<Duration> = emptyFlow()
    }

    private data object TestClearVaultSession : ClearVaultSession {
        override fun invoke(
            reason: LockReason,
            message: TextHolder,
        ): IO<Unit> = ioEffect {
            // no-op
        }
    }
}
