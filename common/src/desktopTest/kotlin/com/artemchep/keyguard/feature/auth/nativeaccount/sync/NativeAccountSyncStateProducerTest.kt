package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudSync
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.copy.DateFormatterJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountPairRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeTransferRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.NativeStorageRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.nativeStorageSize
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemsRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.withScreen
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.NativeAccountLink.PeerRoom
import com.artemchep.keyguard.provider.nativeaccount.link.NativeExchangeResult
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorage
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeInboxReason
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutboxWait
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The hero of a native account on the account's screen, and its sync screen: what each says of a
 * snapshot of the sync, in the account's words, and where each leads.
 */
@Suppress("TooManyFunctions") // One test per sync scenario.
class NativeAccountSyncStateProducerTest {
    private val at = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    /** A link runs and the relay is open. */
    private val live = NativeSyncSnapshot(
        running = true,
        relay = RelayHoldState.Open(self = "me"),
    )

    // ---------------------------------------------------------------- the hero

    @Test
    fun `in sync with one device connected, the hero names it and leads to the sync screen`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel 9", platform = "android")
        val synced = AtomicInteger()
        withScreen { screen ->
            val snapshot = live.copy(presence = mapOf(b.device to NativePeerPresence(connected = true, lastMet = at)))
            val hero = screen.hero(a, snapshot) { synced.incrementAndGet() }
            assertEquals(KeyguardDevicesState.Health.OK, hero.health)
            assertEquals(Icons.Outlined.CloudDone, hero.icon)
            assertEquals("native_sync_in_sync", hero.title)
            assertEquals(a.summaryText(devices = 2), hero.text)
            val route = screen.sync(a, snapshot).route
            assertEquals(route, hero.route)
            assertEquals(listOf("android"), route.peerPlatforms)
            assertEquals(KeyguardDevicesState.Health.OK, route.peersHealth)
            assertEquals("native_sync_peer_connected:Pixel 9", hero.peersText)
            // Connected now: no time since.
            assertNull(hero.lastExchangeAt)
            assertNull(hero.addDevice)

            assertNotNull(hero.onSyncNow).invoke()
            assertEquals(1, synced.get())
            hero.onDetails()
            assertEquals(listOf<Any>(NativeAccountSyncRoute(a.accountId)), screen.routes.toList())
        }
    }

    @Test
    fun `a linked invitation names the sender until first exchange and offers sync now`() = runBlocking {
        val laptop = firstDevice("Laptop")
        val phone = pairDevice(laptop, "Phone")
        withScreen { screen ->
            val waiting = screen.sync(laptop, live, invitedBy = "Phone")
            assertEquals("linked_vault_first_sync_waiting", waiting.title)
            assertEquals("linked_vault_first_sync_storage_hint:Phone", waiting.text)
            assertNotNull(waiting.onSyncNow)
            val met = live.copy(presence = mapOf(phone.device to NativePeerPresence(connected = false, lastMet = at)))
            assertEquals("native_sync_in_sync", screen.sync(laptop, met, invitedBy = "Phone").title)
        }
    }

    @Test
    fun `what waits for one device is counted and named, and for more the devices are counted`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel 9", platform = "android")
        val c = pairDevice(a, "C", label = "Work laptop", platform = "linux")
        withScreen { screen ->
            val one = live.copy(
                outbox = listOf(NativeOutboxWait(b.device, count = 12, oldest = at)),
                presence = mapOf(b.device to NativePeerPresence(connected = false, lastMet = at)),
            )
            val hero = screen.hero(a, one)
            assertEquals(KeyguardDevicesState.Health.WARNING, hero.health)
            assertEquals("native_sync_waiting_for_plural:12,Pixel 9", hero.title)
            assertEquals(a.summaryText(devices = 3), hero.text)
            val route = screen.sync(a, one).route
            assertEquals(route, hero.route)
            assertEquals(listOf("android", "linux"), route.peerPlatforms)
            // Nobody is connected: the time since the last exchange, shown by the screen.
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, route.peersHealth)
            assertNull(hero.peersText)
            assertEquals(at, hero.lastExchangeAt)

            val two = one.copy(outbox = one.outbox + NativeOutboxWait(c.device, count = 1, oldest = at))
            assertEquals("native_sync_waiting_for_devices_plural:2", screen.hero(a, two).title)
        }
    }

    @Test
    fun `a device of another person is named by the person`() = runBlocking {
        val share = smallShare()
        val host = share.host
        val ann = share.ann
        withScreen { screen ->
            val snapshot = live.copy(outbox = listOf(NativeOutboxWait(ann.device, count = 2, oldest = at)))
            val hero = screen.hero(host, snapshot)
            assertEquals("native_sync_waiting_for_plural:2,Ann", hero.title)
            // Never met.
            assertEquals("app_link_device_never_seen", hero.peersText)

            val state = screen.sync(host, snapshot)
            val sending = state.devices.single()
            assertEquals(
                "native_device_of_person:Ann,native_device_label:${shortId(ann.device)}",
                sending.device.label,
            )
            assertEquals(ann.device.toString(), sending.device.id)
        }
    }

    @Test
    fun `alone, the hero offers to add a device instead of a sync`() = runBlocking {
        val a = firstDevice("A")
        withScreen { screen ->
            val hero = screen.hero(a, live)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, hero.health)
            assertEquals("native_devices_alone_title", hero.title)
            assertEquals("native_devices_alone_text", hero.text)
            assertEquals(screen.sync(a, live).route, hero.route)
            assertTrue(hero.route.peerPlatforms.isEmpty())
            assertNull(hero.peersText)
            assertNull(hero.lastExchangeAt)
            assertNotNull(hero.addDevice?.onClick).invoke()
            assertNotNull(screen.sync(a, live).addDevice?.onClick).invoke()
            assertEquals(List(2) { LinkedVaultRoute(a.accountId) }, screen.routes.toList())

            // The route's node of the other devices cannot be clicked: it adds nothing.
            assertEquals("native_sync_no_other_device", screen.sync(a, live).route.peersLabel)
        }
    }

    @Test
    fun `a link that has not reached the relay yet says it connects, not that it is in sync`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val hero = screen.hero(a, live.copy(relay = RelayHoldState.Connecting))
            assertEquals("native_sync_connecting", hero.title)
            assertEquals(Icons.Outlined.CloudSync, hero.icon)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, hero.health)
            assertEquals(a.summaryText(devices = 2), hero.text)
            assertEquals(false, hero.syncing)
            assertNotNull(hero.onSyncNow)
        }
    }

    @Test
    fun `a sync that runs, a relay that fails, and no link each say so`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val syncing = screen.hero(a, live.copy(syncing = true))
            assertEquals("syncstatus_status_syncing", syncing.title)
            assertEquals(KeyguardDevicesState.Health.WARNING, syncing.health)
            assertTrue(syncing.syncing)
            // Not again while it runs.
            assertNull(syncing.onSyncNow)

            val failed = screen.hero(
                a,
                live.copy(relay = RelayHoldState.Connecting, relayFailure = SyncFailureCause.RELAY_NETWORK),
            )
            assertEquals("app_link_status_relay_failed", failed.title)
            assertEquals("native_sync_relay_error_network", failed.text)
            assertEquals(KeyguardDevicesState.Health.ERROR, failed.route.relayHealth)
            assertEquals(KeyguardDevicesState.Health.ERROR, failed.health)
            val reasons = mapOf(
                SyncFailureCause.RELAY_REFUSED to "native_sync_relay_error_refused",
                SyncFailureCause.RELAY_BUSY to "native_sync_relay_error_busy",
                SyncFailureCause.RELAY_OTHER to "native_sync_relay_error_other",
                SyncFailureCause.RELAY_INCOMPATIBLE to "app_link_status_relay_incompatible",
            )
            reasons.forEach { (cause, text) ->
                assertEquals(text, screen.hero(a, live.copy(relay = null, relayFailure = cause)).text)
            }

            val paused = screen.hero(a, NativeSyncSnapshot())
            assertEquals("native_sync_paused", paused.title)
            assertEquals("native_sync_paused_text", paused.text)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, paused.health)
            assertNotNull(paused.onSyncNow)
        }
    }

    @Test
    fun `a sync that failed says so once on each screen, and can be tried again`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val failure = BitwardenMeta.LastSyncResult.Failure(at, causeCode = SyncFailureCause.SYNC.code)
            val snapshot = live.copy(syncFailure = failure, lastSync = NativeExchangeResult(done = true))
            val hero = screen.hero(a, snapshot)
            assertEquals("syncstatus_status_failed", hero.title)
            assertEquals("syncstatus_issue_retry_text", hero.text)
            assertEquals(KeyguardDevicesState.Health.ERROR, hero.health)
            assertNotNull(hero.onSyncNow)
            val state = screen.sync(a, snapshot)
            assertEquals("syncstatus_status_failed", state.title)
            assertEquals("syncstatus_issue_retry_text", state.text)
            assertNotNull(state.onSyncNow)
            // The relay is not what failed.
            assertEquals(KeyguardDevicesState.Health.OK, state.relay.health)
        }
    }

    @Test
    fun `an app too old for the account says so, and offers no sync that would not help`() = runBlocking {
        val a = firstDevice("A")
        takeByHand(a, a, Bundle(statements = listOf(a.laterBuildSettings(2uL))))
        withScreen { screen ->
            val hero = screen.hero(a, live)
            assertEquals("native_sync_too_old", hero.title)
            assertEquals("native_account_too_old", hero.text)
            assertNull(hero.onSyncNow)
            val state = screen.sync(a, live)
            assertEquals("native_sync_too_old", state.title)
            assertEquals("native_sync_read_only", state.text)
            assertNull(state.onSyncNow)
        }
    }

    @Test
    fun `a removed device says so, and syncs no more`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        assertIs<NativeHostAnswer.Signed>(a.removeDevice(a.device))
        withScreen { screen ->
            val stale = live.copy(presence = mapOf(b.device to NativePeerPresence(connected = true, lastMet = at)))
            val hero = screen.hero(a, stale)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, hero.route.relayHealth)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, hero.route.peersHealth)
            assertEquals("native_sync_removed", hero.title)
            assertEquals("native_sync_read_only", hero.text)
            assertEquals(KeyguardDevicesState.Health.ERROR, hero.health)
            assertNull(hero.onSyncNow)
            assertNull(hero.addDevice)
            val state = screen.sync(a, stale)
            assertNull(state.peersText)
            assertEquals(at, state.lastExchangeAt)
            assertNull(state.onSyncNow)
            assertNull(state.onAttachmentDownloadsChange)
            // The other devices are still listed, and none of them as connected.
            val device = state.devices.single().device
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, device.health)
            assertEquals(at, device.lastSeen?.at)

            // A sync that runs all the same moves nothing on its red card.
            val running = live.copy(syncing = true)
            assertEquals(false, screen.hero(a, running).syncing)
            val sync = screen.sync(a, running)
            assertEquals("native_sync_removed", sync.title)
            assertEquals(false, sync.syncing)
            assertEquals(false, sync.route.busy)
        }
    }

    // ---------------------------------------------------------------- the sync screen

    /** What waits each way for Pixel 9, and a check of the mailbox that took something. */
    private fun busySnapshot(pixel: SyncDevice) = live.copy(
        lastRound = NativeFetchRound(taken = 3, refused = 1, end = NativeFetchEnd.Done),
        lastRoundAt = at,
        outbox = listOf(NativeOutboxWait(pixel.device, count = 3, oldest = at)),
        inbox = mapOf(NativeInboxReason.Earlier to 5, NativeInboxReason.Key to 2),
        overLimit = listOf(pixel.device),
    )

    @Test
    fun `a pending storage query does not hold the sync screen open on loading`() = runBlocking {
        val device = firstDevice("A")
        withScreen { screen ->
            val states = screen.create().nativeAccountSyncStateProducer(
                accountId = device.accountId,
                dates = DateFormatterJvm(LeContext()),
                people = device.peopleQuery(),
                snapshots = flowOf(live),
                tokenFlow = flowOf(device.token),
                hasLinkedDevices = flowOf(true),
                storage = MutableSharedFlow(),
                onSyncNow = {},
            )
            val loaded = withTimeout(10.seconds) { states.mapNotNull { it.getOrNull() }.first() }
            assertNull(loaded.storage)
        }
    }

    @Test
    fun `the sync screen shows the route and the relay`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel 9", platform = "android")
        withScreen { screen ->
            val state = screen.sync(a, busySnapshot(b))
            assertEquals("native_sync_waiting_for_plural:3,Pixel 9", state.title)
            assertEquals(KeyguardDevicesState.Health.WARNING, state.health)
            assertEquals("app_link_device_never_seen", state.peersText)

            // The route: this device, the relay, the other one; changes wait both ways.
            val route = state.route
            assertEquals(CurrentPlatform.keyguardPlatformName(), route.thisPlatform)
            assertEquals("app_link_this_device", route.thisLabel)
            assertEquals("app_link_connection_default_relay", route.relayLabel)
            assertEquals(KeyguardDevicesState.Health.OK, route.relayHealth)
            assertEquals(listOf("android"), route.peerPlatforms)
            assertEquals("native_devices_count_plural:1", route.peersLabel)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, route.peersHealth)
            // The live route stays a line, through the relay.
            assertNull(route.directHealth)
            assertTrue(route.sending && route.receiving)
            assertEquals(false, route.busy)

            // The relay of the token: Keyguard's.
            assertEquals(
                NativeAccountSyncState.Relay(
                    name = "app_link_connection_default_relay",
                    health = KeyguardDevicesState.Health.OK,
                    status = "app_link_status_relay_connected",
                    error = null,
                ),
                state.relay,
            )
            state.onRelaySettings()
            assertEquals(NativeAccountRelayRoute(a.accountId), screen.routes.single())
            // Nothing read of what it takes here: nothing shown of it.
            assertNull(state.storage)
            assertNotNull(state.onSyncNow)
            assertNull(state.addDevice)
        }
    }

    @Test
    fun `outgoing dots only reach peers that have changes waiting for them`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        withScreen { screen ->
            val presence = NativePeerPresence(connected = true, lastMet = at)
            val waiting = busySnapshot(b)
            val other = screen.sync(a, waiting.copy(presence = mapOf(c.device to presence)))
            assertTrue(other.route.sending)
            assertEquals(false, other.route.sendingToPeers)
            val recipient = screen.sync(a, waiting.copy(presence = mapOf(b.device to presence)))
            assertTrue(recipient.route.sendingToPeers)
        }
    }

    @Test
    fun `the sync screen shows what waits each way and the last check`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel 9", platform = "android")
        withScreen { screen ->
            val state = screen.sync(a, busySnapshot(b))
            // What waits to be sent, in the shape of the devices' kit.
            val sending = state.devices.single()
            assertEquals("Pixel 9", sending.device.label)
            assertEquals("android", sending.device.platform)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, sending.device.health)
            assertEquals("app_link_device_never_seen", sending.device.statusText)
            assertEquals("native_sync_changes_plural:3", sending.changes)
            assertEquals(at, sending.oldest)

            // What waits here: by reason in the order a change goes through them, then the limits.
            assertEquals(
                listOf("reason.Key", "reason.Earlier", "limit.${b.device}"),
                state.waiting.map { it.key },
            )
            assertEquals(
                listOf(
                    "native_sync_waiting_key_title",
                    "native_sync_waiting_earlier_changes_title",
                    "native_sync_over_limit:Pixel 9",
                ),
                state.waiting.map { it.title },
            )
            assertEquals(
                listOf(
                    "native_sync_waiting_key_text",
                    "native_sync_waiting_earlier_changes_text",
                    "native_sync_over_limit_reset_text",
                ),
                state.waiting.map { it.text },
            )
            assertEquals(
                listOf("native_sync_changes_plural:2", "native_sync_changes_plural:5", null),
                state.waiting.map { it.count },
            )

            assertEquals(
                NativeAccountSyncState.Mailbox(
                    health = KeyguardDevicesState.Health.OK,
                    title = "native_sync_mailbox_taken_plural:3",
                    text = "native_sync_mailbox_refused_plural:1",
                    at = at,
                ),
                state.mailbox,
            )
        }
    }

    @Test
    fun `incoming changes alone keep the account and sync screen out of the in sync state`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        val snapshot = live.copy(inbox = mapOf(NativeInboxReason.Key to 2))
        withScreen { screen ->
            val state = screen.sync(a, snapshot)
            assertEquals("native_sync_waiting_section_title", state.title)
            assertEquals(state.title, screen.hero(a, snapshot).title)
            assertEquals(KeyguardDevicesState.Health.WARNING, state.health)
            assertTrue(state.route.receiving)
            assertEquals("native_sync_waiting_key_title", state.waiting.single().title)
        }
    }

    @Test
    fun `nothing waiting leaves the lists empty, and the route quiet`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        withScreen { screen ->
            val snapshot = live.copy(
                presence = mapOf(b.device to NativePeerPresence(connected = true, lastMet = at)),
                // A device that is no longer active waits for nothing.
                outbox = listOf(NativeOutboxWait(Id.of(byteArrayOf(9)), 4, at)),
            )
            val state = screen.sync(a, snapshot)
            assertEquals("native_sync_in_sync", state.title)
            assertEquals(listOf(null), state.devices.map { it.changes })
            assertEquals(emptyList(), state.waiting)
            assertEquals(KeyguardDevicesState.Health.OK, state.route.peersHealth)
            assertEquals(false, state.route.sending)
            assertEquals(false, state.route.receiving)
            // A link that holds the relay and has not checked yet.
            assertEquals(
                NativeAccountSyncState.Mailbox(
                    health = KeyguardDevicesState.Health.NEUTRAL,
                    title = "native_sync_mailbox_not_yet",
                    text = null,
                    at = null,
                ),
                state.mailbox,
            )
        }
    }

    @Test
    fun `the last exchange never replaces a more specific explanation`() = runBlocking {
        val a = firstDevice("A")
        val last = NativeExchangeResult(done = true)
        withScreen { screen ->
            val alone = screen.sync(a, live.copy(lastSync = last.copy(done = false)))
            assertEquals("native_devices_alone_text", alone.text)
            pairDevice(a, "B")
            val paused = screen.sync(a, NativeSyncSnapshot(lastSync = last))
            assertEquals("native_sync_paused_text", paused.text)
            val failed = screen.sync(a, live.copy(lastSync = last, relayFailure = SyncFailureCause.RELAY_NETWORK))
            assertEquals("native_sync_relay_error_network", failed.text)
        }
    }

    @Test
    fun `the last exchange and unfinished mailbox work are shown separately`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val mailbox = NativeMailboxStatus(round = null, at = at, incomplete = true)
            val result = NativeExchangeResult(done = true, mailbox = mailbox)
            val done = screen.sync(a, live.copy(lastSync = result))
            assertEquals("native_sync_last_done", done.text)
            assertEquals("native_sync_mailbox_incomplete", done.mailbox?.title)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, done.mailbox?.health)
            val empty = screen.sync(a, live.copy(lastSync = result.copy(done = false)))
            assertEquals("native_sync_no_exchange", empty.title)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, empty.health)
        }
    }

    @Test
    fun `the relay and the mailbox say how they failed, and nothing where no link runs`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val failed = screen.sync(
                a,
                live.copy(
                    relay = RelayHoldState.Disconnected(RelayError.Timeout),
                    relayFailure = SyncFailureCause.RELAY_NETWORK,
                    lastRoundAt = at,
                    mailboxLimited = true,
                ),
            )
            assertEquals(KeyguardDevicesState.Health.ERROR, failed.relay.health)
            assertEquals("app_link_status_relay_failed", failed.relay.status)
            assertEquals("native_sync_relay_error_network", failed.relay.error)
            assertEquals(KeyguardDevicesState.Health.ERROR, failed.route.relayHealth)
            // A round that came to nothing failed.
            val mailbox = assertNotNull(failed.mailbox)
            assertEquals("native_sync_mailbox_failed", mailbox.title)
            assertEquals("native_sync_mailbox_limited", mailbox.text)
            assertEquals(KeyguardDevicesState.Health.ERROR, mailbox.health)

            val incompatible = screen.sync(
                a,
                live.copy(relay = null, relayFailure = SyncFailureCause.RELAY_INCOMPATIBLE),
            )
            assertEquals("app_link_status_relay_incompatible", incompatible.relay.status)
            assertNull(incompatible.relay.error)

            val connecting = screen.sync(a, live.copy(relay = RelayHoldState.Connecting))
            assertEquals(KeyguardDevicesState.Health.WARNING, connecting.relay.health)
            assertEquals("app_link_status_relay_connecting", connecting.relay.status)

            val paused = screen.sync(a, NativeSyncSnapshot())
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, paused.relay.health)
            assertEquals("app_link_status_relay_offline", paused.relay.status)
            assertNull(paused.mailbox)
        }
    }

    @Test
    fun `a relay lost a moment ago connects on the card and in its row, neither red nor offline`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        // With relay storage on, off, and between two runs of the link.
        val lost = listOf(
            live.copy(relay = RelayHoldState.Disconnected(RelayError.Timeout)),
            live.copy(
                relay = null,
                rooms = mapOf(b.device to PeerRoom(joined = false, present = false, error = RelayError.Timeout)),
            ),
            live.copy(relay = null),
        )
        withScreen { screen ->
            lost.forEach { snapshot ->
                val hero = screen.hero(a, snapshot)
                assertEquals("native_sync_connecting", hero.title)
                assertEquals(KeyguardDevicesState.Health.NEUTRAL, hero.health)
                val state = screen.sync(a, snapshot)
                assertEquals("native_sync_connecting", state.title)
                assertEquals("app_link_status_relay_connecting", state.relay.status)
                assertEquals(KeyguardDevicesState.Health.WARNING, state.relay.health)
                assertNull(state.relay.error)
            }
        }
    }

    @Test
    fun `a link that keeps failing on its own is a failed sync, and says nothing of the relay`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val broken = live.copy(relay = null, relayFailure = SyncFailureCause.SYNC)
            assertEquals("syncstatus_status_failed", screen.hero(a, broken).title)
            val relay = screen.sync(a, broken).relay
            assertEquals("app_link_status_relay_connecting", relay.status)
            assertNull(relay.error)
        }
    }

    @Test
    fun `a link with nobody to sync with does not say it connects`() = runBlocking {
        val a = firstDevice("A")
        withScreen { screen ->
            val relay = screen.sync(a, live.copy(relay = null)).relay
            assertEquals("app_link_status_relay_offline", relay.status)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, relay.health)
        }
    }

    @Test
    fun `a sync that runs goes both ways on the route, and the screen offers no other`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val state = screen.sync(a, live.copy(syncing = true))
            assertTrue(state.syncing)
            assertTrue(state.route.busy)
            assertNull(state.onSyncNow)
        }
    }

    @Test
    fun `on this device shows the total, each part that takes anything, and the files only on other devices`() =
        runBlocking {
            val a = firstDevice("A")
            pairDevice(a, "B")
            withScreen { screen ->
                val stored = NativeStorage(
                    items = 40_000_000,
                    files = 20_000_000,
                    fileCount = 12,
                    waiting = 1_000_000,
                    elsewhere = 3,
                    elsewhereBytes = 120_000_000,
                )
                val state = screen.sync(a, live, stored)
                val storage = assertNotNull(state.storage)
                assertNotNull(state.onManageStorage).invoke()
                assertEquals(NativeStorageRoute(a.accountId), screen.routes.single())
                assertEquals(nativeStorageSize(61_000_000), storage.total)
                assertEquals(
                    listOf(
                        NativeAccountSyncState.Segment(
                            kind = NativeAccountSyncState.StorageKind.Items,
                            bytes = 40_000_000,
                            label = "native_storage_items",
                            size = nativeStorageSize(40_000_000),
                        ),
                        NativeAccountSyncState.Segment(
                            kind = NativeAccountSyncState.StorageKind.Files,
                            bytes = 20_000_000,
                            label = "native_storage_files",
                            size = nativeStorageSize(20_000_000),
                        ),
                        NativeAccountSyncState.Segment(
                            kind = NativeAccountSyncState.StorageKind.Waiting,
                            bytes = 1_000_000,
                            label = "native_storage_waiting",
                            size = nativeStorageSize(1_000_000),
                        ),
                    ),
                    storage.segments,
                )
                assertEquals(
                    "generic_detail_pair:native_storage_elsewhere_plural:3,${nativeStorageSize(120_000_000)}",
                    storage.elsewhere,
                )
            }
        }

    @Test
    fun `a part that takes nothing is left out, and the items stay where nothing takes anything`() = runBlocking {
        val a = firstDevice("A")
        pairDevice(a, "B")
        withScreen { screen ->
            val none = NativeStorage(
                items = 0,
                files = 0,
                fileCount = 0,
                waiting = 0,
                elsewhere = 0,
                elsewhereBytes = 0,
            )

            // Items alone: one part, and no file only on other devices.
            val items = assertNotNull(screen.sync(a, live, none.copy(items = 5_000)).storage)
            assertEquals(listOf(NativeAccountSyncState.StorageKind.Items), items.segments.map { it.kind })
            assertEquals(nativeStorageSize(5_000), items.total)
            assertNull(items.elsewhere)

            // Files and what waits, without items.
            val files = assertNotNull(screen.sync(a, live, none.copy(files = 300, fileCount = 1, waiting = 7)).storage)
            assertEquals(
                listOf(NativeAccountSyncState.StorageKind.Files, NativeAccountSyncState.StorageKind.Waiting),
                files.segments.map { it.kind },
            )

            // Nothing at all: still the items, at nothing.
            val empty = assertNotNull(screen.sync(a, live, none).storage)
            assertEquals(listOf(NativeAccountSyncState.StorageKind.Items), empty.segments.map { it.kind })
            assertEquals(listOf(0L), empty.segments.map { it.bytes })
            assertEquals(nativeStorageSize(0), empty.total)
        }
    }
}

