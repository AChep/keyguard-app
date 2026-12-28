package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.give.TURN_MILLIS
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.RelayLimits
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.link.FAST_LINK_TIMINGS
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.NativeAccountLink
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.addDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * A link past its limit of rooms keeps them by turns. The relay lets each connection join one
 * room: the host's device has two candidates, the two devices of one guest, and keeps a room with
 * one of them at a time; each of the guest's devices keeps its one room for the host's device.
 */
class NativeTurnsLinkTest {
    /** Short pauses: a pause for a time the rule named returns soon, and the clock says whether it came. */
    private val timings = FAST_LINK_TIMINGS.copy(pause = { delay(minOf(it, PAUSE_MILLIS)) })

    private class Turns(
        val h1: SyncDevice,
        val link: NativeAccountLink,
        /** The guest's device the host's keeps a room with first. */
        val first: Id,
        /** The guest's device that waits. */
        val other: Id,
    )

    /** Runs [block] with the links of the host's device and of the guest's two devices up, one room on the host's. */
    private suspend fun turns(block: suspend (Turns) -> Unit) {
        val h1 = shareableHost("H1")
        val g1 = inviteGuest(h1, "G")
        val g2 = pairDevice(g1, "G2")
        handOver(g1, h1)
        assertEquals(setOf(g1.device, g2.device), h1.kept())
        val relay = TestRelay(limits = RelayLimits(roomsPerConnection = 1))
        LinkedVault(h1, relay, timings = timings).use { vh ->
            LinkedVault(g1, relay, timings = timings).use { v1 ->
                LinkedVault(g2, relay, timings = timings).use { v2 ->
                    listOf(vh, v1, v2).forEach { it.hold() }
                    var running: NativeAccountLink? = null
                    eventually { vh.link().also { running = it } != null }
                    val link = assertNotNull(running)
                    eventually { link.peers.size == 1 && h1.sessions.isOpen(h1.accountId, link.peers.single()) }
                    val first = link.peers.single()
                    val other = (setOf(g1.device, g2.device) - first).single()
                    block(Turns(h1, link, first, other))
                }
            }
        }
    }

    @Test
    fun `past its limit the link keeps that many rooms, and after an hour the device that waited has the room`() =
        realTime {
            turns { turns ->
                val (h1, link) = turns.h1 to turns.link
                // Within the hour nothing changes.
                h1.now += 30.minutes
                delay(WAIT_MILLIS)
                assertEquals(setOf(turns.first), link.peers)
                assertFalse(h1.sessions.isOpen(h1.accountId, turns.other))
                // An hour on, at the end of a pause, the room kept longest gives way to the device that waited.
                h1.now += 31.minutes
                eventually {
                    link.peers == setOf(turns.other) && h1.sessions.isOpen(h1.accountId, turns.other) &&
                        !h1.sessions.isOpen(h1.accountId, turns.first)
                }
                // And it stays at the next looks.
                delay(WAIT_MILLIS)
                assertEquals(setOf(turns.other), link.peers)
                assertEquals(1, link.peers.size)
            }
        }

    @Test
    fun `a removal of a device that waits its turn, and of one that holds a room, each acts at once`() = realTime {
        turns { turns ->
            val (h1, link) = turns.h1 to turns.link
            // The host cuts the device that waits: it is kept no more, and never gets the room.
            h1.hostRemove(RemovalTarget.DeviceCut(turns.other))
            assertFalse(turns.other in h1.kept())
            assertEquals(setOf(turns.first), link.peers)
            h1.now += 120.minutes
            delay(WAIT_MILLIS)
            assertEquals(setOf(turns.first), link.peers)
            assertFalse(h1.sessions.isOpen(h1.accountId, turns.other))
            // The host cuts the device that holds the room: its room and session go before the cut
            // returns. Its room is gone already inside the transaction that took the cut, which
            // holds the vault's lock: no refresh of the plan can have run (it reads under that lock).
            assertTrue(h1.sessions.isOpen(h1.accountId, turns.first))
            val inside = mutableListOf<Set<Id>>()
            val stop = h1.sessions.addKeptListener { accountId, kept, _ ->
                if (accountId == h1.accountId && turns.first !in kept) inside += link.peers
                null
            }
            try {
                h1.hostRemove(RemovalTarget.DeviceCut(turns.first))
            } finally {
                stop()
            }
            assertEquals(listOf(emptySet()), inside)
            assertEquals(emptySet(), link.peers)
            assertFalse(h1.sessions.isOpen(h1.accountId, turns.first))
            assertEquals(emptySet(), h1.kept())
        }
    }

