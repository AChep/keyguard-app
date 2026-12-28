package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.give.ROOMS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.give.TURN_MILLIS
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.FAST_LINK_TIMINGS
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.NativeAccountLink
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * A device beyond the room limit remains a candidate and waits its turn.
 * A guest displaced from a collection's ring loses that room and its session.
 */
class NativeRoomLimitTest {
    @Test
    fun `a deviceAdd past the limit drops no room, the guest's device keeps its place and the new one waits`() =
        realTime {
            // H1 and fifteen more devices of the host: H1's rooms are its own and the guest's.
            val h1 = shareableHost("H1")
            val own = List(ROOMS_LIMIT - 1) { pairDevice(h1, "H${it + 2}") }
            // Added early: it holds no statement of the guest, and keeps no room with it.
            val h3 = own[1]
            val guest = inviteGuest(h1, "G")
            assertEquals((own.map { it.device } + guest.device).toSet(), h1.kept())
            // A seventeenth device of the host, added on the last: the guest hears of it, H1 and H3 do not.
            val adder = own.last()
            handOver(h1, adder)
            val h17 = pairDevice(adder, "H17")
            handOver(adder, guest)
            assertTrue(h17.device in guest.activeDevices())
            // The full roster of 18 rotates in 19 hours. Pick the H1-H3 turn before
            // opening rooms. Otherwise random device ids can give H17 the shared seat.
            val roster = guest.activeDevices().sorted()
            val pair = roster.indexOf(h1.device) + roster.indexOf(h3.device)
            val hour = h1.now.toEpochMilliseconds().floorDiv(TURN_MILLIS) + 1
            val next = hour + (pair - hour).mod(roster.size + 1)
            val start = Instant.fromEpochMilliseconds(next * TURN_MILLIS)
            listOf(h1, h3, guest).forEach { it.now = start }
            // The guest keeps a room with H1, the host's device it met last.
            guest.locked { NativePeers(it, guest.accountId).recordMet(h1.device, guest.now) }
            assertTrue(h1.device in guest.kept())
            assertFalse(guest.device in h3.kept())
            val relay = TestRelay()
            LinkedVault(h1, relay, timings = FAST_LINK_TIMINGS).use { v1 ->
                LinkedVault(h3, relay, timings = FAST_LINK_TIMINGS).use { v3 ->
                    v1.hold()
                    v3.hold()
                    eventually {
                        h1.sessions.isOpen(h1.accountId, h3.device) && h3.sessions.isOpen(h3.accountId, h1.device)
                    }
                    assertFalse(h17.device in h3.activeDevices())
                    LinkedVault(guest, relay, timings = FAST_LINK_TIMINGS).use { vg ->
                        vg.hold()
                        // The guest's session hands H1 the new device: past the limit, both are
                        // candidates, and H1 keeps the guest's room and session.
                        eventually { h17.device in h1.activeDevices() }
                        assertTrue(guest.device in h1.kept())
                        assertTrue(h17.device in h1.kept())
                        // H1's session with H3 shows it the new state.
                        eventually { h17.device in h3.activeDevices() }
                        val link1 = assertNotNull(v1.link())
                        eventually { h1.sessions.isOpen(h1.accountId, guest.device) }
                        // The new device waits its turn: the guest's room is its person's only one.
                        assertEquals(ROOMS_LIMIT, link1.peers.size)
                        assertTrue(guest.device in link1.peers && h17.device !in link1.peers)
                        // The seventeenth device is removed on H1 while it waits: it is kept no more,
                        // at once, and the guest's room and session stay.
                        assertIs<NativeHostAnswer.Signed>(h1.removeDevice(h17.device))
                        assertFalse(h17.device in h1.kept())
                        assertTrue(guest.device in h1.kept())
                        assertTrue(guest.device in link1.peers && h17.device !in link1.peers)
                        assertTrue(h1.sessions.isOpen(h1.accountId, guest.device))
                    }
                }
            }
        }

