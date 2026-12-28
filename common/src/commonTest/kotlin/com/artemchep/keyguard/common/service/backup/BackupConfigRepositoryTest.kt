package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStoreStore
import com.artemchep.keyguard.common.io.ioEffect
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json

class BackupConfigRepositoryTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun queuedRetentionEditCannotRestoreDisabledBackups() = runTest {
        val run = Mutex()
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(), json, run)
        repository.setConfig(BackupConfig(enabled = true, expectedRepoId = "first")).bind()
        repository.setRetention(10).bind()
        assertEquals(10, repository.getConfig().first().retention.maxSnapshots)
        run.lock()
        val disable = launch { repository.setConfig(BackupConfig()).bind() }
        val edit = launch { repository.setRetention(5).bind() }
        yield()
        assertFalse(disable.isCompleted)
        assertFalse(edit.isCompleted)
        run.unlock()
        disable.join()
        edit.join()
        assertEquals(BackupConfig(), repository.getConfig().first())
    }

    @Test
    fun enrollmentPublishesTheEnabledConfigLastEvenWithoutARunMutex() = runTest {
        val storage = InMemoryJsonKeyValueStoreStore()
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(storage), json)
        val enrolled = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.WebDav("https://example.org"),
            password = com.artemchep.keyguard.common.model.Password("password"),
            expectedRepoId = "verified",
        )
        repository.markDirty().bind()
        repository.setStatusAfterSuccessfulRun(
            BackupStatus(lastSnapshotId = "old", lastFinishedAt = Instant.fromEpochMilliseconds(1)),
            runStartedChangeGeneration = 1,
        ).bind()
        assertFalse(repository.getStatus().first().isDirty)
        storage.failStatusWrite = true
        assertFailsWith<IllegalStateException> { repository.setConfig(enrolled).bind() }
        assertFalse(repository.getConfig().first().enabled)
        storage.failStatusWrite = false
        storage.failConfigWrite = true
        assertFailsWith<IllegalStateException> { repository.setConfig(enrolled).bind() }
        assertFalse(repository.getConfig().first().enabled)
        storage.failConfigWrite = false
        storage.cancelConfigWrite = true
        assertFailsWith<CancellationException> { repository.setConfig(enrolled).bind() }
        assertFalse(repository.getConfig().first().enabled)
        storage.cancelConfigWrite = false
        repository.setConfig(enrolled).bind()
        assertEquals(enrolled, repository.getConfig().first())
        val status = repository.getStatus().first()
        assertTrue(status.isDirty)
        assertEquals(null, status.lastSnapshotId)
        assertEquals(null, status.lastSuccessfulBackupAt)
        assertEquals(0L, status.lastSuccessfulBackupChangeGeneration)
    }

    @Test
    fun failedDisablePreservesSuccessfulBackupStatus() = runTest {
        val storage = InMemoryJsonKeyValueStoreStore()
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(storage), json, Mutex())
        val original = BackupConfig(enabled = true, expectedRepoId = "first")
        repository.setConfig(original).bind()
        repository.setStatusAfterSuccessfulRun(BackupStatus(lastSnapshotId = "snapshot"), 1).bind()
        val status = repository.getStatus().first()
        storage.failConfigWrite = true
        assertFailsWith<IllegalStateException> { repository.setConfig(BackupConfig()).bind() }
        assertEquals(status, repository.getStatus().first())
        assertEquals(original, repository.getConfig().first())
    }

    @Test
    fun portableDestinationChangeWaitsForTheRunAndClearsItsSuccess() = runTest {
        val run = Mutex()
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(), json, run)
        val original = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.WebDav("https://example.org"),
            password = com.artemchep.keyguard.common.model.Password("password"),
            expectedRepoId = "first",
        )
        repository.setConfig(original).bind()
        run.lock()
        val change = launch {
            repository.setConfig(original.copy(expectedRepoId = "second")).bind()
        }
        yield()
        assertFalse(change.isCompleted)
        repository.setStatusAfterSuccessfulRun(
            BackupStatus(lastSnapshotId = "snapshot", lastFinishedAt = Instant.fromEpochMilliseconds(1)),
            runStartedChangeGeneration = 1,
        ).bind()
        run.unlock()
        change.join()
        val status = repository.getStatus().first()
        assertEquals(null, status.lastSuccessfulBackupAt)
        assertEquals(null, status.lastSnapshotId)
        assertTrue(status.isDirty)
    }

    @Test
    fun `bookmark refresh preserves dirty state and cannot overwrite a changed destination`() = runTest {
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(), json)
        val original = BackupStoreConfig.Local(
            "/folder",
            com.artemchep.keyguard.common.service.file.FileAccessToken("old"),
        )
        val refreshed = original.copy(accessToken = com.artemchep.keyguard.common.service.file.FileAccessToken("new"))
        repository.setConfig(BackupConfig(enabled = true, store = original)).bind()
        val status = repository.getStatus().first()
        repository.refreshLocalAccess(original, refreshed).bind()
        assertEquals(refreshed, repository.getConfig().first().store)
        assertEquals(status, repository.getStatus().first())
        repository.setConfig(BackupConfig()).bind()
        repository.refreshLocalAccess(refreshed, original).bind()
        assertEquals(BackupConfig(), repository.getConfig().first())
    }

    @Test
    fun `set status clears in-memory current run`() = runTest {
        val repository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(),
            json = json,
        )
        val startedAt = Instant.fromEpochMilliseconds(1L)
        val progress = BackupRunProgress(
            runId = "run-1",
            trigger = "manual",
            startedAt = startedAt,
            step = BackupStep.BackingUpAttachments,
            details = BackupRunProgressDetails(
                itemsProcessed = 1,
                itemsTotal = 2,
            ),
        )

        assertEquals(null, repository.getStatus().first().currentRun)
        repository.setCurrentRun(progress).bind()
        assertEquals(progress, repository.getStatus().first().currentRun)

        val status = BackupStatus(
            lastStartedAt = startedAt,
            lastFinishedAt = Instant.fromEpochMilliseconds(2L),
            lastSnapshotId = "snapshot-1",
            currentRun = progress,
        )
        repository.setStatus(status).bind()

        val updatedStatus = repository.getStatus().first()
        assertEquals(null, updatedStatus.currentRun)
        assertEquals("snapshot-1", updatedStatus.lastSnapshotId)
    }

    @Test
    fun `current run is not restored from persisted status`() = runTest {
        val store = InMemoryJsonKeyValueStoreStore()
        val startedAt = Instant.fromEpochMilliseconds(1L)
        val progress = BackupRunProgress(
            runId = "run-1",
            trigger = "manual",
            startedAt = startedAt,
            step = BackupStep.BackingUpAttachments,
        )
        val firstRepository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(store),
            json = json,
        )

        firstRepository.setCurrentRun(progress).bind()
        assertEquals(progress, firstRepository.getStatus().first().currentRun)
        firstRepository.setStatus(
            BackupStatus(
                lastStartedAt = startedAt,
                lastFinishedAt = Instant.fromEpochMilliseconds(2L),
                lastSnapshotId = "snapshot-1",
                currentRun = progress,
            ),
        ).bind()

        val secondRepository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(store),
            json = json,
        )
        val restoredStatus = secondRepository.getStatus().first()

        assertEquals(null, restoredStatus.currentRun)
        assertEquals("snapshot-1", restoredStatus.lastSnapshotId)
    }

    @Test
    fun `mark dirty increments generation and keeps current run in memory`() = runTest {
        val repository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(),
            json = json,
        )
        val now = Instant.fromEpochMilliseconds(10L)
        val progress = BackupRunProgress(
            runId = "run-1",
            trigger = "automatic",
            startedAt = Instant.fromEpochMilliseconds(1L),
            step = BackupStep.Preparing,
        )

        repository.setCurrentRun(progress).bind()
        repository.markDirty(now).bind()

        val status = repository.getStatus().first()
        assertEquals(1L, status.changeGeneration)
        assertEquals(now, status.lastChangedAt)
        assertEquals(0L, status.lastSuccessfulBackupChangeGeneration)
        assertTrue(status.isDirty)
        assertEquals(progress, status.currentRun)
    }

    @Test
    fun `set status preserves dirty state`() = runTest {
        val repository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(),
            json = json,
        )
        val changedAt = Instant.fromEpochMilliseconds(10L)

        repository.markDirty(changedAt).bind()
        repository.setStatus(
            BackupStatus(
                lastStartedAt = Instant.fromEpochMilliseconds(20L),
                lastFinishedAt = Instant.fromEpochMilliseconds(21L),
                lastSkippedReason = "vault_locked",
            ),
        ).bind()

        val status = repository.getStatus().first()
        assertEquals(1L, status.changeGeneration)
        assertEquals(changedAt, status.lastChangedAt)
        assertEquals(0L, status.lastSuccessfulBackupChangeGeneration)
        assertEquals("vault_locked", status.lastSkippedReason)
        assertTrue(status.isDirty)
    }

    @Test
    fun `successful run clears dirty state through covered generation`() = runTest {
        val repository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(),
            json = json,
        )
        val changedAt = Instant.fromEpochMilliseconds(10L)
        val finishedAt = Instant.fromEpochMilliseconds(30L)

        repository.markDirty(changedAt).bind()
        val runStartedGeneration = repository.getStatus().first().changeGeneration
        repository.setStatusAfterSuccessfulRun(
            status = BackupStatus(
                lastStartedAt = Instant.fromEpochMilliseconds(20L),
                lastFinishedAt = finishedAt,
                lastSnapshotId = "snapshot-1",
            ),
            runStartedChangeGeneration = runStartedGeneration,
        ).bind()

        val status = repository.getStatus().first()
        assertEquals(1L, status.changeGeneration)
        assertEquals(1L, status.lastSuccessfulBackupChangeGeneration)
        assertEquals(finishedAt, status.lastSuccessfulBackupAt)
        assertEquals("snapshot-1", status.lastSnapshotId)
        assertFalse(status.isDirty)
    }

    @Test
    fun `successful run keeps newer dirty state`() = runTest {
        val repository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(),
            json = json,
        )
        val firstChangeAt = Instant.fromEpochMilliseconds(10L)
        val secondChangeAt = Instant.fromEpochMilliseconds(25L)
        val finishedAt = Instant.fromEpochMilliseconds(30L)

        repository.markDirty(firstChangeAt).bind()
        val runStartedGeneration = repository.getStatus().first().changeGeneration
        repository.markDirty(secondChangeAt).bind()
        repository.setStatusAfterSuccessfulRun(
            status = BackupStatus(
                lastStartedAt = Instant.fromEpochMilliseconds(20L),
                lastFinishedAt = finishedAt,
                lastSnapshotId = "snapshot-1",
            ),
            runStartedChangeGeneration = runStartedGeneration,
        ).bind()

        val status = repository.getStatus().first()
        assertEquals(2L, status.changeGeneration)
        assertEquals(secondChangeAt, status.lastChangedAt)
        assertEquals(1L, status.lastSuccessfulBackupChangeGeneration)
        assertEquals(finishedAt, status.lastSuccessfulBackupAt)
        assertTrue(status.isDirty)
    }

    @Test
    fun `repository encryption survives runs that did not open the repository`() = runTest {
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(), json)
        repository.setStatus(BackupStatus(repositoryEncryption = BackupRepositoryEncryption.ZipAes)).bind()

        repository.setStatus(BackupStatus(lastErrorMessage = "network")).bind()
        assertEquals(BackupRepositoryEncryption.ZipAes, repository.getStatus().first().repositoryEncryption)

        repository.setStatus(BackupStatus(repositoryEncryption = BackupRepositoryEncryption.Age)).bind()
        assertEquals(BackupRepositoryEncryption.Age, repository.getStatus().first().repositoryEncryption)
    }

    @Test
    fun `changing the store or password forgets the repository encryption`() = runTest {
        val repository = BackupConfigRepositoryImpl(JsonKeyValueStore(), json)
        val config = BackupConfig(
            enabled = true,
            store = BackupStoreConfig.Local("/folder"),
            password = com.artemchep.keyguard.common.model.Password("password"),
        )
        repository.setConfig(config).bind()
        suspend fun recordAndChange(updated: BackupConfig): BackupRepositoryEncryption? {
            repository.setStatus(BackupStatus(repositoryEncryption = BackupRepositoryEncryption.ZipAes)).bind()
            repository.setConfig(updated).bind()
            return repository.getStatus().first().repositoryEncryption
        }

        assertEquals(
            BackupRepositoryEncryption.ZipAes,
            recordAndChange(config.copy(includeAttachments = false)),
        )
        assertEquals(
            null,
            recordAndChange(config.copy(password = com.artemchep.keyguard.common.model.Password("other"))),
        )
        assertEquals(
            null,
            recordAndChange(config.copy(store = BackupStoreConfig.Local("/other"))),
        )
    }

    @Test
    fun `encryption upgrade is offered only for legacy or interrupted repositories`() {
        val config = BackupConfig(password = com.artemchep.keyguard.common.model.Password("password"))
        fun offered(encryption: BackupRepositoryEncryption?, config: BackupConfig) =
            BackupStatus(repositoryEncryption = encryption).canUpgradeEncryption(config)

        assertTrue(offered(BackupRepositoryEncryption.ZipAes, config))
        assertTrue(offered(BackupRepositoryEncryption.UpgradePending, config))
        assertFalse(offered(BackupRepositoryEncryption.Age, config))
        assertFalse(offered(BackupRepositoryEncryption.None, config))
        assertFalse(offered(null, config))
        assertFalse(offered(BackupRepositoryEncryption.ZipAes, config.copy(password = null)))
    }

    @Test
    fun `set config marks dirty only when backups can run`() = runTest {
        val repository = BackupConfigRepositoryImpl(
            store = JsonKeyValueStore(),
            json = json,
        )

        repository.setConfig(BackupConfig()).bind()
        assertEquals(0L, repository.getStatus().first().changeGeneration)

        repository.setConfig(
            BackupConfig(
                enabled = true,
                store = BackupStoreConfig.Local(
                    path = "/tmp/keyguard-backups",
                ),
            ),
        ).bind()
        assertEquals(1L, repository.getStatus().first().changeGeneration)

        repository.setConfig(BackupConfig()).bind()
        assertEquals(1L, repository.getStatus().first().changeGeneration)
    }

    private class InMemoryJsonKeyValueStoreStore : JsonKeyValueStoreStore {
        var failConfigWrite = false
        var failStatusWrite = false
        var cancelConfigWrite = false
        private var state: PersistentMap<String, Any?> = persistentMapOf()

        override fun read() = ioEffect {
            state
        }

        override fun write(state: PersistentMap<String, Any?>) = ioEffect {
            val previous = this@InMemoryJsonKeyValueStoreStore.state
            check(!failStatusWrite || previous["backup.status"] == state["backup.status"])
            if (previous["backup.config"] != state["backup.config"]) {
                check(!failConfigWrite)
                if (cancelConfigWrite) throw CancellationException("Cancelled commit")
            }
            this@InMemoryJsonKeyValueStoreStore.state = state
        }
    }
}