class NativeTransferSyncTest {
    private val at = Instant.fromEpochMilliseconds(1_700_000_000_000L)
    private val live = NativeSyncSnapshot(running = true, relay = RelayHoldState.Open(self = "me"))

    @Test
    fun relaySizeKeepsTheQueueHeadlineAndNeverOverridesALivePathOrAnEmptyQueue() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel")
        val c = pairDevice(a, "C", label = "Mac")
        val limited = live.copy(
            mailboxLimited = true,
            deviceIssues = mapOf(b.device to NativeDeviceIssue.RelaySize(a.device)),
            outbox = listOf(NativeOutboxWait(b.device, 3, at)),
            presence = mapOf(c.device to NativePeerPresence(true, at)),
        )
        withScreen { screen ->
            val queued = screen.sync(a, limited)
            assertEquals("native_sync_waiting_for_plural:3,Pixel", queued.title)
            assertEquals("native_device_relay_size", queued.devices.first().device.statusText)
            assertEquals("native_sync_changes_plural:3", queued.devices.first().changes)
            assertEquals(at, queued.devices.first().oldest)
            assertEquals("native_device_connected", queued.devices.last().device.statusText)
            assertEquals(KeyguardDevicesState.Health.OK, queued.route.relayHealth)
            assertTrue(queued.route.peersNeedAttention)
            val other = screen.sync(a, limited.copy(outbox = listOf(NativeOutboxWait(c.device, 1, at))))
            assertFalse(other.route.peersNeedAttention)
            val connected = screen.sync(a, limited.copy(presence = mapOf(b.device to NativePeerPresence(true, at))))
            assertEquals("native_device_connected", connected.devices.first().device.statusText)
            assertFalse(connected.route.peersNeedAttention)
        }
    }

    @Test
    fun deviceWarningsOverrideSuccessAcrossSurfacesAndKeepQueueFacts() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel")
        val c = pairDevice(a, "C", label = "Mac")
        val snapshot = live.copy(
            lastSync = NativeExchangeResult(done = true),
            presence = mapOf(b.device to NativePeerPresence(true, at), c.device to NativePeerPresence(true, at)),
            deviceIssues = mapOf(
                b.device to NativeDeviceIssue.VersionMismatch(a.device),
                c.device to NativeDeviceIssue.DailyLimit(b.device, at),
                a.device to NativeDeviceIssue.VersionMismatch(a.device),
            ),
        )
        withScreen { screen ->
            val state = screen.sync(a, snapshot)
            assertEquals("native_sync_devices_attention_plural:1", state.title)
            assertEquals(state.title, screen.hero(a, snapshot).title)
            assertEquals(a.summaryText(devices = 3), state.text)
            assertNull(state.lastExchangeAt)
            assertNull(state.peersText)
            assertTrue(state.route.peersNeedAttention)
            assertEquals(KeyguardDevicesState.Health.WARNING, state.route.peerAccent)
            assertEquals(KeyguardDevicesState.Health.OK, state.route.peersHealth)
            assertEquals(KeyguardDevicesState.Health.OK, state.route.relayHealth)
            val pixel = state.devices.first().device
            assertEquals("Pixel", pixel.label)
            assertEquals("native_device_versions", pixel.statusText)
            assertEquals(KeyguardDevicesState.Health.WARNING, pixel.health)
            assertNull(pixel.lastSeen)
            assertEquals("native_device_connected", state.devices.last().device.statusText)

            val waiting = screen.sync(a, snapshot.copy(outbox = listOf(NativeOutboxWait(b.device, 3, at))))
            assertEquals("native_sync_waiting_for_plural:3,Pixel", waiting.title)
            assertEquals(a.summaryText(devices = 3), waiting.text)
            assertEquals("native_sync_changes_plural:3", waiting.devices.first().changes)
            assertEquals(at, waiting.devices.first().oldest)
            assertEquals("native_device_versions", waiting.devices.first().device.statusText)
            assertFalse(waiting.route.sendingToPeers)

            val paused = screen.sync(
                a,
                snapshot.copy(deviceIssues = mapOf(b.device to NativeDeviceIssue.DailyLimit(a.device, at))),
            )
            assertEquals("native_transfer_reached", paused.devices.first().device.statusText)
            val recovered = screen.sync(a, snapshot.copy(deviceIssues = emptyMap()))
            assertEquals("native_sync_in_sync", recovered.title)
            assertFalse(recovered.route.peersNeedAttention)
        }
    }

    @Test
    fun onlyTheSharedVaultOwnerCanFollowALimitForAnIdentifiedPerson() = runBlocking {
        val share = smallShare()
        val owner = share.host
        val ann = share.ann
        withScreen { screen ->
            val limits = live.copy(overLimit = listOf(ann.person, ann.device))
            val rows = screen.sync(owner, limits).waiting
            assertEquals("native_sync_over_limit:Ann", rows.first().title)
            assertNull(rows.last().onShowLimits)
            assertNotNull(rows.first().onShowLimits).invoke()
            val expected =
                NativeTransferRoute(owner.accountId, owner.device, ann.device, NativeTransferRoute.Kind.Limits)
            assertEquals(expected, screen.routes.single())
            val other = screen.sync(ann, live.copy(overLimit = listOf(owner.person)))
            assertNull(other.waiting.single().onShowLimits)
        }
    }

    @Test
    fun ownChangesUseTheOwnersShareAcrossDevices() = runBlocking {
        val host = smallShare().host
        val tablet = pairDevice(host, "Tablet")
        withScreen { screen ->
            val row = screen.sync(host, live.copy(overLimit = listOf(host.person))).waiting.single()
            assertEquals("native_sync_over_limit_own", row.title)
            assertNotNull(row.onShowLimits).invoke()
            assertEquals(
                NativeTransferRoute(host.accountId, host.device, tablet.device, NativeTransferRoute.Kind.Limits),
                screen.routes.single(),
            )
        }
    }

    @Test
    fun peopleWithTheSameNameHaveDifferentLimitRowsAndTargets() = runBlocking {
        val share = smallShare()
        val host = share.host
        val other = inviteGuest(host, "Ann")
        withScreen { screen ->
            val people = listOf(share.ann, other)
            val rows = screen.sync(host, live.copy(overLimit = people.map { it.person })).waiting
            assertEquals(people.size, rows.size)
            people.zip(rows).forEach { (person, row) ->
                assertTrue(shortId(person.person) in row.title)
                assertNotNull(row.onShowLimits).invoke()
                val route =
                    NativeTransferRoute(host.accountId, host.device, person.device, NativeTransferRoute.Kind.Limits)
                assertEquals(route, screen.routes.last())
            }
        }
    }

    @Test
    fun mailboxRetryBelongsToTheLastCheckAndKeepsPartialCounts() = runBlocking {
        val a = firstDevice()
        pairDevice(a, "B")
        val dates = DateFormatterJvm(LeContext())
        val retry =
            NativeFetchRound(taken = 2, left = 3, failed = 1, end = NativeFetchEnd.RetryLater, retryAfterSeconds = 120)
        withScreen { screen ->
            suspend fun check(round: NativeFetchRound) = assertNotNull(
                screen.sync(a, live.copy(lastRoundAt = at, lastRound = round)).mailbox,
            )
            val delayed = check(retry)
            assertEquals(
                "native_sync_mailbox_retry_until:${dates.formatDateTimeWithSeconds(at + 120.seconds)}",
                delayed.title,
            )
            assertEquals(
                "native_sync_mailbox_taken_plural:2, native_sync_mailbox_failed_plural:1, " +
                    "native_sync_mailbox_remaining_plural:3",
                delayed.text,
            )
            for (delay in listOf(null, -1L, 0L, Long.MAX_VALUE)) {
                assertEquals("native_sync_mailbox_retry", check(retry.copy(retryAfterSeconds = delay)).title)
            }
            assertEquals(
                "native_sync_mailbox_taken_plural:2",
                check(retry.copy(end = NativeFetchEnd.Done, failed = 0)).title,
            )
            val newer = live.copy(
                lastSync = NativeExchangeResult(done = false, mailbox = NativeMailboxStatus(retry, at)),
                lastRoundAt = at + 1.seconds,
                lastRound = NativeFetchRound(),
            )
            assertEquals("native_sync_mailbox_nothing", screen.sync(a, newer).mailbox?.title)
        }
    }
}