    @Test
    fun `in a private account a seventeenth device drops no peer, and the write to the one met least lately goes on`() =
        realTime {
            val a = firstDevice("A")
            val others = List(ROOMS_LIMIT) { pairDevice(a, "M$it") }
            // N, added on another device, comes in past the limit.
            val d = others.first()
            val adder = others.last()
            val n = pairDevice(adder, "N")
            val counter = AtomicLong()
            val link = MemoryLink(counter = counter)
            val held = HeldWriteStream(link.a)
            val running = RunningLink(a, d, link)
            running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, d.device, held) }
            running.jobs += launch { running.ends[d.name] = d.sessions.run(d.accountId, a.device, link.b) }
            try {
                awaitQuiet(counter, running)
                // A met D more than 30 days ago, every other device lately: D comes last of A's own.
                a.now += NOT_MET
                a.locked { database ->
                    (others - d + n).forEach { NativePeers(database, a.accountId).recordMet(it.device, a.now) }
                }
                assertTrue(d.device in a.kept())
                held.hold()
                a.saved(NativeChange.NewItem(noteRow("Held in the write")))
                withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
                // A takes N's deviceAdd: N is met lately, and D, past the sixteen, is still a candidate.
                val bundles = handOverByHand(adder, a).bundles
                async(Dispatchers.Default) { bundles.forEach { takeByHand(a, adder, it) } }.await()
                assertTrue(d.device in a.kept())
                assertTrue(n.device in a.kept())
                assertTrue(d.device in a.activeDevices())
                val before = link.a.written.get()
                held.release()
                awaitQuiet(counter, running)
                assertTrue(link.a.written.get() > before, "A's write to D did not go on.")
                assertFalse(running.ends.containsKey(a.name), "A's session with D ended: ${running.ends[a.name]}")
                assertTrue(a.sessions.isOpen(a.accountId, d.device))
            } finally {
                held.release()
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }

    @Suppress("LongMethod", "CyclomaticComplexMethod") // Hold a write across the change in ring membership.
    @Test
    fun `a deviceAdd between two neighbours in a collection's ring drops the one it displaced`() = realTime {
        // The host, a collection, and seven guests of one device each who may edit it: a ring of readers.
        val h1 = shareableHost("H1")
        val collection = h1.createCollection("Ring")
        val guests = List(RING) { inviteGuest(h1, "G$it") }
        guests.forEach { assertIs<NativeHostAnswer.Signed>(h1.grant(collection, it.person, GrantLevel.Edit)) }
        guests.forEach { handOver(h1, it) }
        // Inserting a device displaces two disjoint pairs among four consecutive readers.
        // Put the adder opposite the host so at least one pair consists of two other guests,
        // regardless of where the new device id sorts.
        val ring = (guests + h1).sortedBy { it.device }
        val adder = ring[(ring.indexOf(h1) + ring.size / 2) % ring.size]
        val n = pairDevice(adder, "N")
        val readers = ring.map { it.device }
        val others = guests - adder
        val (me, displaced) = others.firstNotNullOf { guest ->
            val lost = neighbours(readers, guest.device) - neighbours(readers + n.device, guest.device)
            others.firstOrNull { it.device in lost }?.let { guest to it }
        }
        assertTrue(displaced.device in me.kept())
        assertFalse(n.device in me.activeDevices())
        val relay = TestRelay()
        LinkedVault(me, relay, timings = FAST_LINK_TIMINGS).use { vm ->
            // The guest's session with the host, through their links: the host hears of the new device from it.
            val vh = LinkedVault(h1, relay, timings = FAST_LINK_TIMINGS).also { it.hold() }
            vm.hold()
            var running: NativeAccountLink? = null
            eventually { vm.link().also { running = it } != null }
            val rooms = assertNotNull(running)
            eventually { displaced.device in rooms.peers }
            eventually { me.sessions.isOpen(me.accountId, h1.device) }
            val counter = AtomicLong()
            // Its session with the neighbour, whose writes on the guest's side can be held.
            val memory = MemoryLink(counter = counter)
            val held = HeldWriteStream(memory.a)
            val driver = CompletableDeferred<Unit>()
            val go = CompletableDeferred<Unit>()
            val session = RunningLink(me, displaced, memory)
            session.jobs += launch { session.ends[me.name] = me.sessions.run(me.accountId, displaced.device, held) }
            session.jobs += launch {
                session.ends[displaced.name] = displaced.sessions.run(displaced.accountId, me.device, memory.b)
            }
            try {
                awaitQuiet(counter, session)
                held.hold()
                me.saved(NativeChange.NewItem(noteRow("Held in the write"), collection.toString()))
                withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
                // Stop the guest's driver before it makes the next slice for the neighbour.
                // Only the statement's operation can stop the write.
                me.beforeSend = { peer ->
                    if (peer == displaced.device) {
                        driver.complete(Unit)
                        go.await()
                    }
                }
                me.saved(NativeChange.NewItem(noteRow("Made, not given"), collection.toString()))
                withTimeout(WAIT_MILLIS) { driver.await() }
                val before = memory.a.written.get()
                // Inside the transaction that takes the deviceAdd: whether the neighbour is kept, and the link's rooms.
                val inside = mutableListOf<Pair<Boolean, Set<Id>>>()
                val stop = me.sessions.addKeptListener { accountId, kept, _ ->
                    if (accountId == me.accountId && n.device in kept) {
                        inside += (displaced.device in kept) to rooms.peers
                    }
                    null
                }
                try {
                    val bundles = handOverByHand(adder, me).bundles
                    async(Dispatchers.Default) { bundles.forEach { takeByHand(me, adder, it) } }.await()
                } finally {
                    stop()
                }
                // As the arrival of a session does once it committed, the state's change is told.
                me.sessions.changed(me.accountId)
                val (keptInside, roomsInside) = inside.first()
                assertFalse(keptInside, "The neighbour was still kept in the transaction that took the deviceAdd.")
                assertFalse(displaced.device in roomsInside)
                assertFalse(displaced.device in me.kept())
                assertTrue(n.device in me.kept())
                assertTrue(displaced.device in me.activeDevices())
                val atReturn = memory.a.written.get()
                assertEquals(before, atReturn)
                held.release()
                awaitQuiet(counter)
                assertEquals(atReturn, memory.a.written.get(), WROTE_AFTER)
                go.complete(Unit)
                withTimeout(WAIT_MILLIS) { session.jobs.first().join() }
                assertEquals(NativeSessionEnd.NotKept, session.ends[me.name])
                assertEquals(atReturn, memory.a.written.get(), WROTE_AFTER)
                // The link drops the neighbour's room and gives the new device one; the session
                // with the host shows it the new state.
                eventually { n.device in rooms.peers && displaced.device !in rooms.peers }
                eventually { n.device in h1.activeDevices() }
            } finally {
                go.complete(Unit)
                held.release()
                session.jobs.forEach { it.cancelAndJoin() }
                vh.close()
            }
        }
    }

    /** In the ring of [readers] ordered by id, the two after [me] and the two before it, counted round. */
    private fun neighbours(
        readers: Collection<Id>,
        me: Id,
    ): Set<Id> {
        val ring = readers.sorted()
        val at = ring.indexOf(me)
        return listOf(1, 2, -1, -2).map { ring[(at + it).mod(ring.size)] }.toSet() - me
    }

    private fun SyncDevice.activeDevices(): Set<Id> = state().devices.filterValues { it.active }.keys

    private companion object {
        const val WAIT_MILLIS = 30_000L

        const val WROTE_AFTER = "The guest wrote to the neighbour after the statement returned."

        /** Seven guests and the host put opposite readers four places apart. */
        const val RING = 7

        /** Longer than a device is "met" for (`give.NOT_MET_MILLIS`, 30 days). */
        val NOT_MET = 31.days
    }
}
