package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.RelayState
import com.artemchep.keyguard.provider.nativeaccount.link.NativeAccountLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutboxWait
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.provider.nativeaccount.sync.nativeRelayError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The headline of the sync of a native account: each row of the table on its own, and the first
 * that holds wins. "In sync" is claimed only where a link runs and reaches the relay, and nothing
 * waits for an active device.
 */
@Suppress("TooManyFunctions") // A case for each row of the table, and the order.
class NativeSyncHeadlineTest {
    private val pixel = Id.of(byteArrayOf(1))
    private val laptop = Id.of(byteArrayOf(2))
    private val removed = Id.of(byteArrayOf(3))
    private val peers = setOf(pixel, laptop)
    private val at = Instant.fromEpochMilliseconds(1_000L)

    /** A link runs, the relay is open, and nothing waits. */
    private val calm = NativeSyncSnapshot(
        running = true,
        relay = RelayHoldState.Open(self = "me"),
    )

    private val syncFailure = BitwardenMeta.LastSyncResult.Failure(at, causeCode = SyncFailureCause.SYNC.code)

    /** Everything that can go wrong at once. */
    private val stormy = calm.copy(
        syncing = true,
        syncFailure = syncFailure,
        relay = RelayHoldState.Disconnected(RelayError.Network),
        relayFailure = SyncFailureCause.RELAY_NETWORK,
        outbox = listOf(NativeOutboxWait(pixel, count = 3, oldest = at)),
    )

    private fun headline(
        snapshot: NativeSyncSnapshot,
        stopped: Boolean = false,
        tooOld: Boolean = false,
        peers: Set<Id> = this.peers,
        firstSync: Boolean = false,
    ) = nativeSyncHeadline(
        snapshot = snapshot,
        stopped = stopped,
        tooOld = tooOld,
        hasPeers = peers.isNotEmpty(),
        outgoing = snapshot.outgoingTo(peers),
        firstSync = firstSync,
    )

    @Test
    fun `an invitation waits for actual first contact even on an open relay`() {
        assertEquals(NativeSyncHeadline.FirstSync, headline(calm, firstSync = true))
        assertEquals(NativeSyncHeadline.InSync, headline(calm, firstSync = false))
        assertEquals(NativeSyncHeadline.Removed, headline(calm, stopped = true, firstSync = true))
        assertEquals(NativeSyncHeadline.Failed, headline(calm.copy(syncFailure = syncFailure), firstSync = true))
    }

    // ---------------------------------------------------------------- each row

    @Test
    fun `a removed device says so`() {
        assertEquals(NativeSyncHeadline.Removed, headline(calm, stopped = true))
        assertEquals(KeyguardDevicesState.Health.ERROR, NativeSyncHeadline.Removed.health)
    }

    @Test
    fun `a build below the minimum says so`() {
        assertEquals(NativeSyncHeadline.TooOld, headline(calm, tooOld = true))
        assertEquals(KeyguardDevicesState.Health.ERROR, NativeSyncHeadline.TooOld.health)
    }

    @Test
    fun `a sync that runs says so`() {
        assertEquals(NativeSyncHeadline.Syncing, headline(calm.copy(syncing = true)))
        assertEquals(KeyguardDevicesState.Health.WARNING, NativeSyncHeadline.Syncing.health)
    }

    @Test
    fun `a last sync that failed says so, also where no link runs`() {
        assertEquals(NativeSyncHeadline.Failed, headline(calm.copy(syncFailure = syncFailure)))
        assertEquals(NativeSyncHeadline.Failed, headline(NativeSyncSnapshot(syncFailure = syncFailure)))
        assertEquals(KeyguardDevicesState.Health.ERROR, NativeSyncHeadline.Failed.health)
    }

    @Test
    fun `a relay out of reach for a while says why, and until then the link connects`() {
        val lost = calm.copy(relay = RelayHoldState.Disconnected(RelayError.Unauthorized))
        assertEquals(NativeSyncHeadline.Connecting, headline(lost))
        val failed = lost.copy(relayFailure = SyncFailureCause.RELAY_REFUSED)
        val headline = headline(failed)
        assertEquals(NativeSyncHeadline.RelayFailed(SyncFailureCause.RELAY_REFUSED), headline)
        assertEquals(KeyguardDevicesState.Health.ERROR, headline.health)
        // It stays failed while the next connection connects.
        assertEquals(headline, headline(failed.copy(relay = RelayHoldState.Connecting)))
    }

