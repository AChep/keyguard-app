package com.artemchep.keyguard.apple.account

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class SyncStatusSnapshotTest {
    private val id = AccountId("account")

    private suspend fun snapshot(recovery: SyncRecovery): SyncStatusSnapshot {
        val account = DSyncStatus.Account(
            id = id,
            type = AccountType.BITWARDEN,
            title = "Test",
            host = "example.com",
            lastSyncTimestamp = null,
            syncing = false,
            pendingCount = 1,
            failedItemCount = 0,
            failedFolderCount = 0,
            failure = DMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(1), recovery = recovery),
        )
        val issue = DSyncStatus.Issue.SyncFailed(id, reason = null, recovery = recovery)
        // The native test executable has no app resource bundle.
        return DSyncStatus(accounts = listOf(account), issues = listOf(issue)).toSnapshot { "recovery" }
    }

    @Test
    fun `retry allows both individual sync and sync all`() = runTest {
        val status = snapshot(SyncRecovery.RETRY)
        assertTrue(status.canSyncAll)
        assertEquals(listOf(id.id), status.manualSyncAccountIds)
        assertEquals(SyncStatusIssueSnapshot.ACTION_SYNC, status.issues.single().action)
    }

    @Test
    fun `review and sign in open the account without offering sync all`() = runTest {
        for (recovery in listOf(SyncRecovery.REVIEW, SyncRecovery.SIGN_IN)) {
            val status = snapshot(recovery)
            assertFalse(status.canSyncAll)
            assertTrue(status.manualSyncAccountIds.isEmpty())
            assertEquals(SyncStatusIssueSnapshot.ACTION_ACCOUNT, status.issues.single().action)
        }
    }
}
