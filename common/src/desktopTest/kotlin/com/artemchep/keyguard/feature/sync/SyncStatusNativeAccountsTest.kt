package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncHeadline
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncInputs
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncModel
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncModel
import com.artemchep.keyguard.feature.auth.nativeaccount.withScreen
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativePersonDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutboxWait
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createNativeAccountToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/** What the row of a native account says of its sync in the popup, and when that is read. */
class SyncStatusNativeAccountsTest {
    private val here = Id.of(byteArrayOf(1))
    private val pixel = Id.of(byteArrayOf(2))
    private val at = TEST_INSTANT

    private val connected = mapOf(pixel to NativePeerPresence(connected = true, lastMet = at))
    private val met = mapOf(pixel to NativePeerPresence(connected = false, lastMet = at))
    private val waiting = NativeSyncHeadline.Waiting(listOf(NativeOutboxWait(pixel, count = 12, oldest = at)))

    @Test
    fun `each headline goes to one side of the row`() = runBlocking {
        val headlines = listOf(
            NativeSyncHeadline.Removed,
            NativeSyncHeadline.TooOld,
            NativeSyncHeadline.Syncing,
            NativeSyncHeadline.Failed,
            NativeSyncHeadline.RelayFailed(SyncFailureCause.RELAY_NETWORK),
            NativeSyncHeadline.Paused,
            NativeSyncHeadline.Alone,
            NativeSyncHeadline.Connecting,
            NativeSyncHeadline.ItemsWaiting(DItemWaits.Waiting(2, false, true, false)),
            NativeSyncHeadline.CheckingChanges,
            NativeSyncHeadline.ChangesUnavailable,
            waiting,
            NativeSyncHeadline.Incoming,
            NativeSyncHeadline.NoExchange,
            NativeSyncHeadline.FirstSync,
            NativeSyncHeadline.DeviceAttention(1),
            NativeSyncHeadline.InSync,
        )
        withScreen { screen ->
            headlines.forEach { headline ->
                val row = screen.create().syncStatusNative(model(headline, met))
                assertEquals(expected(headline), row, "$headline")
            }
        }
    }

    /** No `else`, so that a new headline has to pick its place. */
    private fun expected(headline: NativeSyncHeadline): SyncStatusState.Native = when (headline) {
        NativeSyncHeadline.FirstSync -> SyncStatusState.Native(null, "linked_vault_first_sync_waiting", null)

        is NativeSyncHeadline.DeviceAttention ->
            SyncStatusState.Native(null, "native_sync_devices_attention_plural:1", null)

        NativeSyncHeadline.InSync -> SyncStatusState.Native("native_sync_in_sync", null, at)

        NativeSyncHeadline.Connecting -> SyncStatusState.Native("native_sync_connecting", null, at)

        is NativeSyncHeadline.ItemsWaiting -> SyncStatusState.Native(null, "native_waiting_count_plural:2", null)

        NativeSyncHeadline.CheckingChanges -> SyncStatusState.Native(null, "native_waiting_checking", null)

        NativeSyncHeadline.ChangesUnavailable -> SyncStatusState.Native(null, "native_waiting_failed", null)

        NativeSyncHeadline.Paused -> SyncStatusState.Native("native_sync_paused", null, at)

        // A sentence: too long for the side of the row.
        is NativeSyncHeadline.Waiting ->
            SyncStatusState.Native(null, "native_sync_waiting_for_plural:12,Pixel 9", null)

        NativeSyncHeadline.Incoming -> SyncStatusState.Native(null, "native_sync_waiting_section_title", null)

        NativeSyncHeadline.Alone -> SyncStatusState.Native(null, "native_devices_alone_title", null)

        // The status of the account says these, or they do not fit.
        NativeSyncHeadline.Removed,
        NativeSyncHeadline.TooOld,
        NativeSyncHeadline.Syncing,
        NativeSyncHeadline.Failed,
        is NativeSyncHeadline.RelayFailed,
        NativeSyncHeadline.NoExchange,
        -> SyncStatusState.Native(null, null, at)
    }

    @Test
    fun `a connected device is named and one never met is not in sync`() = runBlocking {
        withScreen { screen ->
            suspend fun row(
                headline: NativeSyncHeadline,
                presence: Map<Id, NativePeerPresence>,
            ) = screen.create().syncStatusNative(model(headline, presence))

            val name = "native_sync_peer_connected:Pixel 9"
            val never = "app_link_device_never_seen"
            assertEquals(
                SyncStatusState.Native("native_sync_in_sync", name, null),
                row(NativeSyncHeadline.InSync, connected),
            )
            assertEquals(SyncStatusState.Native(null, never, null), row(NativeSyncHeadline.InSync, emptyMap()))
            // Another device than the peers, as one that was removed since, does not count.
            assertEquals(
                SyncStatusState.Native(null, never, null),
                row(NativeSyncHeadline.InSync, mapOf(Id.of(byteArrayOf(9)) to connected.getValue(pixel))),
            )
            assertEquals(
                SyncStatusState.Native("native_sync_connecting", never, null),
                row(NativeSyncHeadline.Connecting, emptyMap()),
            )
            // The changes that wait say more than who is connected.
            assertEquals(
                SyncStatusState.Native(null, "native_sync_waiting_for_plural:12,Pixel 9", null),
                row(waiting, connected),
            )
        }
    }

