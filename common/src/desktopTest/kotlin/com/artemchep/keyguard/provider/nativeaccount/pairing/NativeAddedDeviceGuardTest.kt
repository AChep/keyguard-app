package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.give.rooms
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.share.state
import com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.keptPeers
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Message 3 of a pairing, which holds the person's keys, and a removal of the device it adds:
 * the removal cancels the job that writes it and returns only once that job is over; nothing
 * of it goes after. On the test support's streams.
 */
class NativeAddedDeviceGuardTest {
    private val a = firstDevice("A")
    private val b = pairDevice(a, "B")
    private val c = pairDevice(a, "C")

    /** A send of message 3 under way, and a removal taken meanwhile. */
    private data class Sending(
        val guard: NativePairingGuard,
        val held: HeldWriteStream,
        val link: MemoryLink,
        val sending: Deferred<Boolean>,
        val removal: Deferred<NativeHostAnswer>,
    )

    /** Two messages of one frame each, as message 3 might be cut. */
    private fun messages() = listOf(
        MessageBytes(1, ByteArray(MESSAGE_SIZE) { 1 }),
        MessageBytes(1, ByteArray(MESSAGE_SIZE) { 2 }),
    )

    /**
     * A pairing of A that added B sends message 3 over a stream whose first write is held after
     * it was called; a removal of [removed] is taken on another coroutine.
     */
    private fun sendWhileRemoval(
        nonCancellable: Boolean,
        removed: () -> Id,
        check: suspend (Sending) -> Unit,
    ) = runBlocking {
        val guard = NativePairingGuard(a.accountId).apply { watch(device = b.device) }
        val stop = a.sessions.addKeptListener(guard)
        try {
            val link = MemoryLink(counter = AtomicLong())
            val held = HeldWriteStream(link.a, nonCancellable).apply { hold() }
            val wire = NativePairingWire(held, idleMs = WAIT_MILLIS)
            val sending = async(Dispatchers.Default) { guard.send(wire, messages()) }
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val removal = async(Dispatchers.Default) { a.removeDevice(removed()) }
            try {
                check(Sending(guard, held, link, sending, removal))
            } finally {
                // A failure lets go of what it holds: a held write would keep the test from ending.
                held.release()
                sending.cancel()
                removal.cancel()
            }
        } finally {
            stop()
        }
    }

    @Test
    fun `a write of message 3 held after its check when the device is removed gives the stream nothing`() =
        sendWhileRemoval(nonCancellable = false, removed = { b.device }) { run ->
            val (_, held, link) = run
            val sending = run.sending
            val removal = run.removal
            assertIs<NativeHostAnswer.Signed>(withTimeout(WAIT_MILLIS) { removal.await() })
            assertEquals(0L, link.a.written.get())
            held.release()
            assertFalse(withTimeout(WAIT_MILLIS) { sending.await() })
            assertEquals(0L, link.a.written.get(), "A frame of message 3 went after the removal returned.")
        }

    @Test
    fun `a removal returns only once a write of message 3 that does not take a cancellation is over`() =
        sendWhileRemoval(nonCancellable = true, removed = { b.device }) { run ->
            val (guard, held, link) = run
            val sending = run.sending
            val removal = run.removal
            withTimeout(WAIT_MILLIS) { while (!guard.removed) delay(POLL_MILLIS) }
            a.manager.mutate("after the removal") { }.bind()
            val early = withTimeoutOrNull(HELD_MILLIS) { removal.await() }
            assertNull(early, "The removal returned while a write was held.")
            held.release()
            assertIs<NativeHostAnswer.Signed>(withTimeout(WAIT_MILLIS) { removal.await() })
            // The held frame went before the removal returned; nothing after it.
            assertEquals(1L, link.a.written.get())
            assertFalse(withTimeout(WAIT_MILLIS) { sending.await() })
            assertEquals(1L, link.a.written.get(), "A frame of message 3 went after the removal returned.")
        }