    @Test
    fun `on a guest's device the anchor's room with no session for an hour goes to the host's device that is there`() =
        realTime {
            val h1 = shareableHost("H1")
            val h2 = pairDevice(h1, "H2")
            val g = inviteGuest(h1, "G")
            handOver(h1, g)
            handOver(g, h2)
            // H1 is the host's device the guest met last: its room is the anchor's. H1 is never there.
            g.locked { NativePeers(it, g.accountId).recordMet(h1.device, g.now) }
            assertEquals(setOf(h1.device, h2.device), g.kept())
            assertTrue(g.device in h2.kept())
            val relay = TestRelay()
            LinkedVault(g, relay, timings = timings).use { vg ->
                // The relay lets the guest's connections join one room each; H2's, sixteen.
                vg.wireOf().roomsPerConnection = 1
                vg.hold()
                var running: NativeAccountLink? = null
                eventually { vg.link().also { running = it } != null }
                val link = assertNotNull(running)
                eventually { link.peers == setOf(h1.device) && link.rooms.value[h1.device]?.joined == true }
                LinkedVault(h2, relay, timings = timings).use { vh2 ->
                    vh2.hold()
                    // Within the hour the anchor keeps its room.
                    g.now += 30.minutes
                    delay(WAIT_MILLIS)
                    assertEquals(setOf(h1.device), link.peers)
                    assertFalse(g.sessions.isOpen(g.accountId, h2.device))
                    // An hour with no session in it: it goes to H2, which is there.
                    g.now += 31.minutes
                    eventually { link.peers == setOf(h2.device) && g.sessions.isOpen(g.accountId, h2.device) }
                    // With a session open H2 keeps it, hours on.
                    g.now += 180.minutes
                    delay(WAIT_MILLIS)
                    assertEquals(setOf(h2.device), link.peers)
                    assertTrue(g.sessions.isOpen(g.accountId, h2.device))
                }
            }
        }

    @Test
    fun `rooms rotate through a shared cycle without another state change`() = realTime {
        val a = firstDevice("A")
        assertTrue(NativeRelayStorage(a.manager).set(a.accountId, false))
        val others = List(4) { addDevice(a) }.toSet()
        LinkedVault(a, TestRelay(), timings = timings).use { vault ->
            vault.wireOf().roomsPerConnection = 2
            vault.hold()
            eventually { vault.link() != null }
            val link = assertNotNull(vault.link())
            eventually { link.peers.size == 2 && link.rooms.value.values.count { it.joined } == 2 }
            // Five ranks need no padding. Each rank gets one shared turn with A, including
            // the self match, when both places are left to the local rotation.
            val roster = (others + a.device).sorted()
            val rank = roster.indexOf(a.device)
            val swaps = mutableSetOf<Int>()
            repeat(roster.size) {
                val reads = a.statementReads()
                val before = link.peers.associateWith { assertNotNull(link.roomSince(it)) }
                val next = a.now + 61.minutes
                val hour = next.toEpochMilliseconds().floorDiv(TURN_MILLIS)
                val partner = roster[(hour - rank).mod(roster.size)]
                a.now = next
                eventually { link.peers != before.keys }
                val after = link.peers
                // The plan is read again: the statements are taken from the vault's snapshot or loaded, once.
                assertEquals(reads + 1, a.statementReads())
                assertEquals(2, after.size)
                assertTrue(others.containsAll(after))
                if (partner != a.device) assertTrue(partner in after)
                // Only the shared partner may keep a room that is due to rotate.
                assertEquals(before.keys.intersect(setOf(partner)), before.keys.intersect(after))
                before.forEach { (peer, since) ->
                    if (peer == partner) assertEquals(since, link.roomSince(peer)) else assertNull(link.roomSince(peer))
                }
                val added = after - before.keys
                added.forEach { assertTrue(assertNotNull(link.roomSince(it)) >= next.toEpochMilliseconds()) }
                swaps += added.size
            }
            assertEquals(setOf(1, 2), swaps)
        }
    }

    @Test
    fun `a relay that names a higher limit after a reconnection gives every candidate a room`() = realTime {
        val a = firstDevice("A")
        val others = List(3) { pairDevice(a, "B$it") }.map { it.device }.toSet()
        assertEquals(others, a.kept())
        val relay = TestRelay()
        LinkedVault(a, relay, timings = timings).use { va ->
            val wire = va.wireOf()
            wire.roomsPerConnection = 2
            va.hold()
            var running: NativeAccountLink? = null
            eventually { va.link().also { running = it } != null }
            val link = assertNotNull(running)
            eventually { link.peers.size == 2 && link.rooms.value.values.count { it.joined } == 2 }
            delay(WAIT_MILLIS)
            assertEquals(2, link.peers.size)
            // The relay names sixteen after a reconnection: all three fit.
            wire.roomsPerConnection = RelayLimits().roomsPerConnection
            wire.dropAll()
            eventually { link.peers == others }
        }
    }

