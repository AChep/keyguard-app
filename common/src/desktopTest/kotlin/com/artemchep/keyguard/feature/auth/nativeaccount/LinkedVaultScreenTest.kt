@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.copy.DateFormatterJvm
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.p2psync.clock.Hlc
import com.artemchep.keyguard.feature.p2psync.model.RosterDevice
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.pairing.Direction
import com.artemchep.keyguard.provider.nativeaccount.pairing.FirstSyncState
import com.artemchep.keyguard.provider.nativeaccount.pairing.FirstVaultSync
import com.artemchep.keyguard.provider.nativeaccount.pairing.Grant
import com.artemchep.keyguard.provider.nativeaccount.pairing.GrantHeader
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationOverview
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationPacket
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationRecord
import com.artemchep.keyguard.provider.nativeaccount.pairing.ReceivingKey
import com.artemchep.keyguard.provider.nativeaccount.pairing.SignedKey
import com.artemchep.keyguard.provider.nativeaccount.pairing.VaultDestination
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_invitations_ready
import com.artemchep.keyguard.res.app_link_invitations_setup
import com.artemchep.keyguard.res.app_link_invitations_unavailable
import com.artemchep.keyguard.res.linked_vault_receive_accept_action
import com.artemchep.keyguard.res.linked_vault_send_withdraw_action
import com.artemchep.keyguard.res.linked_vault_setup_mac
import com.artemchep.keyguard.res.linked_vault_setup_password_hint
import com.artemchep.keyguard.res.linked_vault_setup_preparing
import com.artemchep.keyguard.res.linked_vault_setup_relay_storage
import com.artemchep.keyguard.res.linked_vault_setup_remote
import com.artemchep.keyguard.res.linked_vault_setup_required_local
import com.artemchep.keyguard.res.linked_vault_setup_unsupported
import com.artemchep.keyguard.res.linked_vault_status_already_added_hint
import com.artemchep.keyguard.res.linked_vault_status_clock_skew
import com.artemchep.keyguard.res.linked_vault_status_ready
import com.artemchep.keyguard.res.linked_vault_status_sent
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class LinkedVaultScreenTest {
    @Test
    fun readinessSeparatesTheReceivingDeviceFromTheLocalDeviceAndLivePresence() {
        val route = Direction("link", "phone", "laptop")
        val key = ReceivingKey(route.reverse(), 1, Long.MAX_VALUE, "public")
        fun peer(
            platform: String = "linux",
            enabled: Boolean = true,
            remote: ReceivingKey? = key,
            prepared: Boolean = false,
            confirmed: Boolean = false,
            pending: Grant? = null,
            added: Boolean = false,
        ): VaultDestination {
            val incoming = InvitationPacket(route.reverse(), key = remote?.let { SignedKey(it, "signature") })
            val outgoing = InvitationPacket(
                route,
                revision = 1,
                key = if (prepared) SignedKey(key.copy(route = route), "local") else null,
            )
            val device = RosterDevice(
                id = route.to,
                label = "Laptop",
                platform = platform,
                noisePub = "",
                signPub = "",
                authorityPub = "",
                addedAt = Hlc.MIN,
                addedBy = "",
            )
            return VaultDestination(
                device = device,
                record = InvitationRecord(outgoing, incoming, published = if (confirmed) 1 else 0),
                now = 1,
                lifetime = null,
                enabled = enabled,
                fingerprint = "abcd",
                lastSeen = null,
                incoming = pending,
                held = false,
                alreadyAdded = added,
            )
        }
        assertEquals(Res.string.linked_vault_status_ready, peer().invitationSummary())
        assertEquals(Res.string.linked_vault_status_ready, peer("ios").invitationSummary())
        assertEquals(Res.string.linked_vault_status_already_added_hint, peer(added = true).status("vault")?.hint)
        assertEquals(Res.string.app_link_invitations_setup, peer("macos", remote = null).invitationSummary())
        assertEquals(Res.string.app_link_invitations_unavailable, peer("ios", remote = null).invitationSummary())
        assertEquals(Res.string.app_link_invitations_ready, peer().invitationReadiness())
        assertEquals(Res.string.linked_vault_setup_remote, peer(remote = null).invitationReadiness())
        assertEquals(Res.string.linked_vault_setup_mac, peer("macos", remote = null).invitationReadiness())
        assertEquals(Res.string.linked_vault_setup_unsupported, peer("ios", remote = null).invitationReadiness())
        assertEquals(Res.string.linked_vault_setup_relay_storage, peer(enabled = false).invitationReadiness())
        assertEquals(Res.string.linked_vault_setup_required_local, listOf(peer()).receivingStatus())
        assertEquals(Res.string.linked_vault_setup_preparing, listOf(peer(prepared = true)).receivingStatus())
        val ready = peer(prepared = true, confirmed = true)
        assertEquals(Res.string.linked_vault_status_ready, listOf(ready).receivingStatus())
        assertNull(listOf(peer("wear", remote = null)).receivingStatus())

        assertNull(ready.status(accountId = null))
        val local = InvitationOverview(listOf(ready), emptyList())
        withScene({ InvitationStatus(requireNotNull(local.inboxStatus())) }) {
            nodeWithText("Waiting for relay storage. Check the connection in Linked devices.")
        }
        val unprepared = InvitationOverview(listOf(peer()), emptyList())
        assertEquals(Res.string.linked_vault_setup_password_hint.wrap(), unprepared.inboxStatus()?.text)
        val first = FirstVaultSync(
            "id",
            "Phone",
            "Work",
            NativeAccountToken.Type.Private,
            true,
            FirstSyncState.AwaitingFirstSync,
        )
        val waiting = InvitationOverview(unprepared.peers, listOf(first))
        assertEquals(Res.string.linked_vault_setup_password_hint.wrap(), waiting.inboxStatus()?.text)
        withScene({ LinkedVaultEntry(overview = unprepared) }) {
            assertNull(nodeWithTextOrNull("Enable vault invitations"))
        }

        val grant = Grant(
            header = GrantHeader(
                route.reverse(), "recipient", 0, 100, "work", NativeAccountToken.Type.Private,
                "person", "device", "Work", null, null, true, "blob", "hash",
            ),
            box = "box",
            proof = "proof",
        )
        val pending = InvitationOverview(listOf(peer(pending = grant)), emptyList())
        assertTrue(pending.hasPending)
        val future = peer(pending = grant.copy(header = grant.header.copy(created = 10)))
        assertTrue(InvitationOverview(listOf(future), emptyList()).hasPending)
        assertNull(future.pending)
        assertEquals(Res.string.linked_vault_status_clock_skew.wrap(), future.status(null)?.text)
        assertTrue(!InvitationOverview(listOf(peer(enabled = false, pending = grant)), emptyList()).hasPending)
        withScene({ LinkedVaultFirstSync(pending) }) {
            assertNull(nodeWithTextOrNull("Review vault invitations"))
        }
        withScene({ LinkedVaultEntry(pending) }) {
            nodeWithText("Review vault invitations")
        }
    }

    @Test
    fun setupIsAvailableInTheInboxWithoutADoneButton() {
        var enabled = false
        val inbox = LinkedVaultState(
            rows = emptyList(),
            busy = false,
            hasPending = false,
            firstSyncs = emptyList(),
            codeActions = persistentListOf(),
            onEnable = { enabled = true },
            receiving = LinkedVaultState.Status(
                Res.string.linked_vault_setup_password_hint,
                LinkedVaultState.Signal.Info,
            ),
            onRefresh = null,
        )
        val first = FirstVaultSync(
            "id",
            "Phone",
            "Work",
            NativeAccountToken.Type.Private,
            true,
            FirstSyncState.AwaitingFirstSync,
        )
        for (syncs in listOf(emptyList(), listOf(first))) {
            enabled = false
            val model = inbox.copy(firstSyncs = syncs)
            withScene({ LinkedVaultContent(sending = false, state = Loadable.Ok(model)) {} }) {
                assertNull(nodeWithTextOrNull("Done"))
                assertNull(nodeWithTextOrNull("Later"))
                nodeWithText("To receive a vault here, enable invitations with your app password.")
                clickText("Enable vault invitations")
                assertTrue(enabled)
            }
        }
    }

    @Test
    fun thePairingCodeRowAsksWhichDeviceShowsTheCode() {
        val screen = NativeFakeScreen()
        var busy by mutableStateOf(true)
        val send = LinkedVaultState(
            rows = emptyList(),
            busy = false,
            hasPending = false,
            firstSyncs = emptyList(),
            codeActions = screen.create().pairingCodeActions("vault"),
            onEnable = null,
            receiving = null,
            onRefresh = null,
        )
        try {
            withScene({ LinkedVaultContent(sending = true, state = Loadable.Ok(send.copy(busy = busy))) {} }) {
                assertTrue(SemanticsProperties.Disabled in nodeWithText("Use a pairing code").config)
                busy = false
                for (method in listOf("Scan a code", "Show a code")) {
                    draw()
                    clickText("Use a pairing code")
                    draw()
                    clickMenuOption(method)
                }
            }
            assertEquals(
                listOf(PairingMode.SCAN_CODE, PairingMode.SHOW_CODE).map { NativeAccountPairRoute("vault", mode = it) },
                screen.routes.toList(),
            )
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun countdownKeepsTheExactDeadlineAndDoesNotRoundUp() = runBlocking {
        val translator = TranslatorScope.of(LeContext())
        suspend fun label(time: Duration) = translator.invitationExpiry(time, "Jan 8, 12 PM")
        assertEquals("Expires in 3 days (Jan 8, 12 PM)", label(3.days + 2.hours))
        assertEquals("Expires in 1 day (Jan 8, 12 PM)", label(1.days))
        assertEquals("Expires in 23 hours (Jan 8, 12 PM)", label(1.days - 1.seconds))
        assertEquals("Expires in 1 minute (Jan 8, 12 PM)", label(1.minutes))
        assertEquals("Expires in less than a minute (Jan 8, 12 PM)", label(59.seconds))
        assertEquals("Invitation expired", label(Duration.ZERO))
    }

    @Test
    fun countdownUpdatesTheLabelUntilExpiryWithoutReloadingTheRow() = runTest {
        val clock = object : Clock {
            override fun now() = Instant.fromEpochMilliseconds(testScheduler.currentTime)
        }
        val translator = TranslatorScope.of(LeContext())
        val deadline = 90.seconds.inWholeMilliseconds
        val dates = DateFormatterJvm(LeContext())
        val labels = translator.countdown(dates, deadline, clock).toList()
        assertEquals(listOf(false, false, true), labels.map { it.expired })
        val exact = dates.formatDateTime(Instant.fromEpochMilliseconds(deadline))
        assertEquals(
            listOf("Expires in 1 minute ($exact)", "Expires in less than a minute ($exact)", "Invitation expired"),
            labels.map { it.label },
        )
    }

    @Test
    fun pendingActionsIdentifyTheirDeviceAndRespectBusyState() {
        var busy by mutableStateOf(false)
        var accepted = false
        var declined = false
        val pending = LinkedVaultState.Row(
            title = "Personal",
            subtitle = "Private vault from Phone",
            device = "Phone",
            platform = "android",
            fingerprint = "41cd 6c85",
            lastSeen = null,
            expiry = null,
            status = null,
            action = LinkedVaultState.Action(Res.string.linked_vault_receive_accept_action) { accepted = true },
            onDecline = { declined = true },
        )
        val inbox = LinkedVaultState(
            rows = listOf(pending),
            busy = false,
            hasPending = true,
            firstSyncs = emptyList(),
            codeActions = persistentListOf(),
            onEnable = null,
            receiving = null,
            onRefresh = null,
        )
        withScene({ LinkedVaultContent(sending = false, state = Loadable.Ok(inbox.copy(busy = busy))) {} }) {
            assertNull(nodeWithTextOrNull("Later"))
            assertNull(nodeWithTextOrNull("Done"))
            nodeWithText("Personal")
            nodeWithText("Private vault from Phone")
            nodeWithText("Device fingerprint · 41cd 6c85")
            assertNull(nodeWithTextOrNull("android"))
            nodeWithDescription("Accept · Personal · Phone")
            nodeWithDescription("Decline · Personal · Phone")
            clickText("Accept")
            assertEquals(true, accepted)
            busy = true
            draw()
            assertTrue(SemanticsProperties.Disabled in nodeWithText("Decline").config)
            assertEquals(false, declined)
            busy = false
            draw()
            clickText("Decline")
            assertTrue(declined)
        }
    }

    @Test
    fun expiringWhileOfflineReplacesSentAndRemovesWithdrawalWithoutARefresh() {
        val expiry = MutableStateFlow(LinkedVaultState.Expiry("Expires soon", false))
        val sent = LinkedVaultState.Row(
            title = "Laptop",
            subtitle = "Personal",
            device = "Laptop",
            platform = "macos",
            fingerprint = "abcd",
            lastSeen = null,
            expiry = expiry,
            status = LinkedVaultState.Status(Res.string.linked_vault_status_sent, LinkedVaultState.Signal.Sent),
            action = LinkedVaultState.Action(Res.string.linked_vault_send_withdraw_action, secondary = true) {},
            onDecline = null,
        )
        withScene({ LinkedVaultRow(sent, busy = false) }) {
            nodeWithText("Sent")
            nodeWithText("Withdraw invitation")
            expiry.value = LinkedVaultState.Expiry("Invitation expired", true)
            draw()
            nodeWithText("Invitation expired")
            assertNull(nodeWithTextOrNull("Sent"))
            assertNull(nodeWithTextOrNull("Withdraw invitation"))
        }
    }

    @Test
    fun acceptanceIsOnlyShownAsConfirmedAfterPublication() {
        val sending = FirstSyncState.SendingAcceptance(Direction("link", "laptop", "phone"), connected = true)
        var first by mutableStateOf(
            FirstVaultSync(
                "id",
                "Phone",
                "Work",
                NativeAccountToken.Type.Private,
                storage = true,
                state = sending,
            ),
        )
        var clicked: Boolean? = null
        withScene({ FirstSyncBanner(first) { clicked = first.state is FirstSyncState.SendingAcceptance } }) {
            clickText("Sending acceptance for “Work”")
            assertEquals(true, clicked)
            assertNull(nodeWithTextOrNull("Waiting for first sync"))
            first = first.copy(state = sending.copy(connected = false))
            draw()
            nodeWithText("Waiting for relay storage. Check the connection in Linked devices.")
            assertNull(nodeWithTextOrNull("Accepted “Work”"))
            first = first.copy(state = FirstSyncState.AwaitingConfirmation)
            draw()
            nodeWithText("Acceptance sent for “Work”")
            nodeWithText("Waiting for Phone to confirm")
            assertNull(nodeWithTextOrNull("Accepted “Work”"))
            first = first.copy(state = FirstSyncState.Rejected)
            draw()
            nodeWithText("Couldn’t connect “Work”")
            nodeWithText("Your local items are safe. Send a new invitation from Phone to reconnect.")
            assertNull(nodeWithTextOrNull("Waiting for first sync"))
            first = first.copy(state = FirstSyncState.AwaitingFirstSync)
            draw()
            assertNull(nodeWithTextOrNull("Sending acceptance for “Work”"))
            nodeWithText("Waiting for first sync")
            nodeWithText("View sync")
            assertNull(InvitationOverview(emptyList(), listOf(first)).inboxStatus())
            clickText("Accepted “Work”")
            assertEquals(false, clicked)
        }
    }
}
