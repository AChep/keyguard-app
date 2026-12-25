package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The tail of a stream over the relay with its production limits, through the real socket path
 * (`RelayHub` over [TestRelayWire]): what a room queued reaches the peer when the room stops right
 * after its last write, though the pace of the connection holds it in the outbox; closing the
 * connector cuts it.
 */
class RelayTailTest {
    @Test
    fun `a stream whose room stops right after its last write reaches the peer whole, its close included`() = realTime {
        val relay = TestRelay(limits = TestRelay.PRODUCTION_LIMITS)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val aWire = TestRelayWire(relay)
            val bWire = TestRelayWire(relay)
            // The stream frames of A that reached the relay, by type.
            val reached = Collections.synchronizedList(mutableListOf<Int>())
            aWire.beforeForward = { payload ->
                reached += payload.first().toInt()
                true
            }
            // What the relay handed B, in order: the stream frames of A, by type, and A's departure.
            val handed = Collections.synchronizedList(mutableListOf<Int>())
            // A's departure reaches B once B read the end of the stream: that end came with A's close.
            val bEnded = CompletableDeferred<Unit>()
            bWire.beforeDeliver = { frame ->
                val event = streamEvent(frame)
                event?.let { handed += it }
                if (event == DEPARTURE) bEnded.await()
            }
            val a = RelayHub(dialer = aWire, scope = scope).open(ROOM)
            val b = RelayHub(dialer = bWire, scope = scope).open(ROOM)
            val aRoom = scope.launch { a.run() }
            scope.launch { b.run() }
            val aSelf = a.client.state.filterIsInstance<RelayState.Joined>().first().self
            val bSelf = b.client.state.filterIsInstance<RelayState.Joined>().first().self
            val aTransport = RelayForwardTransport(a.client, { bSelf }, Random(1)::nextBytes)
            val bTransport = RelayForwardTransport(b.client, { aSelf }, Random(2)::nextBytes)
            val aForward = scope.launch { aTransport.run() }
            scope.launch { bTransport.run() }
            a.client.presence.first { bSelf in it }
            b.client.presence.first { aSelf in it }

            val initiator = async { aTransport.connect("device-b", ConnectRole.INITIATOR) }
            val sb = withTimeout(TIMEOUT) { bTransport.connect("device-a", ConnectRole.RESPONDER) }
            val sa = withTimeout(TIMEOUT) { initiator.await() }
            val received = async {
                buildList {
                    while (true) add(sb.read() ?: break)
                }.also { bEnded.complete(Unit) }
            }
            // More than the burst of the pace, 20 messages: the last wait in the outbox.
            repeat(MESSAGES) { i -> sa.write(message(i)) }
            sa.close()
            // The room stops at once: nothing waits for the frames to leave.
            aForward.cancel()
            aRoom.cancel()

            val messages = withTimeout(TIMEOUT) { received.await() }
            assertEquals(MESSAGES, messages.size)
            messages.forEachIndexed { i, bytes -> assertContentEquals(message(i), bytes) }
            // A is done sending once its WebSocket closed; B sees it leave after that.
            eventually { aWire.open.get() == 0 && DEPARTURE in synchronized(handed) { handed.toList() } }
            val stream = listOf(TYPE_OPEN) + List(MESSAGES) { TYPE_DATA } + TYPE_CLOSE
            assertEquals(stream, synchronized(reached) { reached.toList() })
            assertEquals(stream + DEPARTURE, synchronized(handed) { handed.toList() })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `over a network that takes its time, a frame written right before its room stops reaches the peer`() =
        realTime {
            val relay = TestRelay()
            relay.forwardDelayMs = NETWORK_DELAY_MS
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val a = RelayHub(dialer = TestRelayWire(relay), scope = scope).open(ROOM)
                val b = RelayHub(dialer = TestRelayWire(relay), scope = scope).open(ROOM)
                val aRoom = scope.launch { a.run() }
                scope.launch { b.run() }
                val aSelf = withTimeout(TIMEOUT) { a.client.state.filterIsInstance<RelayState.Joined>().first() }.self
                val bSelf = withTimeout(TIMEOUT) { b.client.state.filterIsInstance<RelayState.Joined>().first() }.self
                withTimeout(TIMEOUT) { b.client.presence.first { aSelf in it } }
                val got = scope.async { b.client.forwarded.first() }

                // The leave, and the close, go after the frame: the relay reads them after it too.
                a.client.forward(bSelf, byteArrayOf(7))
                aRoom.cancel()
                assertContentEquals(byteArrayOf(7), withTimeout(TIMEOUT) { got.await() }.payload)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `over a slow network, a join still on its way as the relay drops the WebSocket enters no room`() = realTime {
        val relay = TestRelay()
        relay.forwardDelayMs = NETWORK_DELAY_MS
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val wire = TestRelayWire(relay)
            val hub = RelayHub(dialer = wire, scope = scope)
            val a = hub.open(ROOM)
            scope.launch { a.run() }
            val self = withTimeout(TIMEOUT) { a.client.state.filterIsInstance<RelayState.Joined>().first() }.self
            val frameSent = CompletableDeferred<Unit>()
            val joinSent = CompletableDeferred<Unit>()
            wire.afterSend = { frame ->
                when {
                    frame is Frame.Binary -> frameSent.complete(Unit)
                    isJoinOf(frame, OTHER_ROOM) -> joinSent.complete(Unit)
                }
            }
            // A frame on its way, and a join written behind it that has not arrived yet.
            a.client.forward(PEER, byteArrayOf(7))
            withTimeout(TIMEOUT) { frameSent.await() }
            scope.launch { hub.open(OTHER_ROOM).run() }
            withTimeout(TIMEOUT) { joinSent.await() }
            assertEquals(1, wire.joins.get(), "The join arrived before the drop.")

            wire.dropAll()
            delay(NETWORK_DELAY_MS * 2)
            assertEquals(setOf(ROOM), wire.rooms.getValue(self).toSet(), "The join entered a room after the drop.")
            assertTrue(self !in wire.members, "A member of the dropped WebSocket is left in a room.")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a join whose answer the drop of its WebSocket cuts short leaves no member in the room`() = realTime {
        val relay = TestRelay()
        relay.forwardDelayMs = NETWORK_DELAY_MS
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val wire = TestRelayWire(relay)
            val hub = RelayHub(dialer = wire, scope = scope)
            val a = hub.open(ROOM)
            scope.launch { a.run() }
            val self = withTimeout(TIMEOUT) { a.client.state.filterIsInstance<RelayState.Joined>().first() }.self
            // The relay let the join of the other room in; its answer waits.
            val answering = CompletableDeferred<Unit>()
            wire.beforeDeliver = { frame ->
                if (isJoinedOf(frame, OTHER_ROOM)) {
                    answering.complete(Unit)
                    awaitCancellation()
                }
            }
            scope.launch { hub.open(OTHER_ROOM).run() }
            withTimeout(TIMEOUT) { answering.await() }

            wire.dropAll()
            // The relay cleaned up the dropped WebSocket.
            eventually { self !in wire.members }
            val fresh = relay.room(OTHER_ROOM).join()
            assertTrue(self !in fresh.presence.value, "A member of the dropped WebSocket is left in the room.")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a join whose answer the dropped WebSocket could not take lets no member in`() = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val wire = TestRelayWire(relay)
            val hub = RelayHub(dialer = wire, scope = scope)
            val a = hub.open(ROOM)
            scope.launch { a.run() }
            val self = withTimeout(TIMEOUT) { a.client.state.filterIsInstance<RelayState.Joined>().first() }.self
            // The WebSocket drops just as the relay hands over the answer to the join of the other room.
            wire.beforeDeliver = { frame -> if (isJoinedOf(frame, OTHER_ROOM)) wire.dropAll() }
            // Looked at once the relay is done with the join, before it cleans up the dropped WebSocket:
            // that waits for the writer, which is still in this send.
            val seen = CompletableDeferred<Boolean>()
            wire.afterSend = { frame ->
                if (isJoinOf(frame, OTHER_ROOM)) seen.complete(self in relay.room(OTHER_ROOM).join().presence.value)
            }
            scope.launch { hub.open(OTHER_ROOM).run() }

            assertFalse(withTimeout(TIMEOUT) { seen.await() }, "A member whose join was never answered is in the room.")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `closing the connector cuts its WebSockets at once, one that writes what its rooms queued too`() = realTime {
        val wire = TestRelayWire(TestRelay())
        val stalled = CompletableDeferred<Unit>()
        // The relay stops reading: the frames of the room stay queued.
        wire.beforeForward = {
            stalled.complete(Unit)
            awaitCancellation()
        }
        val connector = ClosableKeyguardRelayConnector(dialerOf = { wire })
        val connection = connector.open(ENDPOINT, RelayRoom.forInvite(ByteArray(32) { 1 }, NativeCryptoGenerator()))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val run = scope.launch { connection.run() }
            connection.client.state.filterIsInstance<RelayState.Joined>().first()
            repeat(3) { connection.client.forward(PEER, ByteArray(10)) }
            withTimeout(TIMEOUT) { stalled.await() }
            run.cancel()
            // The cut below must find a WebSocket that drains.
            eventually { connector.isDraining() }
            assertEquals(1, wire.open.get(), "The WebSocket closed with frames queued.")
            val drained = scope.async { connector.awaitDrained() }

            val closedAt = TimeSource.Monotonic.markNow()
            connector.close()
            eventually { wire.open.get() == 0 }
            withTimeout(TIMEOUT) { drained.await() }
            val closedIn = closedAt.elapsedNow()
            assertTrue(closedIn < CUT, "The WebSocket closed $closedIn after the connector.")
        } finally {
            scope.cancel()
        }
    }

    private fun message(i: Int): ByteArray = ByteArray(MESSAGE_BYTES) { (i + it).toByte() }

    /** Whether [frame] is a client's join of [room]. */
    private fun isJoinOf(
        frame: Frame,
        room: String,
    ): Boolean = frame is Frame.Text && frame.readText() == RelayCodec.join(room)

    /** Whether [frame] is the relay's answer to a join of [room]. */
    private fun isJoinedOf(
        frame: Frame,
        room: String,
    ): Boolean =
        frame is Frame.Text && (RelayCodec.decodeText(frame.readText()) as? RelayServerFrame.Joined)?.room == room

    /** The type of a stream frame the relay hands over, or [DEPARTURE] for a peer that leaves. */
    private fun streamEvent(frame: Frame): Int? = when (frame) {
        is Frame.Binary -> RelayCodec.decodeBinary(frame.data)?.payload?.first()?.toInt()

        is Frame.Text -> (RelayCodec.decodeText(frame.readText()) as? RelayServerFrame.Presence)
            ?.takeUnless { it.joined }
            ?.let { DEPARTURE }

        else -> null
    }

    private companion object {
        val ROOM = "5a".repeat(RelayCodec.ROOM_ID_BYTES)
        val OTHER_ROOM = "5b".repeat(RelayCodec.ROOM_ID_BYTES)

        const val MESSAGES = 40
        const val MESSAGE_BYTES = 1_000
        const val TIMEOUT = 10_000L

        /** Half the round trip of a slow network. */
        const val NETWORK_DELAY_MS = 200L

        val ENDPOINT = RelayEndpoint("https://relay.example.com")
        val PEER = "7a".repeat(16)

        /** Well under the drain bound of the connection. */
        val CUT = 1.seconds

        const val TYPE_OPEN = 1
        const val TYPE_DATA = 3
        const val TYPE_CLOSE = 4

        /** A peer left the room. */
        const val DEPARTURE = -1
    }
}
