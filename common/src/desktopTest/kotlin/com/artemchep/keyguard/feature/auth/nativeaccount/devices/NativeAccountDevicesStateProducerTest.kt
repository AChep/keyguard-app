package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountPairRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.accountChanges
import com.artemchep.keyguard.feature.auth.nativeaccount.answerPassword
import com.artemchep.keyguard.feature.auth.nativeaccount.assertQuiet
import com.artemchep.keyguard.feature.auth.nativeaccount.click
import com.artemchep.keyguard.feature.auth.nativeaccount.items
import com.artemchep.keyguard.feature.auth.nativeaccount.people
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.auth.nativeaccount.wrapSeed
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.pairing.statementIds
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_device_cut_off
import com.artemchep.keyguard.res.native_device_remove_replaced
import com.artemchep.keyguard.res.native_device_report_lost
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The devices screen of a native account: each device of the person in the shape of the linked
 * devices kit, how this device reaches it, and the ways to remove it that the person's role
 * allows; each way reaches its command through the same dialogs as before, with the result in
 * what the screen shows afterwards.
 */
@Suppress("TooManyFunctions") // The cases, and the screen's helpers.
class NativeAccountDevicesStateProducerTest {
    // ---------------------------------------------------------------- what the screen shows

    @Test
    fun detailsOpenForLocalActiveAndRemovedDevices() = runBlocking {
        val host = firstDevice()
        val peer = pairDevice(host, "B")
        val screen = NativeFakeScreen()
        try {
            val before = screen.devices(host)
            val active = before.peers.single()
            assertTrue(active.details === active.meshActions.first())
            before.thisDevice.details?.onClick?.invoke()
            active.details.onClick?.invoke()
            host.removeDevice(peer.device, lost = true)
            screen.devices(host).removed.single().details?.onClick?.invoke()
            val here = NativeDeviceDetailsRoute(host.accountId, host.device)
            val there = NativeDeviceDetailsRoute(host.accountId, peer.device)
            assertEquals(listOf(here, there, there), screen.routes.toList())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `the devices are the kit's rows, this one with its platform, the others by name, the removed apart`() =
        runBlocking {
            val a = firstDevice("A")
            val work = pairDevice(a, "B", label = "Work laptop", platform = "linux")
            val phone = pairDevice(a, "C", label = "alpha phone", platform = "android")
            val unnamed = pairDevice(a, "D")
            val old = pairDevice(a, "E", label = "Old tablet", platform = "ios")
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(old.device))
            val screen = NativeFakeScreen()
            try {
                val state = screen.devices(a)
                // This device: its platform, though its `deviceAdd` has none, and no status.
                val thisDevice = state.thisDevice
                assertTrue(thisDevice.isThisDevice)
                assertEquals("native_device_label:${shortId(a.device)}", thisDevice.label)
                assertEquals(CurrentPlatform.keyguardPlatformName(), thisDevice.platform)
                assertNull(thisDevice.fingerprint)
                assertNull(thisDevice.health)
                assertNull(thisDevice.statusText)
                assertNull(thisDevice.lastSeen)
                // The others: named ones first, by name whatever its case; then the rest, by id.
                assertEquals(
                    listOf("alpha phone", "Work laptop", "native_device_label:${shortId(unnamed.device)}"),
                    state.peers.map { it.label },
                )
                assertEquals(listOf(phone, work, unnamed).map { it.device.toString() }, state.peers.map { it.id })
                val fingerprints = listOf(shortId(phone.device), shortId(work.device), null)
                assertEquals(fingerprints, state.peers.map { it.fingerprint })
                // An unknown platform shows as a device of any kind.
                assertEquals(listOf("android", "linux", ""), state.peers.map { it.platform })
                // None was ever met.
                state.peers.forEach { peer ->
                    assertEquals(KeyguardDevicesState.Health.NEUTRAL, peer.health)
                    assertEquals("app_link_device_never_seen", peer.statusText)
                    assertNull(peer.lastSeen)
                }
                // A replaced device can still be cut off without counting as a peer.
                val removed = state.removed.single()
                assertEquals(old.device.toString(), removed.id)
                assertEquals("Old tablet", removed.label)
                assertEquals("ios", removed.platform)
                assertEquals("native_device_removed", removed.statusText)
                assertNull(removed.health)
                assertEquals(listOf("Cut"), removed.menuIds())
                assertEquals(
                    KeyguardDevicesState.Header(
                        health = KeyguardDevicesState.Health.NEUTRAL,
                        relayText = null,
                        upToDate = 0,
                        total = 3,
                        upToDateText = "native_devices_connected_plural:0,3",
                        storageText = null,
                    ),
                    state.header,
                )
                assertEquals(emptyList(), state.notes)
                screen.assertQuiet()
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `a device met shows when it was last seen`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val met = a.now + 1.hours
        a.locked { NativePeers(it, a.accountId).recordMet(b.device, met) }
        val screen = NativeFakeScreen()
        try {
            val peer = screen.devices(a).peers.single()
            // The table keeps milliseconds.
            val at = Instant.fromEpochMilliseconds(met.toEpochMilliseconds())
            assertEquals(KeyguardDevicesState.LastSeen(at = at, transportText = null), peer.lastSeen)
            assertNull(peer.statusText)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, peer.health)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a running session shows the device as connected, in the header and on the account's row`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B", label = "Pixel 9", platform = "android")
        val screen = NativeFakeScreen()
        val counter = AtomicLong()
        val running = link(a, b, counter)
        try {
            val state = withTimeout(30.seconds) {
                screen.devicesFlow(a).first { it.peers.single().health == KeyguardDevicesState.Health.OK }
            }
            val peer = state.peers.single()
            assertEquals("native_device_connected", peer.statusText)
            assertNull(peer.lastSeen)
            assertEquals(KeyguardDevicesState.Health.OK, state.header.health)
            assertEquals("native_devices_connected_plural:1,1", state.header.upToDateText)
            // The row's avatars show a dot that screen readers skip: its text says it.
            val row = screen.items(a).devices.single() as VaultViewItem.Action
            assertEquals(
                "native_device_label:${shortId(a.device)}, Pixel 9\nnative_devices_connected_now_plural:1",
                row.text,
            )

            // Once the session ends, the device shows when it was last seen.
            awaitQuiet(counter, running)
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
            val after = withTimeout(30.seconds) {
                screen.devicesFlow(a).first { it.peers.single().lastSeen != null }
            }
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, after.peers.single().health)
            assertNull(after.peers.single().statusText)
            assertEquals(KeyguardDevicesState.Health.NEUTRAL, after.header.health)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
            screen.scope.cancel()
        }
    }

    @Test
    fun `each other device's menu has a way to remove it for each that the person's role allows`() = runBlocking<Unit> {
        // A private account: its person hosts it, and "lost" also cuts the device off.
        val a = firstDevice("A")
        pairDevice(a, "A2")
        // A shareable account: its host can also cut a device off; a guest's "lost" cuts nothing.
        val small = smallShare()
        pairDevice(small.host, "H2")
        pairDevice(small.ann, "Ann2")
        val screen = NativeFakeScreen()
        try {
            assertEquals(listOf("Replaced", "LostAndCut"), screen.devices(a).peers.single().menuIds())
            assertEquals(listOf("Replaced", "Lost"), screen.devices(small.ann).peers.single().menuIds())
            val host = screen.devices(small.host)
            assertEquals(listOf("Replaced", "LostAndCut", "Cut"), host.peers.single().menuIds())
            val items = host.peers.single().dropdown.map { it as FlatItemAction }
            assertEquals(
                listOf(
                    Res.string.native_device_remove_replaced,
                    Res.string.native_device_report_lost,
                    Res.string.native_device_cut_off,
                ).map { TextHolder.Res(it) },
                items.map { it.title },
            )
            assertTrue(items.all { it.danger })
            // This device removes itself, from its row and the mesh, and adds the account to another.
            assertEquals(listOf("remove_self"), host.thisDevice.menuIds())
            assertNotNull(host.onRemoveThis)
            assertNotNull(host.addDevice)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `adding a device opens the linked devices, or without any asks at once who shows the code`() = runBlocking {
        val a = firstDevice("A")
        val screen = NativeFakeScreen()
        try {
            val linked = MutableStateFlow(true)
            val states = screen.devicesFlow(a, hasLinkedDevices = linked)
            val invite = withTimeout(30.seconds) { states.first() }
            // Alone: the screen shows the card that adds one.
            assertEquals(emptyList(), invite.peers)
            val add = assertNotNull(invite.addDevice)
            assertTrue(add.actions.isEmpty())
            add.onClick!!()
            assertEquals(LinkedVaultRoute(a.accountId), screen.routes.single())

            // The last linked device goes while the screen is open.
            linked.value = false
            val code = withTimeout(30.seconds) { states.first { it.addDevice?.onClick == null } }
            assertNotNull(code.addDevice).actions.forEach { (it as FlatItemAction).onClick!!() }
            assertEquals(
                listOf(PairingMode.SCAN_CODE, PairingMode.SHOW_CODE)
                    .map { NativeAccountPairRoute(a.accountId, mode = it) },
                screen.routes.drop(1),
            )
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the commands, through the menus

    @Test
    fun `a device of one's own removed as replaced is reviewed before verification, and shows as removed`() =
        runBlocking {
            val host = showingDevice("H", type = AccountType.Shareable)
            val h2 = pairDevice(host, "H2", label = "Pixel 9")
            val screen = NativeFakeScreen()
            try {
                screen.answers += { args ->
                    assertEquals("native_device_remove_title", args.title)
                    // The dialog names the device, its short id after its label.
                    val named = "native_device_named:Pixel 9,${shortId(h2.device)}"
                    assertEquals("native_device_remove_text:$named", args.message)
                    assertTrue(args.items.isEmpty())
                    assertEquals("continue_", args.confirmLabel)
                    ConfirmationResult.Confirm(emptyMap())
                }
                screen.answers += { it.answerPassword(PASSWORD_A) }
                screen.click(screen.devices(host).peers.single().menuItem("Replaced"))
                val own = host.people().single { it.isOwn }
                assertEquals(false, own.devices.single { it.id == h2.device }.active)
                val state = screen.devices(host)
                assertEquals(emptyList(), state.peers)
                assertEquals(listOf(h2.device.toString()), state.removed.map { it.id })
                screen.assertQuiet()
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `a device of one's own reported lost, with a preview where the person hosts and none where a guest`() =
        runBlocking {
            // A private account: its person is its host, and "lost" also cuts, after a preview.
            val a = showingDevice("A")
            val a2 = pairDevice(a, "A2")
            val screen = NativeFakeScreen()
            try {
                screen.answers += { args ->
                    assertEquals("native_device_lost_title", args.title)
                    val message = args.message.orEmpty()
                    assertTrue("native_removal_none_held" in message || "native_removal_newest" in message, message)
                    // The account's one collection is hidden: no sentence names it, and the copy
                    // the lost device may keep is said of the vault.
                    assertFalse("native_removal_may_keep:" in message, message)
                    assertTrue("native_removal_may_keep_vault" in message, message)
                    assertFalse("native_removal_readers_after" in message, message)
                    assertTrue(args.items.isEmpty())
                    assertEquals("continue_", args.confirmLabel)
                    ConfirmationResult.Confirm(emptyMap())
                }
                screen.answers += { it.answerPassword(PASSWORD_A) }
                val before = a.statementIds()
                screen.click(screen.devices(a).peers.single().menuItem("LostAndCut"))
                assertEquals(false, a.people().single().devices.single { it.id == a2.device }.active)
                // The `deviceRemove` and the `deviceCut`.
                assertEquals(2, (a.statementIds() - before).size)

                // A guest's own device: a plain `deviceRemove` with `lost`, no preview.
                val small = smallShare()
                val ann2 = pairDevice(small.ann, "A2")
                small.ann.wrapSeed(PASSWORD_A)
                screen.answers += { args ->
                    assertEquals("native_device_lost_title", args.title)
                    val label = "native_device_label:${shortId(ann2.device)}"
                    assertEquals("native_device_report_lost_text:$label", args.message)
                    assertTrue(args.items.isEmpty())
                    assertEquals("continue_", args.confirmLabel)
                    ConfirmationResult.Confirm(emptyMap())
                }
                screen.answers += { it.answerPassword(PASSWORD_A) }
                val guestBefore = small.ann.statementIds()
                screen.click(screen.devices(small.ann).peers.single().menuItem("Lost"))
                val own = small.ann.people().single { it.isOwn }
                assertEquals(false, own.devices.single { it.id == ann2.device }.active)
                assertEquals(1, (small.ann.statementIds() - guestBefore).size)
                screen.assertQuiet()
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `a private vault owner can cut a replaced device once`() = runBlocking {
        val a = showingDevice("A", type = AccountType.Private)
        val old = pairDevice(a, "B")
        assertIs<NativeHostAnswer.Signed>(a.removeDevice(old.device))
        val screen = NativeFakeScreen()
        try {
            val removed = screen.devices(a).removed.single()
            assertEquals(listOf("Cut"), removed.menuIds())
            screen.answers += { args ->
                assertTrue(shortId(old.device) in args.message.orEmpty())
                assertFalse("native_removal_enrols_another" in args.message.orEmpty())
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.click(removed.menuItem("Cut"))
            val cut = screen.devices(a).removed.single()
            assertEquals("native_device_cut_status", cut.statusText)
            assertTrue(cut.dropdown.isEmpty())
            assertNull(cut.health)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `the host cuts a device of their own off after the removal's preview`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val h2 = pairDevice(host, "H2")
        val screen = NativeFakeScreen()
        try {
            screen.answers += { args ->
                assertEquals("native_device_cut_title", args.title)
                val message = args.message.orEmpty()
                assertTrue("native_removal_none_held" in message || "native_removal_newest" in message, message)
                assertFalse("password" in message, message)
                assertTrue(args.items.isEmpty())
                assertEquals("continue_", args.confirmLabel)
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.click(screen.devices(host).peers.single().menuItem("Cut"))
            val own = host.people().single { it.isOwn }
            assertEquals(false, own.devices.single { it.id == h2.device }.active)
            assertEquals(listOf(h2.device.toString()), screen.devices(host).removed.map { it.id })
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a removal that cuts a device off waits for a sync, which its row shows, and no other does`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val h2 = pairDevice(host, "H2")
        val before = host.statementIds()
        val screen = NativeFakeScreen()
        try {
            var gate = CompletableDeferred<Unit>()
            val syncs = AtomicInteger()
            val linked = MutableStateFlow(false)
            val states = screen
                .devicesFlow(host, linked) {
                    syncs.incrementAndGet()
                    gate.await()
                }
                .stateIn(screen.scope)
            val popup = assertNotNull(states.value.addDevice).actions
            linked.value = true
            val shown = withTimeout(30.seconds) { states.first { it.addDevice?.onClick != null } }
            val cuts = listOf("Cut" to "native_device_cut_title", "LostAndCut" to "native_device_lost_title")
            cuts.forEachIndexed { index, (action, title) ->
                gate = CompletableDeferred()
                shown.peers.single().menuItem(action)()
                val waiting = withTimeout(30.seconds) {
                    states.first { it.peers.single().statusText == "syncstatus_status_syncing" }
                }
                assertTrue(waiting.busy)
                assertNotNull(waiting.addDevice)
                assertTrue((waiting.peers + waiting.thisDevice).all { it.dropdown.isEmpty() })
                // One change at a time: what was on the screen before does nothing.
                shown.onRemoveThis!!()
                shown.addDevice!!.onClick!!()
                popup.forEach { (it as FlatItemAction).onClick!!() }
                assertTrue(screen.routes.isEmpty())
                screen.answers += { args ->
                    assertEquals(title, args.title)
                    ConfirmationResult.Deny
                }
                gate.complete(Unit)
                screen.click {}
                screen.assertQuiet()
                assertEquals(index + 1, syncs.get())
                assertNotNull(withTimeout(30.seconds) { states.first { !it.busy } }.addDevice)
            }
            // Neither of these names what a device wrote: nothing to wait for.
            listOf(
                shown.peers.single().menuItem("Replaced") to "native_device_remove_title",
                shown.onRemoveThis!! to "native_device_remove_self_title",
            ).forEach { (remove, title) ->
                screen.answers += { args ->
                    assertEquals(title, args.title)
                    ConfirmationResult.Deny
                }
                screen.click(remove)
                screen.assertQuiet()
            }
            assertEquals(2, syncs.get())
            assertEquals(before, host.statementIds())
            assertTrue(host.people().single().devices.single { it.id == h2.device }.active)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `this device removes itself from its menu, and stops, then says so and offers nothing`() = runBlocking {
        val a = showingDevice("A")
        pairDevice(a, "A2", label = "Pixel 9")
        val screen = NativeFakeScreen()
        try {
            screen.answers += { args ->
                assertEquals("native_device_remove_self_title", args.title)
                assertEquals("native_device_remove_self_text", args.message)
                assertTrue(args.items.isEmpty())
                assertEquals("continue_", args.confirmLabel)
                ConfirmationResult.Confirm(emptyMap())
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.click(screen.devices(a).thisDevice.menuItem("remove_self"))
            assertEquals(true, a.peopleQuery().thisDevice(a.accountId).first()?.stopped)
            val state = screen.devices(a)
            assertEquals(listOf(SimpleNote("native_device_this_removed_text", SimpleNote.Type.ERROR)), state.notes)
            assertNull(state.addDevice)
            assertNull(state.onRemoveThis)
            assertEquals("native_device_removed", state.thisDevice.statusText)
            assertEquals(emptyList(), state.thisDevice.dropdown)
            // What its people know still shows, read-only.
            assertEquals(listOf("Pixel 9"), state.peers.map { it.label })
            assertTrue(state.peers.all { it.dropdown.isEmpty() })
            // The account's row says so too.
            val row = screen.items(a).devices.single() as VaultViewItem.Action
            assertEquals("native_devices_count_plural:1", row.title)
            assertEquals("native_device_this_removed_text", row.text)
            screen.assertQuiet()
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `below the minimum the devices show, and nothing removes or adds one`() {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        settle(listOf(h1, h2))
        val screen = NativeFakeScreen()
        try {
            val before = runBlocking { screen.devices(h2) }
            assertTrue(before.peers.single().dropdown.isNotEmpty())
            assertNotNull(before.addDevice)

            takeByHand(h2, h1, Bundle(statements = listOf(h1.laterBuildSettings(2uL))))
            val state = runBlocking { screen.devices(h2) }
            assertEquals(listOf(SimpleNote("native_account_too_old", SimpleNote.Type.ERROR)), state.notes)
            // Its devices show; none offers a removal, this one's included.
            assertEquals(before.peers.map { it.id }, state.peers.map { it.id })
            assertTrue((state.peers + state.thisDevice).all { it.dropdown.isEmpty() })
            assertNull(state.addDevice)
            assertNull(state.onRemoveThis)
            // The account's screen still links to them.
            val row = runBlocking { screen.items(h2) }.devices.single() as VaultViewItem.Action
            assertEquals("native_devices_count_plural:2", row.title)
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the screen

    /** The devices screen of [device], each time it changes, once loaded. */
    private fun NativeFakeScreen.devicesFlow(
        device: SyncDevice,
        hasLinkedDevices: Flow<Boolean> = flowOf(true),
        sync: suspend () -> Unit = {},
    ): Flow<NativeAccountDevicesState> = create()
        .nativeAccountDevicesStateProducer(
            changes = device.accountChanges(sync = sync),
            tokenFlow = flowOf(device.token),
            hasLinkedDevices = hasLinkedDevices,
        )
        .mapNotNull { (it as? Loadable.Ok)?.value }

    /** The devices screen of [device] as it is now. */
    private suspend fun NativeFakeScreen.devices(device: SyncDevice): NativeAccountDevicesState =
        withTimeout(30.seconds) { devicesFlow(device).first() }

    private fun KeyguardDevicesState.Device.menuIds() = dropdown.map { (it as FlatItemAction).id }

    private fun KeyguardDevicesState.Device.menuItem(id: String): () -> Unit = dropdown
        .map { it as FlatItemAction }
        .single { it.id == id }
        .onClick!!
}