    @Test
    fun `a link that keeps failing on its own is a failed sync, not a relay out of reach`() {
        val broken = calm.copy(relay = null, relayFailure = SyncFailureCause.SYNC)
        assertEquals(NativeSyncHeadline.Failed, headline(broken))
    }

    @Test
    fun `no link is a pause`() {
        assertEquals(NativeSyncHeadline.Paused, headline(NativeSyncSnapshot()))
        assertEquals(KeyguardDevicesState.Health.NEUTRAL, NativeSyncHeadline.Paused.health)
    }

    @Test
    fun `no other active device is alone`() {
        assertEquals(NativeSyncHeadline.Alone, headline(calm, peers = emptySet()))
        assertEquals(KeyguardDevicesState.Health.NEUTRAL, NativeSyncHeadline.Alone.health)
    }

    @Test
    fun `a link that has not reached the relay yet is connecting`() {
        assertEquals(NativeSyncHeadline.Connecting, headline(calm.copy(relay = RelayHoldState.Connecting)))
        assertEquals(KeyguardDevicesState.Health.NEUTRAL, NativeSyncHeadline.Connecting.health)
        // No connection held, or one that ended without an error, and no room up.
        assertEquals(NativeSyncHeadline.Connecting, headline(calm.copy(relay = null)))
        assertEquals(NativeSyncHeadline.Connecting, headline(calm.copy(relay = RelayHoldState.Disconnected(null))))
        val waitingRoom = mapOf(pixel to NativeAccountLink.PeerRoom(joined = false, present = false))
        assertEquals(NativeSyncHeadline.Connecting, headline(calm.copy(relay = null, rooms = waitingRoom)))
    }

    @Test
    fun `what waits for active devices is named, most first, and what waits for a removed one is not`() {
        val snapshot = calm.copy(
            outbox = listOf(
                NativeOutboxWait(removed, count = 40, oldest = at),
                NativeOutboxWait(pixel, count = 2, oldest = at),
                NativeOutboxWait(laptop, count = 12, oldest = at),
            ),
        )
        val headline = headline(snapshot)
        assertEquals(
            NativeSyncHeadline.Waiting(
                listOf(
                    NativeOutboxWait(laptop, count = 12, oldest = at),
                    NativeOutboxWait(pixel, count = 2, oldest = at),
                ),
            ),
            headline,
        )
        assertEquals(KeyguardDevicesState.Health.WARNING, headline.health)
        // What waits for a removed device alone is nothing to wait for.
        val onlyRemoved = calm.copy(outbox = listOf(NativeOutboxWait(removed, count = 40, oldest = at)))
        assertEquals(NativeSyncHeadline.InSync, headline(onlyRemoved))
    }

    @Test
    fun `an incoming item wins over sending and a successful exchange but keeps higher priority remedies`() {
        val items = DItemWaits.Waiting(1, false, false, false)
        val snapshot = calm.copy(
            itemWaits = items,
            outbox = stormy.outbox,
        )
        assertEquals(NativeSyncHeadline.ItemsWaiting(items), headline(snapshot))
        assertEquals(NativeSyncHeadline.Removed, headline(snapshot, stopped = true))
        assertEquals(NativeSyncHeadline.TooOld, headline(snapshot, tooOld = true))
        assertEquals(NativeSyncHeadline.Syncing, headline(snapshot.copy(syncing = true)))
        assertEquals(NativeSyncHeadline.Failed, headline(snapshot.copy(syncFailure = syncFailure)))
        assertEquals(NativeSyncHeadline.FirstSync, headline(snapshot, firstSync = true))
        assertEquals(NativeSyncHeadline.Paused, headline(snapshot.copy(running = false)))
        assertEquals(NativeSyncHeadline.Alone, headline(snapshot, peers = emptySet()))
        assertEquals(NativeSyncHeadline.Connecting, headline(snapshot.copy(relay = null)))
        assertEquals(NativeSyncHeadline.CheckingChanges, headline(calm.copy(itemWaits = DItemWaits.Checking)))
        assertEquals(NativeSyncHeadline.ChangesUnavailable, headline(calm.copy(itemWaits = DItemWaits.Unavailable)))
    }