    @Test
    fun `the row lists the other devices from two on, five at most`() = runBlocking {
        withScreen { screen ->
            suspend fun row(
                count: Int,
                stopped: Boolean = false,
            ) = screen.create().syncStatusNative(
                model(NativeSyncHeadline.InSync, emptyMap(), devices = devices(count), stopped = stopped),
            )

            suspend fun labels(count: Int) = row(count).devices.map { it.device.label }

            // The line under the name says all there is to one device.
            assertEquals(emptyList(), labels(0))
            assertEquals(emptyList(), labels(1))
            assertEquals(listOf("Device 1", "Device 2"), labels(2))
            assertEquals((1..5).map { "Device $it" }, labels(5))
            assertEquals((1..5).map { "Device $it" }, labels(6))
            assertEquals(listOf(false, false, false, true), listOf(1, 2, 5, 6).map { row(it).onShowAll != null })

            // A removed device syncs with none of them.
            val removed = row(count = 6, stopped = true)
            assertEquals(emptyList(), removed.devices)
            assertNull(removed.onShowAll)
        }
    }

    @Test
    fun `a device that changes wait for is on the list, however many there are`() = runBlocking {
        withScreen { screen ->
            val devices = devices(6)
            val wait = NativeOutboxWait(devices.last().id, count = 12, oldest = at)
            val row = screen.create().syncStatusNative(
                model(NativeSyncHeadline.Waiting(listOf(wait)), emptyMap(), devices = devices, outbox = listOf(wait)),
            )
            assertEquals("native_sync_waiting_for_plural:12,Device 6", row.text)
            assertEquals("Device 6", row.devices.first().device.label)
            assertEquals("native_sync_changes_plural:12", row.devices.first().changes)
            assertEquals(5, row.devices.size)
        }
    }

    @Test
    fun `show all opens the sync screen of the account in place of the popup`() = runBlocking {
        withScreen { screen ->
            val row = screen.create()
                .syncStatusNative(model(NativeSyncHeadline.InSync, emptyMap(), devices = devices(6)))
            assertNotNull(row.onShowAll).invoke()
            assertEquals(listOf<Any>(NativeAccountSyncRoute("a")), screen.routes.toList())
            assertEquals(1, screen.closed.get())
        }
    }

    @Test
    fun `the rows do not wait for a native account and read it once`() = runBlocking {
        withScreen { screen ->
            val accountIds = MutableSharedFlow<Set<String>>(replay = 1)
            val inputs = listOf("a", "b").associateWith { MutableStateFlow<NativeSyncInputs?>(null) }
            val reads = Channel<String>(Channel.UNLIMITED)
            val rows = Channel<Map<String, SyncStatusState.Native?>>(Channel.UNLIMITED)
            val flow: Flow<Map<String, SyncStatusState.Native?>> = screen.create().syncStatusNativeFlow(accountIds) {
                reads.send(it)
                inputs.getValue(it).filterNotNull()
            }
            val scope = CoroutineScope(coroutineContext + Dispatchers.Default)
            val job = scope.launch { flow.collect(rows::send) }
            suspend fun <T> Channel<T>.next() = withTimeout(10.seconds) { receive() }

            // No native account, so nothing to read.
            accountIds.emit(emptySet())
            assertEquals(emptyMap(), rows.next())

            accountIds.emit(setOf("a"))
            assertEquals(mapOf("a" to null), rows.next())
            assertEquals("a", reads.next())
            // The same accounts, as after a change of anything else in the status.
            accountIds.emit(setOf("a"))
            inputs.getValue("a").value = model(NativeSyncHeadline.InSync, connected).inputs
            val row = SyncStatusState.Native("native_sync_in_sync", "native_sync_peer_connected:Pixel 9", null)
            assertEquals(mapOf<String, SyncStatusState.Native?>("a" to row), rows.next())
            assertEquals(true, reads.tryReceive().isFailure)

            accountIds.emit(setOf("a", "b"))
            assertEquals(setOf("a", "b"), setOf(reads.next(), reads.next()))
            job.cancel()
        }
    }