    @Test
    fun `a room's hour starts when the plan is applied, not before the wait for the vault's lock`() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        // C is added on B: A hears of it later, by hand, with nothing to tell its link.
        val c = pairDevice(b, "C")
        val relay = TestRelay()
        LinkedVault(a, relay, timings = timings).use { va ->
            va.hold()
            var running: NativeAccountLink? = null
            eventually { va.link().also { running = it } != null }
            val link = assertNotNull(running)
            eventually { link.peers == setOf(b.device) }
            handOverByHand(b, a).bundles.forEach { takeByHand(a, b, it) }
            assertTrue(c.device in a.kept())
            // The link reads its plan again while the vault's lock is held, and waits for it 50 minutes.
            val holding = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder = launch {
                a.manager.mutate("test") {
                    holding.complete(Unit)
                    release.await()
                }.bind()
            }
            holding.await()
            a.sessions.changed(a.accountId)
            delay(WAIT_MILLIS)
            assertEquals(setOf(b.device), link.peers)
            a.now += 50.minutes
            val released = a.now.toEpochMilliseconds()
            release.complete(Unit)
            holder.join()
            eventually { c.device in link.peers }
            val since = assertNotNull(link.roomSince(c.device))
            assertTrue(since >= released, "C's room runs since ${released - since} ms before the plan was applied.")
        }
    }

    @Test
    fun `a room whose job ends by itself is over at once, and the plan is read again`() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val relay = TestRelay()
        LinkedVault(a, relay, timings = timings).use { va ->
            LinkedVault(b, relay, timings = timings).use { vb ->
                va.hold()
                vb.hold()
                var running: NativeAccountLink? = null
                eventually { va.link().also { running = it } != null }
                val link = assertNotNull(running)
                // Finish the initial exchange so it cannot discover the deletion before reconnect.
                eventually {
                    a.sessions.isSettled(a.accountId, b.device) && b.sessions.isSettled(b.accountId, a.device)
                }
                // The account goes from A's vault behind its sessions' back: nothing tells the link.
                a.manager.mutate("test") { it.accountQueries.deleteByAccountId(a.accountId) }.bind()
                assertEquals(setOf(b.device), link.peers)
                // Preparing the next stream finds the account missing and ends the room.
                va.wireOf().dropAll()
                eventually { link.peers.isEmpty() && link.rooms.value.isEmpty() }
                assertNull(link.roomSince(b.device))
            }
        }
    }

    @Test
    fun `a room whose sessions say none follows is joined once while the plan names its peer, again after a change`() =
        realTime {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            // A's link reads its plan from A's vault, which names B, and runs its sessions over a
            // vault that holds no such account: each session in B's room ends as the account is
            // gone, which says that no session follows.
            val elsewhere = firstDevice("X")
            val relay = TestRelay()
            LinkedVault(b, relay, timings = timings).use { vb ->
                LinkedVault(a, relay, timings = timings, sessions = { elsewhere.sessions }).use { va ->
                    vb.hold()
                    va.hold()
                    var running: NativeAccountLink? = null
                    eventually { va.link().also { running = it } != null }
                    val link = assertNotNull(running)
                    val wire = va.wireOf()
                    eventually { elsewhere.sessions.started(a.accountId) >= 1 && link.peers.isEmpty() }
                    assertEquals(1, wire.joins.get())
                    // Nothing changes: over many of the link's pauses B's room is not joined again.
                    delay(WAIT_MILLIS)
                    assertEquals(1, wire.joins.get(), "B's room was joined again with nothing changed.")
                    assertEquals(1L, elsewhere.sessions.started(a.accountId))
                    assertTrue(link.peers.isEmpty())
                    // The state changes: the room is joined again, once.
                    elsewhere.sessions.changed(a.accountId)
                    eventually { wire.joins.get() == 2 && link.peers.isEmpty() }
                    delay(WAIT_MILLIS)
                    assertEquals(2, wire.joins.get())
                }
            }
        }

    private companion object {
        const val PAUSE_MILLIS = 50L

        /** Long enough for several looks of the link and pauses. */
        const val WAIT_MILLIS = 1_000L
    }
}

/** TEST ONLY: the reads of [this] device's statements by a store in a transaction: from its snapshots, or loaded. */
private fun SyncDevice.statementReads(): Long = snapshots.counts().let { it.hits + it.misses }