    @Test
    fun `a running link with an open relay and nothing waiting is in sync`() {
        assertEquals(NativeSyncHeadline.InSync, headline(calm))
        assertEquals(KeyguardDevicesState.Health.OK, NativeSyncHeadline.InSync.health)
        // A link that holds no relay connection, with nobody to fetch from, reaches it through a room.
        val joined = mapOf(pixel to NativeAccountLink.PeerRoom(joined = true, present = false))
        assertEquals(NativeSyncHeadline.InSync, headline(calm.copy(relay = null, rooms = joined)))
    }

    // ---------------------------------------------------------------- the order

    @Test
    fun `the first row that holds wins`() {
        val relayFailed = stormy.copy(syncing = false, syncFailure = null)
        val rows = listOf(
            Triple(stormy, true, true) to NativeSyncHeadline.Removed,
            Triple(stormy, false, true) to NativeSyncHeadline.TooOld,
            Triple(stormy, false, false) to NativeSyncHeadline.Syncing,
            Triple(stormy.copy(syncing = false), false, false) to NativeSyncHeadline.Failed,
            Triple(relayFailed, false, false) to NativeSyncHeadline.RelayFailed(SyncFailureCause.RELAY_NETWORK),
        )
        rows.forEach { (input, expected) ->
            val (snapshot, stopped, tooOld) = input
            assertEquals(expected, headline(snapshot, stopped = stopped, tooOld = tooOld))
        }
        // Without a link, a failure it once saw is not one now: the pause comes first.
        val notRunning = relayFailed.copy(running = false)
        assertEquals(NativeSyncHeadline.Paused, headline(notRunning))
        // Without other devices, nothing waits for anyone, and there is nobody to reach.
        val connecting = relayFailed.copy(relay = RelayHoldState.Connecting, relayFailure = null)
        assertEquals(NativeSyncHeadline.Alone, headline(connecting, peers = emptySet()))
        // A pause before being alone.
        assertEquals(NativeSyncHeadline.Paused, headline(NativeSyncSnapshot(), peers = emptySet()))
        // Connecting before what waits: it cannot be sent before the link reaches the relay.
        assertEquals(NativeSyncHeadline.Connecting, headline(connecting))
        // What waits before "in sync".
        assertEquals(
            NativeSyncHeadline.Waiting(listOf(NativeOutboxWait(pixel, count = 3, oldest = at))),
            headline(connecting.copy(relay = RelayHoldState.Open(self = "me"))),
        )
    }

    // ---------------------------------------------------------------- the relay's error

    @Test
    fun `a relay error is kept while the next connection connects, and goes once one opens`() {
        assertEquals(null, nativeRelayError(null, RelayHoldState.Disconnected(null)))
        assertEquals(RelayError.Timeout, nativeRelayError(null, RelayHoldState.Disconnected(RelayError.Timeout)))
        assertEquals(RelayError.Timeout, nativeRelayError(RelayError.Timeout, RelayHoldState.Connecting))
        assertEquals(null, nativeRelayError(RelayError.Timeout, RelayHoldState.Open(self = "me")))
        // A connection that ends without an error, as when the link lets it go.
        assertEquals(null, nativeRelayError(RelayError.Timeout, RelayHoldState.Disconnected(null)))
        assertEquals(null, nativeRelayError(RelayError.Timeout, null))
    }

    @Test
    fun `the error of a room's connection is kept the same way, and goes once it is in the room`() {
        assertEquals(RelayError.RoomFull, nativeRelayError(null, RelayState.Disconnected(RelayError.RoomFull)))
        assertEquals(RelayError.RoomFull, nativeRelayError(RelayError.RoomFull, RelayState.Connecting))
        assertEquals(null, nativeRelayError(RelayError.RoomFull, RelayState.Joined(self = "me")))
        assertEquals(null, nativeRelayError(RelayError.RoomFull, RelayState.Disconnected(null)))
    }
}
