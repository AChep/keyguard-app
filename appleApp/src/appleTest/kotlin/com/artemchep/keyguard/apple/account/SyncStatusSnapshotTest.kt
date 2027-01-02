package com.artemchep.keyguard.apple.account

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DItemWaits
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
    fun `local waits keep the Apple summary out of the success state`() = runTest {
        val account = DSyncStatus.Account(
            id = id,
            type = AccountType.NATIVE,
            title = "Test",
            host = "",
            lastSyncTimestamp = null,
            syncing = false,
            pendingCount = 0,
            failedItemCount = 0,
            failedFolderCount = 0,
            failure = null,
            itemWaits = DItemWaits.Waiting(2, false, true, false),
        )
        val status = DSyncStatus(accounts = listOf(account)).toSnapshot { "" }
        assertEquals(1, status.waitingAccountCount)
        assertEquals(2, status.accounts.single().waitingItemCount)
        assertEquals(SyncStatusAccountSnapshot.STATUS_WAITING, status.accounts.single().status)
        assertFalse(status.upToDate)
        assertFalse(status.failed)
        assertFalse(status.syncing)
        assertTrue(status.canSyncAll)

        suspend fun mapped(waits: DItemWaits) = DSyncStatus(
            accounts = listOf(account.copy(itemWaits = waits)),
        ).toSnapshot { "" }

        val unavailable = mapped(DItemWaits.Unavailable)
        assertTrue(unavailable.changesUnavailable)
        assertFalse(unavailable.upToDate)
        assertEquals(SyncStatusAccountSnapshot.STATUS_UNAVAILABLE, unavailable.accounts.single().status)
        val checking = mapped(DItemWaits.Checking)
        assertTrue(checking.checkingChanges)
        assertFalse(checking.upToDate)
        assertEquals(SyncStatusAccountSnapshot.STATUS_CHECKING, checking.accounts.single().status)
        assertTrue(mapped(DItemWaits.None).upToDate)
    }

    @Test
    fun deviceWarningsKeepTheAppleSummaryOutOfSuccessAndRespectHigherPriorities() = runTest {
        val account = DSyncStatus.Account(
            id = id,
            type = AccountType.NATIVE,
            title = "Family",
            host = "",
            lastSyncTimestamp = null,
            syncing = false,
            pendingCount = 0,
            failedItemCount = 0,
            failedFolderCount = 0,
            failure = null,
            affectedDeviceCount = 2,
        )
        suspend fun mapped(row: DSyncStatus.Account) = DSyncStatus(accounts = listOf(row)).toSnapshot { "" }

        val status = mapped(account)
        assertEquals(2, status.affectedDeviceCount)
        assertEquals(2, status.accounts.single().affectedDeviceCount)
        assertEquals(SyncStatusAccountSnapshot.STATUS_DEVICE_ATTENTION, status.accounts.single().status)
        assertFalse(status.upToDate)
        assertFalse(status.failed)
        assertFalse(status.syncing)
        assertEquals(0, status.errorCount)
        assertTrue(mapped(account.copy(syncing = true)).syncing)
        assertTrue(mapped(account.copy(affectedDeviceCount = null)).changesUnavailable)
        assertTrue(mapped(account.copy(affectedDeviceCount = 0)).upToDate)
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
