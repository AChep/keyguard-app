package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The messages of a pairing on a stream that stops taking frames: a send that writes no frame
 * within the idle bound ends, as an idle pairing does; one that writes each frame within it goes
 * on, however long it is in whole. And a pairing that takes what arrives slower than it comes:
 * the stream is read only as far as it took.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativePairingWireTest {
    private fun messages(count: Int) = List(count) { MessageBytes(1, ByteArray(MESSAGE_SIZE) { it.toByte() }) }

    @Test
    fun `a send to a stream that stops taking frames ends within the idle bound`() = runBlocking {
        val link = MemoryLink(counter = AtomicLong())
        val held = HeldWriteStream(link.a).apply { hold() }
        val wire = NativePairingWire(held, idleMs = IDLE_MILLIS)
        assertFailsWith<NativePairingIdleException> {
            withTimeout(WAIT_MILLIS) { wire.send(messages(2)) }
        }
        assertEquals(0L, link.a.written.get())
        assertEquals(0, held.held.value, "The write that waited was let go.")
    }

    @Test
    fun `a send longer than the idle bound in whole, each frame within it, goes`() = runBlocking {
        val link = MemoryLink(counter = AtomicLong(), writeDelayMillis = IDLE_MILLIS / 4)
        val wire = NativePairingWire(link.a, idleMs = IDLE_MILLIS)
        assertTrue(withTimeout(WAIT_MILLIS) { wire.send(messages(FRAMES)) { true } })
        assertEquals(FRAMES.toLong(), link.a.written.get())
    }

    @Test
    fun `complete accepted frames reset idle for one large message`() = runTest {
        val message = MessageBytes(1, ByteArray(256 * 1024))
        val frames = FrameWriter().frames(message)
        val stream = object : ByteStream by Feed(emptyList()) {
            val incoming = ArrayDeque(frames)

            // About two idle intervals in total, even if the frame size changes.
            override suspend fun read(): ByteArray? = incoming.removeFirstOrNull()?.also { delay(200L / frames.size) }
        }
        val events = NativePairingEvents()
        NativePairingWire(stream, idleMs = 100L).listen(this, events)
        val event = assertIs<NativePairingEvent.Arrived>(events.receiveTransfer(100L))
        assertTrue(testScheduler.currentTime > 100L)
        assertTrue(message.bytes.contentEquals(event.message.bytes))
        assertEquals(NativePairingEvent.Closed, events.receiveTransfer(100L))
    }

    @Test
    fun `stalled or trickling transfers have finite waits`() = runTest {
        val events = NativePairingEvents()
        launch {
            delay(50L)
            events.advanced()
        }
        assertNull(events.receiveTransfer(100L))
        assertEquals(150L, testScheduler.currentTime)
        backgroundScope.launch {
            while (true) {
                delay(30L)
                events.advanced()
            }
        }
        assertNull(events.receiveTransfer(100L))
        assertEquals(550L, testScheduler.currentTime)
    }

    /** A stream of [frames], each read once, that counts the reads; nothing is written to it. */
    private class Feed(frames: List<ByteArray>) : ByteStream {
        private val left = ArrayDeque(frames)

        val reads = AtomicInteger()

        override suspend fun read(): ByteArray? = synchronized(left) { left.removeFirstOrNull() }
            ?.also { reads.incrementAndGet() }

        override suspend fun write(bytes: ByteArray) = error("Nothing is written.")

        override suspend fun awaitWritable() = Unit

        override suspend fun close() = Unit
    }

    @Test
    fun `a pairing slower than its stream reads it only as far as it took, and hears its person meanwhile`() =
        runBlocking(Dispatchers.Default) {
            val writer = FrameWriter()
            val sent = List(COUNT) { index -> MessageBytes(1, ByteArray(MESSAGE_SIZE) { index.toByte() }) }
            val feed = Feed(sent.flatMap(writer::frames))
            val events = NativePairingEvents()
            val ahead = NativePairingEvents.ARRIVALS_AHEAD
            val listening = NativePairingWire(feed, idleMs = IDLE_MILLIS).listen(this, events)
            try {
                // Nothing is taken: the stream is read as far as the room, and the frame that waits for it.
                delay(SETTLE_MILLIS)
                assertEquals(ahead + 1, feed.reads.get())
                // The person is heard all the same, after what arrived before.
                events.act(NativePairingEvent.Confirmed)
                val taken = mutableListOf<NativePairingEvent>()
                while (taken.lastOrNull() != NativePairingEvent.Closed) {
                    taken += withTimeout(WAIT_MILLIS) { events.receive() }
                    // Slowly: the stream is never read further ahead than that.
                    delay(SLOW_MILLIS)
                    val arrived = taken.count { it is NativePairingEvent.Arrived }
                    assertTrue(feed.reads.get() <= arrived + ahead + 1, "${feed.reads.get()} read, $arrived taken")
                }
                assertEquals(NativePairingEvent.Confirmed, taken[ahead])
                val messages = taken.filterIsInstance<NativePairingEvent.Arrived>().map { it.message }
                assertEquals(sent.map { it.bytes.toList() }, messages.map { it.bytes.toList() })
            } finally {
                listening.cancel()
            }
        }

    private companion object {
        const val MESSAGE_SIZE = 64

        /** Messages of one frame each. */
        const val COUNT = 24

        /** Long enough for a reader that would not wait to read every frame. */
        const val SETTLE_MILLIS = 500L

        const val SLOW_MILLIS = 20L

        const val IDLE_MILLIS = 400L

        /** Twice the idle bound in whole, at a quarter of it each. */
        const val FRAMES = 8

        const val WAIT_MILLIS = 30_000L
    }
}