class NativeSyncItemListsTest {
    private val at = Instant.fromEpochMilliseconds(1_700_000_000_000L)
    private val live = NativeSyncSnapshot(running = true, relay = RelayHoldState.Open(self = "me"))

    @Test
    fun aCompletedSyncCanStillHaveConflictsToReview() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        withScreen { screen ->
            val snapshot = live.copy(presence = mapOf(b.device to NativePeerPresence(connected = true, lastMet = at)))
            val clear = screen.sync(a, snapshot)
            assertEquals(0, clear.conflictCount)
            assertNull(clear.onShowConflicts)
            val state = screen.sync(a, snapshot, conflictCount = 2)
            assertEquals("native_sync_in_sync", state.title)
            assertEquals(clear.health, state.health)
            assertEquals(2, state.conflictCount)
            assertNull(state.onShowWaiting)
            assertNotNull(state.onShowConflicts).invoke()
            assertEquals(NativeItemsRoute(a.accountId, NativeItemsRoute.Kind.Conflicts), screen.routes.single())
        }
    }

    @Test
    fun `a waiting item replaces the peer on the card and keeps it on Sync`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel 9", platform = "android")
        val snapshot = live.copy(
            presence = mapOf(b.device to NativePeerPresence(connected = true, lastMet = at)),
            itemWaits = DItemWaits.Waiting(2, false, true, false),
        )
        withScreen { screen ->
            val hero = screen.hero(a, snapshot)
            assertEquals("native_waiting_headline", hero.title)
            assertEquals("native_waiting_count_plural:2", hero.text)
            assertNull(hero.peersText)
            assertNull(hero.lastExchangeAt)
            val state = screen.sync(a, snapshot)
            assertEquals("native_sync_peer_connected:Pixel 9", state.peersText)
            assertEquals("native_waiting_values_text", state.text)
            assertNotNull(state.onShowWaiting).invoke()
            assertEquals(NativeItemsRoute(a.accountId), screen.routes.last())
        }
    }
}

