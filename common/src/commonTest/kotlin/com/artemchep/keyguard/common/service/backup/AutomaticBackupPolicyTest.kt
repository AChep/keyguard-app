package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.vault.testVaultSession
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class AutomaticBackupPolicyTest {
    private val runnableConfig = BackupConfig(
        enabled = true,
        store = BackupStoreConfig.Local(
            path = "/tmp/keyguard-backups",
        ),
    )

    @Test
    fun `policy runs only for configured dirty authenticated state`() {
        assertFalse(
            state(
                config = BackupConfig(
                    enabled = false,
                    store = BackupStoreConfig.Local(
                        path = "/tmp/keyguard-backups",
                    ),
                ),
                changeGeneration = 1L,
                authenticated = true,
            ).shouldRun,
        )
        assertFalse(
            state(
                changeGeneration = 1L,
                authenticated = false,
            ).shouldRun,
        )
        assertFalse(
            state(
                changeGeneration = 1L,
                lastSuccessfulBackupChangeGeneration = 1L,
                authenticated = true,
            ).shouldRun,
        )
        assertTrue(
            state(
                changeGeneration = 1L,
                authenticated = true,
            ).shouldRun,
        )
    }

    @Test
    fun `policy accepts unlocked key sessions`() {
        assertFalse(
            AutomaticBackupPolicy.isAuthenticatedInMemory(
                MasterSession.Empty(),
            ),
        )
        assertTrue(
            AutomaticBackupPolicy.isAuthenticatedInMemory(
                session(origin = MasterSession.Key.Persisted),
            ),
        )
        val authenticated = session(origin = MasterSession.Key.Authenticated)
        assertTrue(AutomaticBackupPolicy.isAuthenticatedInMemory(authenticated))

        authenticated.session.retire()
        assertFalse(AutomaticBackupPolicy.isAuthenticatedInMemory(authenticated))
    }

    private fun state(
        config: BackupConfig = runnableConfig,
        changeGeneration: Long = 0L,
        lastSuccessfulBackupChangeGeneration: Long = 0L,
        authenticated: Boolean = false,
    ) = AutomaticBackupScheduleState(
        config = config,
        changeGeneration = changeGeneration,
        lastSuccessfulBackupChangeGeneration = lastSuccessfulBackupChangeGeneration,
        authenticated = authenticated,
    )

    private fun session(
        origin: MasterSession.Key.Origin,
    ) = MasterSession.Key(
        masterKey = MasterKey(
            version = MasterKdfVersion.V0,
            byteArray = byteArrayOf(1, 2, 3),
        ),
        session = testVaultSession {},
        origin = origin,
        createdAt = Instant.fromEpochMilliseconds(1L),
    )
}
