package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.file.FileAccessToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BackupSetupCommitTest {
    private val config = BackupConfig(
        enabled = true,
        store = BackupStoreConfig.Local("file:///backups", FileAccessToken("bookmark")),
        password = Password("encryption-password"),
        retention = BackupRetention(90),
    )

    @Test
    fun savesTheCompleteVerifiedConfigurationExactlyOnce() = runTest {
        val events = mutableListOf<String>()
        val savedConfigs = mutableListOf<BackupConfig>()
        val enteredConfig = config.copy(
            store = BackupStoreConfig.Local("  file:///backups ", FileAccessToken("bookmark")),
        )
        val verified = config.copy(expectedRepoId = "verified")
        val saved = verifyAndSaveBackupSetup(
            config = enteredConfig,
            verify = {
                assertEquals(config, it)
                events += "verify"
                verified
            },
            save = {
                events += "save"
                savedConfigs += it
            },
            isCurrent = { true },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        assertTrue(saved)
        assertEquals(listOf("verify", "save"), events)
        assertEquals(listOf(verified), savedConfigs)
    }

    @Test
    fun failedVerificationLeavesTheSavedConfigurationUntouched() = runTest {
        var commits = 0
        assertFailsWith<IllegalStateException> {
            verifyAndSaveBackupSetup(
                config = config,
                verify = { error("Destination unavailable") },
                save = { commits += 1 },
                isCurrent = { true },
                dispatcher = StandardTestDispatcher(testScheduler),
            )
        }
        assertEquals(0, commits)
    }

    @Test
    fun verificationFromAnOldEditorCannotSaveAfterReset() = runTest {
        val verification = CompletableDeferred<BackupConfig>()
        var current = true
        var commits = 0
        val result = async {
            verifyAndSaveBackupSetup(
                config = config,
                verify = { verification.await() },
                save = { commits += 1 },
                isCurrent = { current },
                dispatcher = StandardTestDispatcher(testScheduler),
            )
        }
        runCurrent()
        current = false
        verification.complete(config)
        assertFalse(result.await())
        assertEquals(0, commits)
    }

    @Test
    fun persistenceFailureDoesNotReportSuccessfulSetup() = runTest {
        var completed = false
        assertFailsWith<IllegalStateException> {
            completed = verifyAndSaveBackupSetup(
                config = config,
                verify = { it },
                save = { error("Storage unavailable") },
                isCurrent = { true },
                dispatcher = StandardTestDispatcher(testScheduler),
            )
        }
        assertFalse(completed)
    }
}