class NativeAttachmentDownloadSettingTest {
    @Test
    fun `the download setting saves the active choice and the last pending choice on exit`() = runBlocking {
        val device = firstDevice("A")
        withScreen { screen ->
            val writing = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val saved = CompletableDeferred<Unit>()
            val writes = mutableListOf<NativeAttachmentDownloads>()
            val state = screen.sync(device, downloads = NativeAttachmentDownloads.UpTo16MiB) { rule ->
                if (rule == NativeAttachmentDownloads.OnDemand) {
                    writing.complete(Unit)
                    resume.await()
                }
                writes += rule
                if (rule == NativeAttachmentDownloads.UpTo1MiB) saved.complete(Unit)
            }
            assertEquals(NativeAttachmentDownloads.UpTo16MiB, state.attachmentDownloads)
            val choose = assertNotNull(state.onAttachmentDownloadsChange)
            choose(NativeAttachmentDownloads.OnDemand)
            withTimeout(10.seconds) { writing.await() }
            choose(NativeAttachmentDownloads.All)
            choose(NativeAttachmentDownloads.UpTo4MiB)
            choose(NativeAttachmentDownloads.UpTo1MiB)
            screen.screenScope.cancel()
            resume.complete(Unit)
            withTimeout(10.seconds) { saved.await() }
            assertEquals(listOf(NativeAttachmentDownloads.OnDemand, NativeAttachmentDownloads.UpTo1MiB), writes)
        }
    }

