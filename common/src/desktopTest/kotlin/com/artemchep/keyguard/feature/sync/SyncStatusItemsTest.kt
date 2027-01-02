@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

@Suppress("TooManyFunctions") // One test for each kind of row.
class SyncStatusItemsTest {
    @Test
    fun `the invitation follows failures and replaces the popup with the inbox`() {
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            val retry = SyncStatusState.Issue("failed", SyncStatusState.Issue.Kind.SYNC_FAILED, true, onClick = {})
            val update = SyncStatusState.Issue("update", SyncStatusState.Issue.Kind.APP_UPDATE, false, onClick = {})
            val others = listOf(retry, update)
            assertEquals(others, scope.syncStatusIssues(others, hasPendingInvitations = false))
            val issues = scope.syncStatusIssues(others, hasPendingInvitations = true)
            val inbox = issues[1]
            assertEquals(listOf(retry, inbox, update), issues)
            assertFalse(inbox.problem)
            assertEquals(SyncStatusState.Issue.Kind.VAULT_INVITATIONS, inbox.kind)
            // Even a device without an account can review an invitation.
            val pending = mutableStateOf(true)
            withScene({
                val state = headerState(null).copy(issues = scope.syncStatusIssues(emptyList(), pending.value))
                SyncStatusScreen(
                    args = SyncStatusRoute.Args(SyncStatusRoute.Presentation.POPOVER),
                    loadableState = Loadable.Ok(state),
                )
            }) {
                advanceTimeBy(1_000)
                nodeWithText("Up to date")
                nodeWithText("Vault invitations")
                pending.value = false
                advanceTimeBy(1_000)
                assertNull(nodeWithTextOrNull("Needs attention"))
                assertNull(nodeWithTextOrNull("Review"))
                pending.value = true
                advanceTimeBy(1_000)
                clickText("Review")
            }
            assertEquals(listOf<Any>(LinkedVaultRoute()), screen.routes.toList())
            assertEquals(1, screen.closed.get())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `review stays reachable after scrolling past a failure at large text sizes`() {
        var reviewed = false
        val failure = SyncStatusState.Issue(
            key = "failed",
            kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
            problem = true,
            accountTitle = "Personal",
            onClick = {},
        )
        val inbox = SyncStatusState.Issue(
            key = "inbox",
            kind = SyncStatusState.Issue.Kind.VAULT_INVITATIONS,
            problem = false,
            onClick = { reviewed = true },
        )
        val state = headerState(null).copy(
            status = DSyncStatus.State.FAILED,
            problemCount = 1,
            issues = persistentListOf(failure, inbox),
        )
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                SyncStatusScreen(
                    args = SyncStatusRoute.Args(SyncStatusRoute.Presentation.POPOVER),
                    loadableState = Loadable.Ok(state),
                )
            }
        }) {
            advanceTimeBy(1_000)
            nodeWithText("1 problem to fix")
            val list = mergedNodes().single { SemanticsActions.ScrollBy in it.config }
            assertTrue(list.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 5_000f))
            advanceTimeBy(1_000)
            val review = nodeWithText("Review")
            assertEquals(review.size.height.toFloat(), review.boundsInRoot.height)
            clickText("Review")
            assertTrue(reviewed)
        }
    }

    @Test
    fun `the rail announces invitations without increasing the problem counter`() {
        val problem = DSyncStatus.Issue.FailedItems(AccountId("work"), 3)
        val status = DSyncStatus(issues = listOf(problem))
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                SyncStatusRailBadge(status, hasPendingInvitations = true)
            }
        }) {
            advanceTimeBy(1_000)
            val badge = nodeWithText("Sync failed")
            assertEquals("Review vault invitations", badge.config[SemanticsProperties.StateDescription])
            assertTrue("1" in badge.texts())
            assertWhole(textNode("Sync failed"))
            val count = textNode("1")
            assertEquals(count.size.height.toFloat(), count.boundsInRoot.height)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `the phone shows an invitation once when sync problems clear`() {
        val dispatcher = UnconfinedTestDispatcher()
        val failed = DSyncStatus(issues = listOf(DSyncStatus.Issue.FailedItems(AccountId("work"), 1)))
        val status = mutableStateOf(failed)
        val pending = mutableStateOf(true)
        withScene(
            content = { SyncStatusPill(status.value, hasPendingInvitations = pending.value) },
            coroutineContext = dispatcher,
        ) {
            advanceTimeBy(1_000)
            nodeWithText("1 problem to fix")
            assertNull(nodeWithTextOrNull("Vault invitations"))
            dispatcher.scheduler.advanceTimeBy(6_000)
            status.value = DSyncStatus()
            advanceTimeBy(1_000)
            nodeWithText("Vault invitations")
            dispatcher.scheduler.advanceTimeBy(6_000)
            advanceTimeBy(1_000)
            assertNull(nodeWithTextOrNull("Vault invitations"))
            status.value = failed
            advanceTimeBy(1_000)
            status.value = DSyncStatus()
            advanceTimeBy(1_000)
            assertNull(nodeWithTextOrNull("Vault invitations"))
            pending.value = false
            advanceTimeBy(1_000)
            pending.value = true
            advanceTimeBy(1_000)
            nodeWithText("Vault invitations")
        }
    }

    @Test
    fun `long recovery action wraps below the message on phones and stays inline when it fits`() {
        val message = "This certificate is no longer available on this device. Choose it again."
        val action = "Replace certificate"
        var clicks = 0
        val issue = SyncStatusState.Issue(
            key = "sync_failed:account",
            kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
            problem = true,
            accountTitle = "Personal",
            cause = SyncFailureCause.CERTIFICATE_MISSING,
            recovery = SyncRecovery.REPLACE_CERTIFICATE,
            onClick = { clicks++ },
        )
        fun checkLayout(width: Int, fontScale: Float, stacked: Boolean) {
            withScene({
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    Box {
                        SyncStatusIssueItem(issue, modifier = Modifier.width(width.dp))
                    }
                }
            }) {
                val description = semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .single { message in it.texts() }
                    .boundsInRoot
                val button = nodeWithText(action).boundsInRoot
                if (stacked) {
                    assertTrue(description.width > width / 2)
                    assertTrue(button.top >= description.bottom)
                } else {
                    assertTrue(button.left >= description.right)
                    assertTrue(button.top < description.bottom)
                }
                clickText(action)
            }
        }
        checkLayout(width = 412, fontScale = 1f, stacked = true)
        checkLayout(width = 320, fontScale = 1.5f, stacked = true)
        checkLayout(width = 860, fontScale = 1f, stacked = false)
        assertEquals(3, clicks)
    }

    @Test
    fun `credential failure shows a compact review action on phones`() {
        var clicks = 0
        val issue = SyncStatusState.Issue(
            key = "sync_failed:account",
            kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
            problem = true,
            accountTitle = "Personal",
            cause = SyncFailureCause.DATABASE_CREDENTIALS,
            recovery = SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
            onClick = { clicks++ },
        )
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box {
                    SyncStatusIssueItem(issue, modifier = Modifier.width(412.dp))
                }
            }
        }) {
            val message = semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .single { "Wrong password or key file" in it.texts() }
                .boundsInRoot
            val button = nodeWithText("Review").boundsInRoot
            assertTrue(button.left >= message.right)
            assertTrue(button.top < message.bottom)
            assertNull(nodeWithTextOrNull("Update database credentials"))
            clickText("Review")
        }
        assertEquals(1, clicks)
    }

    @Test
    fun `database access has a dedicated action while other sync errors still retry`() {
        var clicks = 0
        val issue = SyncStatusState.Issue(
            key = "sync_failed:account",
            kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
            problem = true,
            accountTitle = "Vault.kdbx",
            recovery = SyncRecovery.RESTORE_DATABASE_ACCESS,
            onClick = { clicks++ },
        )
        withScene({ SyncStatusIssueItem(issue = issue) }) {
            assertNull(nodeWithTextOrNull("Retry"))
            clickText("Restore access")
        }
        val generic = issue.copy(recovery = SyncRecovery.RETRY)
        withScene({ SyncStatusIssueItem(issue = generic) }) {
            assertNull(nodeWithTextOrNull("Restore access"))
            clickText("Retry")
        }
        val expired = issue.copy(recovery = SyncRecovery.SIGN_IN)
        withScene({ SyncStatusIssueItem(issue = expired) }) {
            assertNull(nodeWithTextOrNull("Retry"))
            assertNull(nodeWithTextOrNull("Restore access"))
            nodeWithText("Sign in again to resume syncing.")
            clickText("Sign in")
        }
        val sends = issue.copy(kind = SyncStatusState.Issue.Kind.FAILED_SENDS, count = 2)
        withScene({ SyncStatusIssueItem(issue = sends) }) {
            nodeWithText("2 Sends failed to sync")
            clickText("Review")
        }
        withScene({ SyncStatusIssueItem(issue = sends.copy(count = 1)) }) {
            nodeWithText("1 Send failed to sync")
        }
        assertEquals(4, clicks)
    }

    @Test
    fun `app update row offers the update only with a link`() {
        var clicks = 0
        val linked = SyncStatusState.Issue(
            key = "app_update",
            kind = SyncStatusState.Issue.Kind.APP_UPDATE,
            problem = false,
            version = "3.8.2",
            onClick = { clicks += 1 },
        )
        withScene({ SyncStatusIssueItem(issue = linked) }) {
            nodeWithText("Update available")
            nodeWithText("Keyguard 3.8.2")
            clickText("Update")
        }
        assertEquals(1, clicks)

        val unlinked = linked.copy(onClick = null)
        withScene({ SyncStatusIssueItem(issue = unlinked) }) {
            nodeWithText("Keyguard 3.8.2")
            assertNull(nodeWithTextOrNull("Update"))
        }
    }

    @Test
    fun `a native row says how it reaches its devices`() {
        val met = Clock.System.now() - 2.days
        val connected = "Connected to Pixel 9"
        val waiting = "12 changes waiting for Pixel 9"
        val alone = "Only on this device"
        checkRow(
            nativeAccount(SyncStatusState.Native("In sync", connected, null)),
            listOf("Family", connected, "In sync"),
        )
        checkRow(nativeAccount(SyncStatusState.Native(null, waiting, null)), listOf("Family", waiting))
        checkRow(nativeAccount(SyncStatusState.Native(null, alone, null)), listOf("Family", alone))
        checkRow(
            nativeAccount(SyncStatusState.Native("Sync paused", null, met)),
            listOf("Family", "Last exchange 2d ago", "Sync paused"),
        )
        // Nothing to say of the devices, as on a device that was removed before it met one.
        checkRow(nativeAccount(SyncStatusState.Native(null, null, null)), listOf("Family", "Private vault"))
        // Not read yet.
        checkRow(nativeAccount(native = null), listOf("Family", "Private vault"))
        checkRow(
            nativeAccount(SyncStatusState.Native(null, null, met), DSyncStatus.Account.Status.FAILED),
            listOf("Family", "Last exchange 2d ago", "Sync failed"),
        )
    }

    @Test
    fun `a connected account still shows its waiting items instead of a success time`() {
        checkRow(
            nativeAccount(
                native = SyncStatusState.Native(null, "2 items waiting", null),
                status = DSyncStatus.Account.Status.WAITING,
            ),
            listOf("Family", "2 items waiting"),
        )
        val waiting = headerState(DSyncStatus.Exchange.Connected).copy(
            status = DSyncStatus.State.WAITING,
            waitingAccountCount = 1,
        )
        withScene({ SyncStatusHeader(waiting) }) {
            nodeWithText("Waiting for changes")
            nodeWithText("1 account affected")
            assertNull(nodeWithTextOrNull("Up to date"))
            assertNull(nodeWithTextOrNull("Just now"))
        }
    }

    @Test
    fun `a native row keeps its time on a narrow window with large text`() {
        val met = Clock.System.now() - 2.days
        val account = nativeAccount(SyncStatusState.Native(null, null, met), DSyncStatus.Account.Status.FAILED)
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                Box {
                    SyncStatusAccountItem(account, modifier = Modifier.width(360.dp))
                }
            }
        }) {
            val layouts = mutableListOf<TextLayoutResult>()
            semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .single { "Last exchange 2d ago" in it.texts() }
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts)
            assertFalse(layouts.single().hasVisualOverflow)
        }
    }

    @Test
    fun `a Bitwarden row shows its host and when it last synced`() {
        val account = SyncStatusState.Account(
            key = "work",
            type = AccountType.BITWARDEN,
            title = "Work",
            host = "vault.bitwarden.com",
            status = DSyncStatus.Account.Status.UP_TO_DATE,
            lastSyncTimestamp = Clock.System.now() - 3.hours,
            onClick = {},
        )
        checkRow(account, listOf("Work", "vault.bitwarden.com", "3h ago"))
        checkRow(account.copy(lastSyncTimestamp = null), listOf("Work", "vault.bitwarden.com"))
    }

    @Test
    fun `the header and the rail of only native accounts say when they last exchanged`() {
        val now = Clock.System.now()
        val met = DSyncStatus.Exchange.Met(now - 2.days)
        checkTimes(met, header = "Last exchange 2d ago", rail = "2d ago")
        checkTimes(DSyncStatus.Exchange.Connected, header = "Last exchange just now", rail = "now")
        checkTimes(DSyncStatus.Exchange.Met(now), header = "Last exchange just now", rail = "now")
        checkTimes(DSyncStatus.Exchange.Never, header = "Not synced yet", rail = null)
        checkTimes(DSyncStatus.Exchange.Unknown, header = "", rail = null)
        // Any other account in the vault: as before.
        checkTimes(exchange = null, lastSync = now - 3.hours, header = "Last synced 3h ago", rail = "3h ago")
        checkTimes(exchange = null, header = "Not synced yet", rail = null)
    }

    private fun nativeAccount(
        native: SyncStatusState.Native?,
        status: DSyncStatus.Account.Status = DSyncStatus.Account.Status.UP_TO_DATE,
    ) = SyncStatusState.Account(
        key = "family",
        type = AccountType.NATIVE,
        title = "Family",
        host = "Private vault",
        status = status,
        lastSyncTimestamp = null,
        onClick = {},
        native = native,
    )

    /** The row of the [account] says [texts], from the start to the end, and nothing else. */
    private fun checkRow(
        account: SyncStatusState.Account,
        texts: List<String>,
    ) = withScene({ SyncStatusAccountItem(account) }) {
        assertEquals(texts, nodeWithText(account.title).texts())
    }

    /** The line under the title of the [header] and of the [rail]; each stays as high as with a time. */
    private fun checkTimes(
        exchange: DSyncStatus.Exchange?,
        header: String,
        rail: String?,
        lastSync: Instant? = null,
    ) {
        fun titleTop(state: SyncStatusState): Float {
            var top = 0f
            withScene({ SyncStatusHeader(state) }) { top = nodeWithText("Up to date").boundsInRoot.top }
            return top
        }
        val state = headerState(exchange, lastSync)
        withScene({ SyncStatusHeader(state) }) {
            assertEquals(listOf("Up to date", header), mergedNodes().flatMap { it.texts() })
        }
        // The title does not move once the time is there.
        assertEquals(titleTop(headerState(DSyncStatus.Exchange.Connected)), titleTop(state))

        val account = DSyncStatus.Account(
            id = AccountId("family"),
            type = if (exchange != null) AccountType.NATIVE else AccountType.BITWARDEN,
            title = "Family",
            host = "",
            lastSyncTimestamp = lastSync,
            syncing = false,
            pendingCount = 0,
            failedItemCount = 0,
            failedFolderCount = 0,
            failure = null,
            exchange = exchange,
        )
        val status = DSyncStatus(accounts = listOf(account), lastSyncTimestamp = lastSync)
        withScene({ SyncStatusRailBadge(status) }) {
            assertEquals(listOfNotNull("Up to date", rail), nodeWithText("Up to date").texts())
        }
    }

    private fun headerState(
        exchange: DSyncStatus.Exchange?,
        lastSync: Instant? = null,
    ) = SyncStatusState(
        status = DSyncStatus.State.UP_TO_DATE,
        lastSyncTimestamp = lastSync,
        exchange = exchange,
        problemCount = 0,
        pendingCount = 0,
        syncingAccountCount = 0,
        upload = null,
        issues = persistentListOf(),
        accounts = persistentListOf(),
        onSyncAll = {},
        onClose = {},
    )
}
