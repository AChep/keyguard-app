package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.feature.auth.AccountSyncState.Status
import com.artemchep.keyguard.feature.auth.AccountViewState.Content.Data.PrimaryAction
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class AccountSyncStateTest {
    private val lastSuccess = Instant.fromEpochSeconds(100)
    private val repair = PrimaryAction("Repair")

    @Test
    fun `a failure offers its repair and keeps the time of the last sync`() {
        for (recovery in SyncRecovery.entries) {
            val failed = state(failure(recovery), repair = repair)
            assertEquals(if (recovery == SyncRecovery.SIGN_IN) Status.SignIn else Status.Failed, failed.status)
            assertEquals(repair, failed.repair)
            assertEquals(lastSuccess, failed.lastSyncedAt)
        }
    }

    @Test
    fun `a failure without a repair here offers a sync unless that cannot help`() {
        for (recovery in SyncRecovery.entries) {
            val failed = state(failure(recovery))
            assertNull(failed.repair)
            assertEquals(recovery.allowsManualSync, failed.onSync != null, "$recovery")
        }
    }

    @Test
    fun `an active sync takes precedence and offers no duplicate action`() {
        val syncing = state(failure(SyncRecovery.SIGN_IN), syncing = true, repair = repair)
        assertEquals(Status.Syncing, syncing.status)
        assertEquals(lastSuccess, syncing.lastSyncedAt)
        assertNull(syncing.repair)
        assertNull(syncing.onSync)
    }

    @Test
    fun `both first sync and subsequent sync use the account sync action`() {
        val new = assertNotNull(accountSyncState(AccountType.KEEPASS, null, false, null, null) {})
        assertEquals(Status.New, new.status)
        assertNull(new.lastSyncedAt)
        assertNotNull(new.onSync)
        // A repair that has not caught up with the sync that succeeded.
        val synced = state(DMeta.LastSyncResult.Success, repair = repair)
        assertEquals(Status.Synced, synced.status)
        assertNull(synced.repair)
        assertNotNull(synced.onSync)
    }

    @Test
    fun `native accounts use the peer sync header`() {
        assertNull(accountSyncState(AccountType.NATIVE, null, false, null, null) {})
    }

    @Test
    fun `the rows say when every account but a native one last synced`() {
        val meta = DMeta(AccountId("test"), lastSuccess)
        assertEquals(lastSuccess, shownLastSync(AccountType.BITWARDEN, meta))
        assertEquals(lastSuccess, shownLastSync(AccountType.KEEPASS, meta))
        assertNull(shownLastSync(AccountType.NATIVE, meta))
    }

    private fun failure(recovery: SyncRecovery) =
        DMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(200), recovery = recovery)

    private fun state(
        result: DMeta.LastSyncResult,
        syncing: Boolean = false,
        repair: PrimaryAction? = null,
    ) = assertNotNull(
        accountSyncState(
            type = AccountType.BITWARDEN,
            meta = DMeta(AccountId("test"), lastSuccess, result),
            syncing = syncing,
            subtitle = null,
            repair = repair,
            onSync = {},
        ),
    )
}