    @Test
    fun `a failed download setting write leaves the next choice usable`() = runBlocking {
        val device = firstDevice("A")
        withScreen { screen ->
            val failure = IllegalStateException("Write failed")
            val started = CompletableDeferred<Unit>()
            val saved = CompletableDeferred<NativeAttachmentDownloads>()
            val state = screen.sync(device) { rule ->
                if (rule == NativeAttachmentDownloads.All) {
                    started.complete(Unit)
                    throw failure
                }
                saved.complete(rule)
            }
            val choose = assertNotNull(state.onAttachmentDownloadsChange)
            choose(NativeAttachmentDownloads.All)
            withTimeout(10.seconds) { started.await() }
            choose(NativeAttachmentDownloads.OnDemand)
            assertEquals(NativeAttachmentDownloads.OnDemand, withTimeout(10.seconds) { saved.await() })
            assertEquals(failure, screen.messages.single())
        }
    }
}

/** How the hero and the sync screen of an account add its first other device. */
class NativeSyncAddDeviceTest {
    @Test
    fun `alone and without linked devices, the hero and the sync screen ask who shows the code`() = runBlocking {
        val a = firstDevice("A")
        val live = NativeSyncSnapshot(running = true, relay = RelayHoldState.Open(self = "me"))
        withScreen { screen ->
            val hero = screen.hero(a, live, hasLinkedDevices = false)
            val sync = screen.sync(a, live, hasLinkedDevices = false)
            for (add in listOf(hero.addDevice, sync.addDevice)) {
                assertNull(assertNotNull(add).onClick)
                screen.routes.clear()
                add.actions.forEach { (it as FlatItemAction).onClick!!() }
                assertEquals(
                    listOf(PairingMode.SCAN_CODE, PairingMode.SHOW_CODE)
                        .map { NativeAccountPairRoute(a.accountId, mode = it) },
                    screen.routes.toList(),
                )
            }
        }
    }
}