    @Test
    fun `a native account that cannot be read keeps the rows of the others`() = runBlocking {
        withScreen { screen ->
            val rows = screen.create().syncStatusNativeFlow(flowOf(setOf("a", "b"))) { accountId ->
                check(accountId != "a")
                flowOf(model(NativeSyncHeadline.InSync, connected).inputs)
            }
            val row = SyncStatusState.Native("native_sync_in_sync", "native_sync_peer_connected:Pixel 9", null)
            assertEquals(mapOf("a" to null, "b" to row), rows.toList().last())
        }
    }

    private fun devices(count: Int) = (1..count).map { index ->
        NativePersonDevice(Id.of(byteArrayOf(10, index.toByte())), active = true, label = "Device $index")
    }

    /** The account on this device and the other [devices], by their [presence], with the [headline]. */
    @Test
    fun aSingleDeviceWithQueuedChangesAndAWarningKeepsTheQueueHeadline() = runBlocking {
        val account = DSyncStatus.Account(
            id = AccountId("a"),
            type = AccountType.NATIVE,
            title = "Home",
            host = "",
            lastSyncTimestamp = null,
            syncing = false,
            pendingCount = 0,
            failedItemCount = 0,
            failedFolderCount = 0,
            failure = null,
            affectedDeviceCount = 1,
        )
        val blocked = model(
            waiting,
            met,
            outbox = waiting.devices,
            deviceIssues = mapOf(pixel to NativeDeviceIssue.VersionMismatch(here)),
        )
        withScreen { screen ->
            val scope = screen.create()
            val warning = model(
                NativeSyncHeadline.DeviceAttention(1),
                met,
                deviceIssues = blocked.deviceIssues,
            )
            val sole = scope.createAccount(account, scope.syncStatusNative(warning)) { error("Wrong destination") }
            assertEquals("generic_detail_pair:native_device_versions_short,Pixel 9", sole.native?.text)
            val summary = scope.syncStatusNative(blocked)
            val row = scope.createAccount(account, summary) { error("Wrong destination") }
            assertEquals("native_sync_waiting_for_plural:12,Pixel 9", row.native?.text)
            assertNull(row.native?.lastExchangeAt)
            row.onClick()
            assertEquals(listOf<Any>(NativeAccountSyncRoute("a")), screen.routes.toList())
        }
    }

    private fun model(
        headline: NativeSyncHeadline,
        presence: Map<Id, NativePeerPresence>,
        devices: List<NativePersonDevice> = listOf(
            NativePersonDevice(pixel, active = true, label = "Pixel 9", platform = "android"),
        ),
        outbox: List<NativeOutboxWait> = emptyList(),
        stopped: Boolean = false,
        deviceIssues: Map<Id, NativeDeviceIssue> = emptyMap(),
    ): NativeSyncModel {
        val person = NativePerson(
            id = Id.of(byteArrayOf(3)),
            name = null,
            isHost = true,
            isOwn = true,
            active = true,
            devices = devices + NativePersonDevice(here, active = true),
            grants = emptyList(),
        )
        val inputs = NativeSyncInputs(
            token = createNativeAccountToken("a"),
            people = listOf(person),
            thisDevice = NativeThisDevice(here, stopped = stopped),
            snapshot = NativeSyncSnapshot(
                running = true,
                relay = RelayHoldState.Open(self = "me"),
                presence = presence,
                outbox = outbox,
                deviceIssues = deviceIssues,
                itemWaits = (headline as? NativeSyncHeadline.ItemsWaiting)?.items ?: DItemWaits.None,
            ),
        )
        val model = assertNotNull(nativeSyncModel(inputs))
        return NativeSyncModel(inputs, model.own, model.peers, headline, model.outgoing, model.deviceIssues)
    }
}

class SyncStatusWaitingTest {
    @Test
    fun `a waiting row opens Sync even before its devices are read`() = runBlocking {
        val account = DSyncStatus.Account(
            id = AccountId("a"),
            type = AccountType.NATIVE,
            title = "Home",
            host = "",
            lastSyncTimestamp = null,
            syncing = false,
            pendingCount = 0,
            failedItemCount = 0,
            failedFolderCount = 0,
            failure = null,
            itemWaits = DItemWaits.Waiting(2, false, true, false),
        )
        withScreen { screen ->
            val row = screen.create().createAccount(account, null) { error("Wrong destination") }
            assertEquals("native_waiting_count_plural:2", row.native?.text)
            row.onClick()
            assertEquals(listOf<Any>(NativeAccountSyncRoute("a")), screen.routes.toList())
            assertEquals(1, screen.closed.get())
        }
        withScreen { screen ->
            val blocked = account.copy(itemWaits = DItemWaits.None, affectedDeviceCount = 1)
            val row = screen.create().createAccount(blocked, null) { error("Wrong destination") }
            assertEquals("native_sync_devices_attention_plural:1", row.native?.text)
            row.onClick()
            assertEquals(listOf<Any>(NativeAccountSyncRoute("a")), screen.routes.toList())
        }
    }
}