    @Test
    fun `a removal of another device neither cancels message 3 nor waits for it`() =
        sendWhileRemoval(nonCancellable = false, removed = { c.device }) { run ->
            val (guard, held, link) = run
            val sending = run.sending
            val removal = run.removal
            assertIs<NativeHostAnswer.Signed>(withTimeout(WAIT_MILLIS) { removal.await() })
            assertFalse(guard.removed)
            held.release()
            assertTrue(withTimeout(WAIT_MILLIS) { sending.await() })
            assertEquals(2L, link.a.written.get())
        }

    @Test
    fun `among sixteen devices met lately, a statement of no concern lets the pairing complete, a removal ends it`() =
        runBlocking {
            // A recently met C and sixteen other devices. B sends pairing message 3 without having
            // met A. B must remain eligible while the first sixteen rooms are occupied.
            val others = List(ROOMS) { pairDevice(a, "M$it") }
            a.locked { database ->
                (others + c).forEach { NativePeers(database, a.accountId).recordMet(it.device, a.now) }
            }
            val first = a.locked { database ->
                rooms(a.store().giverState(), NativePeers(database, a.accountId)::lastMet, a.now.toEpochMilliseconds())
            }
            assertFalse(b.device in first)
            assertTrue(b.device in a.locked { keptPeers(it, a.store(), a.now) })
            val guard = NativePairingGuard(a.accountId).apply { watch(device = b.device) }
            val stop = a.sessions.addKeptListener(guard)
            try {
                // Another device removes C, and A takes that statement: it is of no concern to B.
                val other = others.first()
                assertIs<NativeHostAnswer.Signed>(other.removeDevice(c.device))
                handOverByHand(other, a).bundles.forEach { takeByHand(a, other, it) }
                assertFalse(c.device in a.locked { keptPeers(it, a.store(), a.now) })
                assertTrue(b.device in a.locked { keptPeers(it, a.store(), a.now) })
                assertFalse(guard.removed, "The pairing was ended by a statement of no concern.")
                val link = MemoryLink(counter = AtomicLong())
                assertTrue(guard.send(NativePairingWire(link.a, idleMs = WAIT_MILLIS), messages()))
                assertEquals(2L, link.a.written.get())
                // A removal of the added device still ends it.
                assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
                assertTrue(guard.removed)
            } finally {
                stop()
            }
        }

    @Test
    fun `a statement that leaves the added device active but not kept lets the pairing complete`() = runBlocking {
        // On a guest's device another guest's device is active and not kept: they read no
        // collection together. A guard of a pairing that added it asks whether it is active.
        val h1 = shareableHost("H1")
        val g = inviteGuest(h1, "G")
        val p = inviteGuest(h1, "P")
        handOver(h1, g)
        val active = { g.state().devices.filterValues { it.active }.keys }
        assertTrue(p.device in active())
        assertFalse(p.device in g.locked { keptPeers(it, g.store(), g.now) })
        val guard = NativePairingGuard(g.accountId).apply { watch(device = p.device) }
        val stop = g.sessions.addKeptListener(guard)
        try {
            // The host invites another guest, and G takes that: P is still active, and still not kept.
            inviteGuest(h1, "Q")
            handOver(h1, g)
            assertFalse(p.device in g.locked { keptPeers(it, g.store(), g.now) })
            assertFalse(guard.removed, "The pairing was ended for a device that is active, only not kept.")
            val link = MemoryLink(counter = AtomicLong())
            assertTrue(guard.send(NativePairingWire(link.a, idleMs = WAIT_MILLIS), messages()))
            assertEquals(2L, link.a.written.get())
            // A removal of P still ends it.
            h1.hostRemove(RemovalTarget.DeviceCut(p.device))
            handOver(h1, g)
            assertFalse(p.device in active())
            assertTrue(guard.removed)
        } finally {
            stop()
        }
    }

    private companion object {
        /** The rooms a device keeps at most (`give.ROOMS_LIMIT`). */
        const val ROOMS = 16

        const val MESSAGE_SIZE = 64

        const val WAIT_MILLIS = 30_000L

        /** How long a test looks for what must not come: a removal that returns while a write is held. */
        const val HELD_MILLIS = 500L

        const val POLL_MILLIS = 5L
    }
}