/** The account's type and how many devices it is on, as the hero says them. */
private fun SyncDevice.summaryText(devices: Int): String =
    "generic_detail_pair:${token.type.labelRes.key},native_devices_count_plural:$devices"

private suspend fun NativeFakeScreen.hero(
    device: SyncDevice,
    snapshot: NativeSyncSnapshot,
    hasLinkedDevices: Boolean = true,
    onSyncNow: () -> Unit = {},
): NativeVaultHeroState = withTimeout(30.seconds) {
    create()
        .nativeVaultHeroFlow(
            people = device.peopleQuery().peopleNow(device.accountId),
            snapshots = flowOf(snapshot),
            tokenFlow = flowOf(device.token),
            hasLinkedDevices = flowOf(hasLinkedDevices),
            onSyncNow = onSyncNow,
        )
        .mapNotNull { it }
        .first()
}

private suspend fun NativeFakeScreen.sync(
    device: SyncDevice,
    snapshot: NativeSyncSnapshot = NativeSyncSnapshot(),
    storage: NativeStorage? = null,
    conflictCount: Int = 0,
    downloads: NativeAttachmentDownloads = device.token.attachmentDownloads,
    invitedBy: String? = null,
    hasLinkedDevices: Boolean = true,
    save: suspend (NativeAttachmentDownloads) -> Unit = {},
): NativeAccountSyncState = withTimeout(30.seconds) {
    create()
        .nativeAccountSyncStateProducer(
            accountId = device.accountId,
            dates = DateFormatterJvm(LeContext()),
            people = device.peopleQuery(),
            snapshots = flowOf(snapshot),
            tokenFlow = flowOf(
                device.token.copy(
                    attachmentDownloads = downloads,
                    invitation = invitedBy?.let { NativeAccountToken.Invitation(it, "Work") },
                    installedBeforePeer = invitedBy != null,
                ),
            ),
            hasLinkedDevices = flowOf(hasLinkedDevices),
            storage = flowOf(storage),
            conflictCounts = flowOf(conflictCount),
            onAttachmentDownloadsChange = save,
            onSyncNow = {},
        )
        .mapNotNull { (it as? Loadable.Ok)?.value }
        .first { storage == null || it.storage != null }
}
