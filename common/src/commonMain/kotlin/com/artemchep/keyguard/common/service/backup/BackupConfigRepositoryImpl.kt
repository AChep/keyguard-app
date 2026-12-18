package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.keyvalue.KeyValuePreference
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.VaultSettingsKeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.getSerializable
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

class BackupConfigRepositoryImpl(
    store: KeyValueStore,
    json: Json,
    private val runMutex: Mutex? = null,
) : BackupConfigRepository {
    companion object {
        private const val KEY_CONFIG = "backup.config"
        private const val KEY_STATUS = "backup.status"
    }

    private val config: KeyValuePreference<BackupConfig> = store.getSerializable(
        json = json,
        key = KEY_CONFIG,
        defaultValue = BackupConfig(),
    )

    private val status: KeyValuePreference<BackupStatus> = store.getSerializable(
        json = json,
        key = KEY_STATUS,
        defaultValue = BackupStatus(),
    )

    private val currentRun = MutableStateFlow<BackupRunProgress?>(null)

    private val mutex = Mutex()

    override fun getConfig(): Flow<BackupConfig> = config

    override fun setConfig(
        config: BackupConfig,
    ): IO<Unit> = updateConfig { config }

    override fun setRetention(maxSnapshots: Int): IO<Unit> = updateConfig { current ->
        if (current.enabled) current.copy(retention = BackupRetention(maxSnapshots)).sanitized() else null
    }

    private fun updateConfig(change: (BackupConfig) -> BackupConfig?): IO<Unit> = ioEffect {
        // A completed run must never publish its status against a different enrollment.
        if (runMutex != null) runMutex.withLock { commitConfig(change) } else commitConfig(change)
    }

    private suspend fun commitConfig(change: (BackupConfig) -> BackupConfig?) {
        mutex.withLock {
            val previousConfig = this@BackupConfigRepositoryImpl.config.first()
            val config = change(previousConfig) ?: return@withLock
            val enrolling = config.isEnrolled && !previousConfig.isEnrolled
            if (enrolling) {
                // Publish the opt-in last. If either write fails, the old configuration cannot run.
                val status = BackupStatus(
                    changeGeneration = persistedStatus().changeGeneration + 1L,
                    lastChangedAt = Clock.System.now(),
                )
                persistStatus(status)
            }
            this@BackupConfigRepositoryImpl.config.setAndCommit(config).bind()
            if (enrolling) return@withLock
            if (previousConfig.expectedRepoId != config.expectedRepoId) {
                persistStatus(BackupStatus(changeGeneration = persistedStatus().changeGeneration))
            } else if (config.store != previousConfig.store || config.password != previousConfig.password) {
                // The next run must rediscover the encryption with the new connection details.
                val current = persistedStatus()
                if (current.repositoryEncryption != null) {
                    persistStatus(current.copy(repositoryEncryption = null))
                }
            }
            if (config.canRun() && config != previousConfig) {
                markDirtyLocked(Clock.System.now())
            }
        }
    }

    override fun refreshLocalAccess(
        expected: BackupStoreConfig.Local,
        updated: BackupStoreConfig.Local,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            val current = config.first()
            if (current.store == expected) {
                config.setAndCommit(current.copy(store = updated)).bind()
            }
        }
    }

    override fun getStatus(): Flow<BackupStatus> = combine(
        status,
        currentRun,
    ) { persistedStatus, progress ->
        persistedStatus.copy(
            currentRun = progress,
        )
    }

    override fun setStatus(
        status: BackupStatus,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            val current = persistedStatus()
            currentRun.value = null
            persistStatus(status.withDirtyStateFrom(current))
        }
    }

    override fun setStatusAfterSuccessfulRun(
        status: BackupStatus,
        runStartedChangeGeneration: Long,
    ): IO<Unit> = ioEffect {
        mutex.withLock {
            val current = persistedStatus()
            val lastSuccessfulBackupChangeGeneration = maxOf(
                current.lastSuccessfulBackupChangeGeneration,
                runStartedChangeGeneration,
            )
            currentRun.value = null
            persistStatus(
                status
                    .withDirtyStateFrom(current)
                    .copy(
                        lastSuccessfulBackupAt = status.lastFinishedAt,
                        lastSuccessfulBackupChangeGeneration = lastSuccessfulBackupChangeGeneration,
                    ),
            )
        }
    }

    override fun setCurrentRun(
        progress: BackupRunProgress?,
    ): IO<Unit> = ioEffect {
        currentRun.value = progress
    }

    override fun markDirty(
        now: Instant,
    ): IO<BackupStatus> = ioEffect {
        mutex.withLock {
            markDirtyLocked(now)
        }
    }

    private suspend fun markDirtyLocked(
        now: Instant,
    ): BackupStatus {
        val current = persistedStatus()
        val updated = current.copy(
            changeGeneration = current.changeGeneration + 1L,
            lastChangedAt = now,
            currentRun = null,
        )
        persistStatus(updated)
        return updated.copy(
            currentRun = currentRun.value,
        )
    }

    private suspend fun persistedStatus(): BackupStatus = status.first()

    private suspend fun persistStatus(
        status: BackupStatus,
    ) {
        this.status
            .setAndCommit(
                status.copy(
                    currentRun = null,
                ),
            )
            .bind()
    }

    private fun BackupStatus.withDirtyStateFrom(
        current: BackupStatus,
    ): BackupStatus = copy(
        changeGeneration = current.changeGeneration,
        lastChangedAt = current.lastChangedAt,
        lastSuccessfulBackupAt = current.lastSuccessfulBackupAt,
        lastSuccessfulBackupChangeGeneration = current.lastSuccessfulBackupChangeGeneration,
        // A fact about the repository, not the attempt: a run that did not
        // open it keeps what an earlier run saw.
        repositoryEncryption = repositoryEncryption ?: current.repositoryEncryption,
        currentRun = null,
    )
}