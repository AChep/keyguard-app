package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// One function per scenario.
@Suppress("TooManyFunctions", "LargeClass")
class RelayHubTest {
    @Test
    fun `rooms share one WebSocket and the peer id the relay draws`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        val self = wire.peer
        // A join names only its room: the welcome named the peer id.
        assertEquals(setOf("t", "room"), wire.nextJoin(ROOM_A).keys)
        wire.nextJoin(ROOM_B)
        assertEquals(RelayState.Connecting, a.client.state.value)

        wire.text(joined(ROOM_A, X))
        runCurrent()
        assertEquals(RelayState.Joined(self, TICKET), a.client.state.value)
        assertEquals(setOf(X), a.client.presence.value)
        assertEquals(RelayState.Connecting, b.client.state.value)
        assertNotConnected { b.client.publish(Y, byteArrayOf(1)) }

        wire.text(joined(ROOM_B, Y))
        wire.text(presence(ROOM_B, Z, "join"))
        wire.text(presence(ROOM_A, X, "leave"))
        runCurrent()
        assertEquals(RelayState.Joined(self, TICKET), b.client.state.value)
        assertEquals(setOf(Y, Z), b.client.presence.value)
        assertEquals(emptySet(), a.client.presence.value)

        // Messages reach the room they were published in.
        val aMessages = collect(a.client.messages)
        val bMessages = collect(b.client.messages)
        wire.text(msg(ROOM_B, Y, byteArrayOf(2)))
        wire.text(msg(ROOM_A, Z, byteArrayOf(1)))
        runCurrent()
        assertEquals(listOf(Z), aMessages.map { it.from })
        assertEquals(listOf(Y), bMessages.map { it.from })
        assertContentEquals(byteArrayOf(2), bMessages.single().data)

        // A publication names its room.
        b.client.publish(Y, byteArrayOf(5))
        runCurrent()
        val pub = wire.next()
        assertEquals("pub", pub.field("t"))
        assertEquals(ROOM_B, pub.field("room"))
        assertEquals(Y, pub.field("to"))
        assertEquals(1, dialer.dials)
    }

    @Test
    fun `a forwarded frame reaches only its room`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X, Z))
        wire.text(joined(ROOM_B, Y, Z))
        val aFrames = collect(a.client.forwarded)
        val bFrames = collect(b.client.forwarded)
        runCurrent()

        wire.binary(ROOM_A, X, byteArrayOf(1))
        wire.binary(ROOM_B, Y, byteArrayOf(2))
        // Z is in both rooms: each frame reaches the room it names.
        wire.binary(ROOM_A, Z, byteArrayOf(3))
        wire.binary(ROOM_B, Z, byteArrayOf(4))
        // Not from a peer of the room it names, or from a room this WebSocket is not in: dropped.
        wire.binary(ROOM_A, Y, byteArrayOf(5))
        wire.binary(ROOM_A, W, byteArrayOf(6))
        wire.binary(ROOM_C, X, byteArrayOf(7))
        runCurrent()
        assertEquals(listOf(X to 1, Z to 3), aFrames.map { it.from to it.payload.single().toInt() })
        assertEquals(listOf(Y to 2, Z to 4), bFrames.map { it.from to it.payload.single().toInt() })
        assertEquals(setOf(ROOM_A), aFrames.map { it.room }.toSet())
        assertEquals(setOf(ROOM_B), bFrames.map { it.room }.toSet())

        a.client.forward(X, byteArrayOf(9))
        runCurrent()
        val forward = wire.fromClient.tryReceive().getOrThrow()
        assertIs<Frame.Binary>(forward)
        assertContentEquals(RelayCodec.forward(ROOM_A, X, byteArrayOf(9)), forward.readBytes())
    }

    @Test
    fun `the WebSocket closes after its last room stops`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        val aJob = start(a)
        val bJob = start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A))
        wire.text(joined(ROOM_B))
        runCurrent()

        aJob.cancel()
        runCurrent()
        val leave = wire.next()
        assertEquals("leave", leave.field("t"))
        assertEquals(ROOM_A, leave.field("room"))
        assertEquals(RelayState.Disconnected(null), a.client.state.value)
        assertNotConnected { a.client.publish(X, byteArrayOf(1)) }
        assertFalse(wire.closed.isCompleted)
        assertTrue(b.client.state.value is RelayState.Joined)

        bJob.cancel()
        runCurrent()
        assertTrue(wire.closed.isCompleted)

        // The next room opens a new one.
        start(hub.open(ROOM_C))
        runCurrent()
        assertEquals(2, dialer.dials)
        dialer.wires.receive().nextJoin(ROOM_C)
    }

    @Test
    fun `a reconnect rejoins every room under a new peer id`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        runCurrent()
        assertNotNull(a.client.forwardCredit)

        wire.close(code = 1013)
        runCurrent()
        assertEquals(RelayState.Disconnected(RelayError.SlowConsumer), a.client.state.value)
        assertEquals(RelayState.Disconnected(RelayError.SlowConsumer), b.client.state.value)
        assertEquals(emptySet(), a.client.presence.value)
        assertNull(a.client.forwardCredit)
        assertNotConnected { a.client.publish(X, byteArrayOf(1)) }
        assertEquals(1, dialer.dials)

        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        val next = dialer.wires.receive()
        assertNotEquals(wire.peer, next.peer)
        next.nextJoin(ROOM_A)
        next.nextJoin(ROOM_B)
        assertEquals(RelayState.Connecting, a.client.state.value)
        next.text(joined(ROOM_A, X))
        runCurrent()
        assertEquals(RelayState.Joined(next.peer, TICKET), a.client.state.value)
    }

    @Test
    fun `a refused join waits on its own`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        val self = wire.peer
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        val aErrors = collect(a.client.errors)
        val bErrors = collect(b.client.errors)
        runCurrent()

        wire.text(err("room_full", ROOM_A))
        wire.text(joined(ROOM_B, Y))
        runCurrent()
        assertEquals(RelayState.Disconnected(RelayError.RoomFull), a.client.state.value)
        assertEquals(listOf<RelayError>(RelayError.RoomFull), aErrors)
        assertEquals(emptyList(), bErrors)
        assertEquals(RelayState.Joined(self, TICKET), b.client.state.value)

        // The same WebSocket asks again after a backoff.
        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        wire.nextJoin(ROOM_A)
        assertEquals(RelayState.Connecting, a.client.state.value)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        assertEquals(RelayState.Joined(self, TICKET), a.client.state.value)
        assertFalse(wire.closed.isCompleted)
        assertEquals(1, dialer.dials)
    }

    @Test
    fun `a join over the rooms of an address backs off on the same WebSocket`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A))
        wire.text(err("rate_limited", ROOM_B))
        runCurrent()
        assertEquals(RelayState.Disconnected(RelayError.RateLimited), b.client.state.value)
        assertTrue(a.client.state.value is RelayState.Joined)

        // No other WebSocket: it would count toward the same address.
        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        wire.nextJoin(ROOM_B)
        assertEquals(1, dialer.dials)
        assertFalse(wire.closed.isCompleted)
    }

    @Test
    fun `an unknown type is no reason to reconnect, and unknown frames are ignored`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        val errors = collect(a.client.errors)
        val messages = collect(a.client.messages)
        runCurrent()

        wire.text(err("unknown_type"))
        wire.text("""{"t":"news","room":"$ROOM_A","x":[1]}""")
        // A second welcome means nothing: the peer id stays.
        wire.text(welcome(Y))
        wire.text(msg(ROOM_A, X, byteArrayOf(1)))
        runCurrent()
        assertEquals(listOf<RelayError>(RelayError.UnknownType), errors)
        assertEquals(listOf(X), messages.map { it.from })
        assertEquals(RelayState.Joined(wire.peer, TICKET), a.client.state.value)
        assertFalse(wire.closed.isCompleted)
        assertEquals(1, dialer.dials)
    }

    @Test
    fun `a relay of another version, or without forwarding, is incompatible`() = runTest {
        val greetings = listOf(
            welcome(X, version = 2),
            welcome(X, features = "[\"room-forward-v2\"]"),
            // Too small for a session frame.
            welcome(X, limits = """{"maxMessageBytes":1024}"""),
            // A limit that is not positive.
            welcome(X, limits = """{"queuedFrames":0}"""),
            // Not a welcome first.
            """{"t":"pong"}""",
            joined(ROOM_A),
        )
        for (greeting in greetings) {
            val dialer = FakeDialer(greeting = { greeting })
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val job = start(a)
            runCurrent()
            val wire = dialer.wires.receive()
            assertTrue(wire.closed.isCompleted, greeting)
            assertEquals(RelayState.Disconnected(RelayError.Incompatible), a.client.state.value, greeting)
            // Nothing went to it.
            assertTrue(wire.fromClient.isEmpty, greeting)
            job.cancel()
        }
    }

    @Test
    fun `a relay that refuses the token says so before the welcome`() = runTest {
        val dialer = FakeDialer(greeting = { err("unauthorized") })
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        assertTrue(dialer.wires.receive().closed.isCompleted)
        assertEquals(RelayState.Disconnected(RelayError.Unauthorized), a.client.state.value)
    }

    @Test
    fun `a relay that sends no welcome times out`() = runTest {
        val dialer = FakeDialer(greeting = { null })
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        advanceTimeBy(RelayHub.JOIN_TIMEOUT_MS + 1)
        runCurrent()
        assertTrue(wire.closed.isCompleted)
        assertEquals(RelayState.Disconnected(RelayError.Timeout), a.client.state.value)
    }

    @Test
    fun `the limits of the welcome apply to the connection`() = runTest {
        val limits = """{"maxMessageBytes":40000,"queuedFrames":40,"idleSeconds":60,"future":7}"""
        val dialer = FakeDialer(greeting = { peer -> welcome(peer, limits = limits) })
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        val expected = RelayLimits(maxMessageBytes = 40_000, queuedFrames = 40)
        assertEquals(RelayState.Joined(wire.peer, TICKET, expected), a.client.state.value)
        // A quarter of the queue stays free for the other frames.
        assertEquals(30, a.client.forwardCredit?.total)
        // Within the bytes the relay queues too, at the largest forwarded message of a stream each.
        assertEquals(18, RelayForwardCredit.of(expected.copy(queuedBytes = 800_000)).total)
        assertEquals(30, RelayForwardCredit.of(expected.copy(queuedBytes = 1L shl 40)).total)
        assertEquals(1, RelayForwardCredit.of(expected.copy(queuedBytes = 1)).total)
        // The production relay: 23 messages of 32,842 bytes in three quarters of 1 MiB.
        assertEquals(23, RelayForwardCredit.of(RelayLimits(queuedBytes = 1L shl 20)).total)
        // A relay whose messages are smaller than a stream's counts each at its own size.
        assertEquals(20, RelayForwardCredit.of(RelayLimits(maxMessageBytes = 30_000, queuedBytes = 800_000)).total)

        // The relay's message size, not the protocol's.
        val tooBig = assertFailsWith<RelayException> { a.client.forward(X, ByteArray(40_000)) }
        assertEquals(RelayError.FrameTooBig, tooBig.error)
        a.client.forward(X, ByteArray(40_000 - RelayCodec.FORWARD_HEADER_SIZE))
        assertFailsWith<RelayException> { a.client.publish(X, ByteArray(30_000)) }
    }

    @Test
    fun `a room holds no more peers than the welcome allows`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> welcome(peer, limits = """{"peersPerRoom":3}""") })
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X, Y, Z))
        runCurrent()
        assertEquals(setOf(X, Y), a.client.presence.value)

        wire.text(presence(ROOM_A, W, "join"))
        runCurrent()
        assertEquals(setOf(X, Y), a.client.presence.value)
        wire.text(presence(ROOM_A, X, "leave"))
        wire.text(presence(ROOM_A, W, "join"))
        runCurrent()
        assertEquals(setOf(Y, W), a.client.presence.value)
    }

    @Test
    fun `the welcome sets the pace of the connection`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> welcome(peer, limits = """{"messagesPerSecond":5}""") })
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()

        // 4 messages per second: 0.8 of the relay's 5, after a burst of 2 the join took one of.
        backgroundScope.launch { repeat(9) { a.client.publish(X, byteArrayOf(1)) } }
        advanceTimeBy(1_000L)
        runCurrent()
        val sentInASecond = generateSequence { wire.fromClient.tryReceive().getOrNull() }.count()
        assertTrue(sentInASecond in 4..6, "sent $sentInASecond")
    }

    @Test
    fun `an unanswered join ends the connection`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A))
        runCurrent()

        advanceTimeBy(RelayHub.JOIN_TIMEOUT_MS - 1)
        runCurrent()
        assertFalse(wire.closed.isCompleted)
        advanceTimeBy(2)
        runCurrent()
        assertTrue(wire.closed.isCompleted)
        assertEquals(RelayState.Disconnected(RelayError.Timeout), a.client.state.value)
        assertEquals(RelayState.Disconnected(RelayError.Timeout), b.client.state.value)
    }

    @Test
    fun `a room that comes back behind its own leave has the whole join timeout from when its join went`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        val aJob = start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        runCurrent()
        // A's tail takes 1.5 s to leave; A comes back at once.
        val gate = CompletableDeferred<Unit>()
        wire.gate = gate
        repeat(FEW) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        aJob.cancel()
        val again = hub.open(ROOM_A)
        start(again)
        runCurrent()
        advanceTimeBy(SLOW_TAIL_MS)
        gate.complete(Unit)
        runCurrent()
        assertEquals(List(FEW) { "frame" } + "leave" + "join", wire.taken().map(::kind))

        // The relay answers 14 s after the join went.
        advanceTimeBy(RelayHub.JOIN_TIMEOUT_MS - 1_000L)
        runCurrent()
        wire.text(joined(ROOM_A, X))
        runCurrent()
        assertFalse(wire.closed.isCompleted, "The connection ended before the answer.")
        assertEquals(RelayState.Joined(wire.peer, TICKET), again.client.state.value)
        assertEquals(RelayState.Joined(wire.peer, TICKET), b.client.state.value)
    }

    @Test
    fun `pings keep the connection, silence ends it`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A))
        runCurrent()

        // A third of the relay's 60 s idle timeout.
        assertEquals(RelayHub.PING_INTERVAL_MS, RelayHub.pingIntervalMs(RelayLimits()))
        advanceTimeBy(RelayHub.PING_INTERVAL_MS + 1)
        assertEquals("ping", wire.next().field("t"))
        wire.text("""{"t":"pong"}""")
        runCurrent()
        // The pings 20 s and 40 s after the pong are within the silence timeout, 60 s is not.
        repeat(2) {
            advanceTimeBy(RelayHub.PING_INTERVAL_MS)
            assertEquals("ping", wire.next().field("t"))
        }
        assertFalse(wire.closed.isCompleted)
        advanceTimeBy(RelayHub.PING_INTERVAL_MS)
        runCurrent()
        assertTrue(wire.closed.isCompleted)
        assertEquals(RelayState.Disconnected(RelayError.Timeout), a.client.state.value)
    }

    @Test
    fun `silence ends a connection whose writer is held and whose outbox is full, for every room of it`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        val aJob = start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        runCurrent()
        // The writer is held on A's first frame; 30 more wait in the outbox.
        wire.gate = CompletableDeferred()
        repeat(OUTBOX_CAPACITY - 1) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        runCurrent()
        // A stops: its barrier takes the next place, and the ping at 20 s the last one.
        aJob.cancel()
        runCurrent()

        // Nothing comes from the relay: the check at 60 s is the first past its 50 s of silence.
        val checkAt = 3 * RelayHub.PING_INTERVAL_MS
        assertTrue(checkAt > RelayHub.silenceTimeoutMs(RelayHub.PING_INTERVAL_MS))
        advanceTimeBy(checkAt - testScheduler.currentTime - 1)
        runCurrent()
        assertFalse(wire.closed.isCompleted)
        assertEquals(RelayState.Joined(wire.peer, TICKET), b.client.state.value)
        advanceTimeBy(2)
        runCurrent()
        assertTrue(wire.closed.isCompleted, "The connection outlived its silence bound.")
        assertEquals(RelayState.Disconnected(RelayError.Timeout), b.client.state.value)
    }

    @Test
    fun `a relay with a short idle timeout gets pinged more often`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> welcome(peer, limits = """{"idleSeconds":6}""") })
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A))
        runCurrent()

        advanceTimeBy(2_001L)
        assertEquals("ping", wire.next().field("t"))
        wire.text("""{"t":"pong"}""")
        advanceTimeBy(2_000L)
        assertEquals("ping", wire.next().field("t"))
        assertFalse(wire.closed.isCompleted)
    }

    @Test
    fun `more rooms than a WebSocket holds open another`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val rooms = List(RelayHub.MAX_ROOMS_PER_SOCKET + 1) { i -> room(i) }
        val jobs = rooms.map { start(hub.open(it)) }
        runCurrent()
        val first = dialer.wires.receive()
        val second = dialer.wires.receive()
        rooms.dropLast(1).forEach { first.nextJoin(it) }
        second.nextJoin(rooms.last())
        assertNotEquals(first.peer, second.peer)

        jobs.last().cancel()
        runCurrent()
        assertTrue(second.closed.isCompleted)
        assertFalse(first.closed.isCompleted)
    }

    @Test
    fun `a welcome with fewer rooms per connection moves the other rooms`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> welcome(peer, limits = """{"roomsPerConnection":2}""") })
        val hub = hub(dialer)
        val rooms = listOf(ROOM_A, ROOM_B, ROOM_C)
        val clients = rooms.map { hub.open(it) }
        clients.forEach { start(it) }
        runCurrent()
        val first = dialer.wires.receive()
        first.nextJoin(ROOM_A)
        first.nextJoin(ROOM_B)
        assertTrue(first.fromClient.isEmpty)
        val second = dialer.wires.receive()
        second.nextJoin(ROOM_C)
        second.text(joined(ROOM_C))
        runCurrent()
        val limits = RelayLimits(roomsPerConnection = 2)
        assertEquals(RelayState.Joined(second.peer, TICKET, limits), clients[2].client.state.value)
    }

    @Test
    fun `a relay with fewer rooms per connection gets more WebSockets`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        val c = hub.open(ROOM_C)
        listOf(a, b, c).forEach { start(it) }
        runCurrent()
        val first = dialer.wires.receive()
        first.nextJoin(ROOM_A)
        first.nextJoin(ROOM_B)
        first.nextJoin(ROOM_C)
        first.text(joined(ROOM_A))
        first.text(joined(ROOM_B))
        first.text(err("too_many_rooms", ROOM_C))
        runCurrent()

        val second = dialer.wires.receive()
        second.nextJoin(ROOM_C)
        assertNotEquals(first.peer, second.peer)
        second.text(joined(ROOM_C))
        runCurrent()
        assertEquals(RelayState.Joined(second.peer, TICKET), c.client.state.value)

        // The first one is full.
        start(hub.open(ROOM_D))
        runCurrent()
        second.nextJoin(ROOM_D)
        assertTrue(first.fromClient.isEmpty)
    }

    @Test
    fun `two clients of one room use two WebSockets`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        start(hub.open(ROOM_A))
        start(hub.open(ROOM_A))
        runCurrent()
        val first = dialer.wires.receive()
        val second = dialer.wires.receive()
        first.nextJoin(ROOM_A)
        second.nextJoin(ROOM_A)
        assertNotEquals(first.peer, second.peer)
    }

    @Test
    fun `errors without a room reach every room`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A))
        wire.text(joined(ROOM_B))
        val aErrors = collect(a.client.errors)
        val bErrors = collect(b.client.errors)
        runCurrent()

        wire.text(err("rate_limited"))
        runCurrent()
        assertEquals(listOf<RelayError>(RelayError.RateLimited), aErrors)
        assertEquals(listOf<RelayError>(RelayError.RateLimited), bErrors)

        // The error the relay sent before closing wins over the close code.
        wire.text(err("unauthorized"))
        wire.close(code = 1008)
        runCurrent()
        assertEquals(RelayState.Disconnected(RelayError.Unauthorized), a.client.state.value)
        assertEquals(RelayState.Disconnected(RelayError.Unauthorized), b.client.state.value)
    }

    @Test
    fun `a stopped room does not hold up the others`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        val aJob = start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        val bMessages = collect(b.client.messages)
        runCurrent()

        // Nobody collects room A: its buffer fills and the reader waits.
        repeat(INBOUND_CAPACITY + 1) { wire.text(msg(ROOM_A, X, byteArrayOf(1))) }
        wire.text(msg(ROOM_B, Y, byteArrayOf(2)))
        runCurrent()
        assertEquals(emptyList(), bMessages)

        aJob.cancel()
        runCurrent()
        assertEquals(listOf(Y), bMessages.map { it.from })
    }

    @Test
    fun `the forward events of a room come in the order the relay sent them, each in its join`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        val events = collect(a.client.forwardEvents)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X, Y))
        wire.binary(ROOM_A, X, byteArrayOf(1))
        wire.text(presence(ROOM_A, X, "leave"))
        wire.text(err("rate_limited"))
        runCurrent()
        val first = assertIs<RelayState.Joined>(a.client.state.value)

        // The connection drops. The next one's join is refused once, then joins.
        wire.close(code = 1013)
        runCurrent()
        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        val next = dialer.wires.receive()
        next.nextJoin(ROOM_A)
        next.text(err("rate_limited", ROOM_A))
        runCurrent()
        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        next.nextJoin(ROOM_A)
        next.text(joined(ROOM_A, Y))
        next.binary(ROOM_A, Y, byteArrayOf(2))
        runCurrent()
        val second = assertIs<RelayState.Joined>(a.client.state.value)

        val joins = listOf(first, second)
        assertEquals(
            listOf(
                "none: Connecting",
                "#1: joined",
                "#1: peers ${listOf(X, Y).sorted()}",
                "#1: frame from $X, 1",
                "#1: peers [$Y]",
                "#1: error RateLimited",
                "none: Disconnected(error=SlowConsumer)",
                "none: Connecting",
                // A refused join is no join.
                "none: error RateLimited",
                "none: Disconnected(error=RateLimited)",
                "none: Connecting",
                "#2: joined",
                "#2: peers [$Y]",
                "#2: frame from $Y, 2",
            ),
            events.map { event -> describe(event, joins) },
        )
    }

    @Test
    fun `frames past the bound hold up the reader, and the other events of the room never wait`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        val aJob = start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        val bMessages = collect(b.client.messages)
        runCurrent()

        // Nobody collects room A yet: its frames fill the bound, and the reader waits.
        repeat(INBOUND_CAPACITY + 1) { i -> wire.binary(ROOM_A, X, byteArrayOf(i.toByte())) }
        wire.text(msg(ROOM_B, Y, byteArrayOf(2)))
        runCurrent()
        assertEquals(emptyList(), bMessages)

        // Room A stops: its leave goes in at once, behind its frames, and the frame that waited is dropped.
        aJob.cancel()
        runCurrent()
        assertEquals(listOf(Y), bMessages.map { it.from })
        val events = collect(a.client.forwardEvents)
        runCurrent()
        val frames = events.filterIsInstance<RelayForwardEvent.Forwarded>().map { it.frame.payload.single().toInt() }
        assertEquals(List(INBOUND_CAPACITY) { it }, frames)
        assertEquals(RelayState.Disconnected(null), assertIs<RelayForwardEvent.State>(events.last()).state)
    }

    @Test
    fun `a reader cancelled as a slot frees for its frame takes no slot with it`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val b = hub.open(ROOM_B)
        start(a)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        runCurrent()
        // Nobody collects room A yet: its frames take every slot, and the reader waits with one more.
        repeat(INBOUND_CAPACITY + 1) { i -> wire.binary(ROOM_A, X, byteArrayOf(i.toByte())) }
        runCurrent()

        // A frame is taken, which frees a slot for the reader. The connection ends before the
        // reader resumes, as when its writer fails.
        a.client.forwardEvents.first { it is RelayForwardEvent.Forwarded }
        assertNotNull(wire.session).cancel()
        runCurrent()
        // The rest of the old connection's frames are taken.
        val drain = backgroundScope.launch { a.client.forwardEvents.collect {} }
        runCurrent()
        drain.cancel()

        // The next connection queues as many frames as the first before its reader waits.
        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        val next = dialer.wires.receive()
        next.nextJoin(ROOM_A)
        next.nextJoin(ROOM_B)
        next.text(joined(ROOM_A, X))
        next.text(joined(ROOM_B, Y))
        val bMessages = collect(b.client.messages)
        runCurrent()
        repeat(INBOUND_CAPACITY) { i -> next.binary(ROOM_A, X, byteArrayOf(i.toByte())) }
        next.text(msg(ROOM_B, Y, byteArrayOf(2)))
        runCurrent()
        assertEquals(listOf(Y), bMessages.map { it.from }, "The reader that was cancelled kept a slot.")
    }

    /** [event] in a line, its join named by its place in [joins]. */
    private fun describe(event: RelayForwardEvent, joins: List<RelayState.Joined>): String {
        val join = event.joined?.let { joined -> "#" + (joins.indexOfFirst { it === joined } + 1) } ?: "none"
        val what = when (event) {
            is RelayForwardEvent.State -> if (event.joined != null) "joined" else "${event.state}"
            is RelayForwardEvent.Presence -> "peers ${event.peers.sorted()}"
            is RelayForwardEvent.Error -> "error ${event.error}"
            is RelayForwardEvent.Forwarded -> "frame from ${event.frame.from}, ${event.frame.payload.single()}"
        }
        return "$join: $what"
    }

    @Test
    fun `a room that comes back skips the answer to its old join`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        start(hub.open(ROOM_B))
        val aJob = start(hub.open(ROOM_A))
        runCurrent()
        val wire = dialer.wires.receive()
        val self = wire.peer
        wire.nextJoin(ROOM_B)
        wire.nextJoin(ROOM_A)
        aJob.cancel()
        runCurrent()
        assertEquals("leave", wire.next().field("t"))
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        wire.nextJoin(ROOM_A)

        // The relay answers the old join, the leave drops the frames of that seat, then
        // it answers the new join.
        wire.text(joined(ROOM_A, X))
        wire.text(msg(ROOM_A, X, byteArrayOf(1)))
        val messages = collect(a.client.messages)
        runCurrent()
        assertEquals(RelayState.Connecting, a.client.state.value)
        assertEquals(emptyList(), messages)

        wire.text(joined(ROOM_A, Y))
        runCurrent()
        assertEquals(RelayState.Joined(self, TICKET), a.client.state.value)
        assertEquals(setOf(Y), a.client.presence.value)
    }

    @Test
    fun `a new room does not wait out the backoff`() = runTest {
        val dialer = FakeDialer()
        dialer.refusals += RelayError.TooManyConnections
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        assertEquals(RelayState.Disconnected(RelayError.TooManyConnections), a.client.state.value)
        assertEquals(1, dialer.dials)

        start(hub.open(ROOM_B))
        runCurrent()
        assertEquals(2, dialer.dials)
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
    }

    @Test
    fun `a wake ends one wait between two dials, and the back-off goes on from there`() = runTest {
        val dialer = FakeDialer()
        repeat(6) { dialer.refusals += RelayError.TooManyConnections }
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val hold = hub.hold()
        start(a)
        backgroundScope.launch { hold.run() }
        runCurrent()
        // Four refused: the next wait takes about 8 s.
        while (dialer.dials < 4) {
            advanceTimeBy(100)
            runCurrent()
        }
        assertEquals(RelayHoldState.Disconnected(RelayError.TooManyConnections), hold.state.value)

        repeat(3) { hub.wake() }
        // Told at once: who asks for the relay next does not see the failure before the wake.
        assertEquals(RelayHoldState.Connecting, hold.state.value)
        assertEquals(RelayState.Connecting, a.client.state.value)
        runCurrent()
        assertEquals(5, dialer.dials)
        assertEquals(RelayHoldState.Disconnected(RelayError.TooManyConnections), hold.state.value)

        // The next wait is the fifth, about 16 s: not the first again, and not cut short too.
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals(5, dialer.dials)
        advanceTimeBy(8_000)
        runCurrent()
        assertEquals(6, dialer.dials)
    }

    @Test
    fun `a wake leaves a dial under way and an open connection alone, and opens none of its own`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> queueWelcome(peer) })
        val hub = hub(dialer)
        hub.wake()
        runCurrent()
        assertEquals(0, dialer.dials)

        // Open, and then dropped: the wake does not wait for the drop to dial.
        backgroundScope.launch { hub.hold().run() }
        runCurrent()
        val wire = dialer.wires.receive()
        hub.wake()
        wire.close(code = 1000)
        runCurrent()
        assertEquals(1, dialer.dials)

        // The same for a dial that fails after the wake.
        var dials = 0
        val answer = CompletableDeferred<Unit>()
        val slow = RelayHub(
            dialer = {
                dials += 1
                answer.await()
                RelayError.Network
            },
            scope = backgroundScope,
            nowMs = { testScheduler.currentTime },
        )
        val hold = slow.hold()
        backgroundScope.launch { hold.run() }
        runCurrent()
        slow.wake()
        answer.complete(Unit)
        runCurrent()
        assertEquals(RelayHoldState.Disconnected(RelayError.Network), hold.state.value)
        assertEquals(1, dials)
    }

    @Test
    fun `a hold keeps a WebSocket with no room, and learns its ticket and limits`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> queueWelcome(peer) })
        val hub = hub(dialer)
        val hold = hub.hold()
        assertEquals(RelayHoldState.Disconnected(null), hold.state.value)
        val holdJob = backgroundScope.launch { hold.run() }
        runCurrent()
        val wire = dialer.wires.receive()
        val limits = RelayLimits(
            mailbox = RelayMailboxLimits(),
            mailboxQueue = RelayMailboxQueueLimits(batch = RelayMailboxQueueBatchLimits()),
        )
        assertEquals(RelayHoldState.Open(wire.peer, ticketOf(wire.peer), limits), hold.state.value)
        // No room: nothing to join.
        assertTrue(wire.fromClient.tryReceive().isFailure)

        // The pings keep the connection, and its ticket, alive: well within five minutes.
        advanceTimeBy(RelayHub.PING_INTERVAL_MS + 1)
        assertEquals("ping", wire.next().field("t"))
        wire.text("""{"t":"pong"}""")
        runCurrent()

        // A room joins the held WebSocket, and leaves it open when it stops.
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A))
        runCurrent()
        assertEquals(RelayState.Joined(wire.peer, TICKET, limits), a.client.state.value)
        aJob.cancel()
        runCurrent()
        assertEquals("leave", wire.next().field("t"))
        assertFalse(wire.closed.isCompleted)
        assertEquals(1, dialer.dials)

        holdJob.cancel()
        runCurrent()
        assertTrue(wire.closed.isCompleted)
        assertEquals(RelayHoldState.Disconnected(null), hold.state.value)
    }

    @Test
    fun `a hold shares the WebSocket of the rooms, and keeps it after them`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A))
        runCurrent()

        val hold = hub.hold()
        val holdJob = backgroundScope.launch { hold.run() }
        runCurrent()
        // A relay that keeps no items names no ticket.
        assertEquals(RelayHoldState.Open(wire.peer, null, RelayLimits()), hold.state.value)
        aJob.cancel()
        runCurrent()
        assertFalse(wire.closed.isCompleted)
        assertEquals(1, dialer.dials)
        holdJob.cancel()
        runCurrent()
        assertTrue(wire.closed.isCompleted)
    }

    @Test
    fun `a hold runs once at a time`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> queueWelcome(peer) })
        val hub = hub(dialer)
        val hold = hub.hold()
        val first = backgroundScope.launch { hold.run() }
        runCurrent()
        val wire = dialer.wires.receive()
        assertFailsWith<IllegalStateException> { hold.run() }
        // The refused run took nothing from the first.
        assertIs<RelayHoldState.Open>(hold.state.value)
        assertFalse(wire.closed.isCompleted)
        first.cancel()
        runCurrent()
        assertTrue(wire.closed.isCompleted)
        // Once it ended, it may run again.
        val again = backgroundScope.launch { hold.run() }
        runCurrent()
        dialer.wires.receive()
        again.cancel()
    }

    @Test
    fun `a held connection that drops comes back with a new ticket`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> queueWelcome(peer) })
        val hub = hub(dialer)
        val hold = hub.hold()
        backgroundScope.launch { hold.run() }
        runCurrent()
        val wire = dialer.wires.receive()
        assertEquals(ticketOf(wire.peer), assertIs<RelayHoldState.Open>(hold.state.value).ticket)

        wire.close(code = 1000)
        runCurrent()
        assertEquals(RelayHoldState.Disconnected(RelayError.Timeout), hold.state.value)
        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        val next = dialer.wires.receive()
        assertNotEquals(wire.peer, next.peer)
        val open = assertIs<RelayHoldState.Open>(hold.state.value)
        assertEquals(next.peer, open.self)
        assertEquals(ticketOf(next.peer), open.ticket)
        assertNotEquals(ticketOf(wire.peer), open.ticket)
    }

    @Test
    fun `a pong on a held connection with no room ends the back-off of the failed ones before it`() = runTest {
        val dialer = FakeDialer(greeting = { peer -> queueWelcome(peer) })
        repeat(3) { dialer.refusals += RelayError.TooManyConnections }
        val hub = hub(dialer)
        val hold = hub.hold()
        backgroundScope.launch { hold.run() }
        runCurrent()
        // Three refused: the back-off grew to about 4 s, and the next would be about 8 s.
        while (dialer.dials < 4) {
            advanceTimeBy(100)
            runCurrent()
        }
        val wire = dialer.wires.receive()
        assertIs<RelayHoldState.Open>(hold.state.value)
        assertTrue(wire.fromClient.tryReceive().isFailure)

        // The relay answers a ping: the connection works.
        advanceTimeBy(RelayHub.PING_INTERVAL_MS + 1)
        assertEquals("ping", wire.next().field("t"))
        wire.text("""{"t":"pong"}""")
        runCurrent()

        // It drops: the next dial comes after the first back-off, not the fourth.
        wire.close(code = 1000)
        runCurrent()
        assertEquals(4, dialer.dials)
        advanceTimeBy(MAX_FIRST_BACKOFF_MS)
        runCurrent()
        assertEquals(5, dialer.dials)
    }

    @Test
    fun `a room's leave follows the frames queued before it, on a WebSocket that stays open for the others`() =
        runTest {
            val dialer = FakeDialer()
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            start(hub.open(ROOM_B))
            runCurrent()
            val wire = dialer.wires.receive()
            wire.nextJoin(ROOM_A)
            wire.nextJoin(ROOM_B)
            wire.text(joined(ROOM_A, X))
            wire.text(joined(ROOM_B, Y))
            runCurrent()

            // The relay drops a frame of a room the connection left: the leave goes last.
            repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            runCurrent()
            advanceTimeBy(PACE_WAIT_MS)
            runCurrent()
            val sent = wire.taken()
            assertEquals(PAST_BURST + 1, sent.size)
            sent.dropLast(1).forEachIndexed { i, frame ->
                val forward = RelayCodec.forward(ROOM_A, X, byteArrayOf(i.toByte()))
                assertContentEquals(forward, assertIs<Frame.Binary>(frame).readBytes())
            }
            val leave = sent.last().json()
            assertEquals("leave", leave.field("t"))
            assertEquals(ROOM_A, leave.field("room"))
            assertFalse(wire.closed.isCompleted)
        }

    @Test
    fun `a room that comes back while its leave waits joins right behind that leave, on the same WebSocket`() =
        runTest {
            // As a relay that allows one WebSocket an address, or a room of two peers: on another
            // WebSocket the old seat would make the room full.
            val dialer = FakeDialer(maxOpen = 1)
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            start(hub.open(ROOM_B))
            runCurrent()
            val wire = dialer.wires.receive()
            wire.nextJoin(ROOM_A)
            wire.nextJoin(ROOM_B)
            wire.text(joined(ROOM_A, X))
            wire.text(joined(ROOM_B, Y))
            runCurrent()
            repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            runCurrent()

            val again = hub.open(ROOM_A)
            start(again)
            runCurrent()
            assertEquals(1, dialer.dials, "Room A dialed a second WebSocket.")
            advanceTimeBy(PACE_WAIT_MS)
            runCurrent()
            val sent = wire.taken()
            assertEquals(PAST_BURST, sent.count { it is Frame.Binary })
            val texts = sent.filterIsInstance<Frame.Text>().map { it.json() }
            assertEquals(listOf("leave" to ROOM_A, "join" to ROOM_A), texts.map { it.field("t") to it.field("room") })
            assertIs<Frame.Text>(sent[sent.size - 2], "The join of room A did not follow its leave.")
            wire.text(joined(ROOM_A, X))
            runCurrent()
            assertIs<RelayState.Joined>(again.client.state.value)
        }

    @Test
    fun `a room that comes back behind its own leave joins the next connection when this one ends first`() =
        runTest {
            val dialer = FakeDialer(maxOpen = 1)
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            start(hub.open(ROOM_B))
            runCurrent()
            val first = dialer.wires.receive()
            first.nextJoin(ROOM_A)
            first.nextJoin(ROOM_B)
            first.text(joined(ROOM_A, X))
            first.text(joined(ROOM_B, Y))
            runCurrent()
            // The relay stops reading: the frames of A, and its leave, stay queued.
            first.reading = false
            repeat(3) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            val again = hub.open(ROOM_A)
            start(again)
            runCurrent()
            assertEquals(1, dialer.dials, "Room A dialed a second WebSocket.")

            // The connection drops before the leave is out: A joins the next one, with B.
            first.close(code = 1013)
            runCurrent()
            assertTrue(first.fromClient.isEmpty, "A frame reached the relay that stopped reading.")
            advanceTimeBy(MAX_FIRST_BACKOFF_MS)
            runCurrent()
            val next = dialer.wires.receive()
            val joins = listOf(next.next(), next.next()).map { it.field("t") to it.field("room") }
            assertEquals(setOf("join" to ROOM_A, "join" to ROOM_B), joins.toSet())
            next.text(joined(ROOM_A, X))
            runCurrent()
            assertEquals(RelayState.Joined(next.peer, TICKET), again.client.state.value)
        }

    @Test
    fun `a WebSocket that no room keeps writes what was queued on it, then closes`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        aJob.cancel()
        runCurrent()
        assertFalse(wire.closed.isCompleted, "The WebSocket closed with frames queued.")
        val drained = backgroundScope.async { hub.awaitDrained() }
        runCurrent()
        assertTrue(drained.isActive)

        advanceTimeBy(PACE_WAIT_MS)
        runCurrent()
        val sent = wire.taken()
        assertEquals(List(PAST_BURST) { "frame" } + listOf("leave", "close"), sent.map(::kind))
        assertTrue(wire.closed.isCompleted)
        assertTrue(drained.isCompleted)

        // The next room opens a new one.
        start(hub.open(ROOM_B))
        runCurrent()
        assertEquals(2, dialer.dials)
        dialer.wires.receive().nextJoin(ROOM_B)
    }

    @Test
    fun `a WebSocket whose relay stops reading still closes within the drain bound`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        wire.reading = false
        repeat(3) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        aJob.cancel()
        runCurrent()
        advanceTimeBy(RelayHub.DRAIN_TIMEOUT_MS - 1)
        runCurrent()
        assertFalse(wire.closed.isCompleted, "The WebSocket closed with frames queued.")
        advanceTimeBy(2)
        runCurrent()
        assertTrue(wire.closed.isCompleted)
    }

    @Test
    fun `cancelling the scope of the hub cuts a WebSocket that drains at once`() = runTest {
        val dialer = FakeDialer()
        // As a closed connector, or a locked vault, cancels it.
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        val hub = RelayHub(dialer = dialer, scope = scope, nowMs = { testScheduler.currentTime })
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        aJob.cancel()
        runCurrent()
        assertFalse(wire.closed.isCompleted, "The WebSocket closed with frames queued.")

        scope.cancel()
        runCurrent()
        assertTrue(wire.closed.isCompleted)
        assertTrue(wire.taken().count { it is Frame.Binary } < PAST_BURST)
    }

    @Test
    fun `cutting the drains closes a WebSocket that drains at once, and one that would drain later`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        wire.reading = false
        repeat(3) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        aJob.cancel()
        runCurrent()
        assertFalse(wire.closed.isCompleted, "The WebSocket closed with frames queued.")

        hub.cutDrains()
        runCurrent()
        assertTrue(wire.closed.isCompleted, "The WebSocket waited out its drain after the cut.")
        val b = hub.open(ROOM_B)
        val bJob = start(b)
        runCurrent()
        val next = dialer.wires.receive()
        next.nextJoin(ROOM_B)
        next.text(joined(ROOM_B, Y))
        runCurrent()
        next.reading = false
        b.client.forward(Y, byteArrayOf(1))
        bJob.cancel()
        runCurrent()
        assertTrue(next.closed.isCompleted, "A WebSocket that went idle after the cut drained.")
        val drained = backgroundScope.async { hub.awaitDrained() }
        runCurrent()
        assertTrue(drained.isCompleted)
    }

    @Test
    fun `cutting the drains lets the seat of a stopped room leave at once, on a WebSocket a hold keeps`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        val hold = hub.hold()
        backgroundScope.launch { hold.run() }
        runCurrent()
        // The writer holds the first frame of the room: the rest wait in the outbox.
        val gate = CompletableDeferred<Unit>()
        wire.gate = gate
        repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        aJob.cancel()
        runCurrent()

        hub.cutDrains()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        advanceTimeBy(PACE_WAIT_MS)
        runCurrent()
        assertEquals(listOf("frame", "leave"), wire.taken().map(::kind), "The seat flushed after the cut.")
        assertFalse(wire.closed.isCompleted)
        assertIs<RelayHoldState.Open>(hold.state.value)
    }

    @Test
    fun `a frame whose pace the writer works out as its WebSocket is cut does not go out`() = runTest {
        val dialer = FakeDialer()
        // As a closed connector, or a locked vault, cancels it.
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        var cutInPace = false
        val hub = RelayHub(
            dialer = dialer,
            scope = scope,
            nowMs = {
                // The cut lands as the writer works out the pace of its next frame, with a token
                // free, as from another thread: the pace does not wait, so it notices no cancel.
                if (cutInPace && Thread.currentThread().stackTrace.any { it.className.endsWith(".TokenBucket") }) {
                    cutInPace = false
                    scope.cancel()
                }
                testScheduler.currentTime
            },
        )
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        a.client.forward(X, byteArrayOf(1))
        aJob.cancel()
        cutInPace = true
        runCurrent()

        assertFalse(cutInPace, "The writer did not pace the frame.")
        assertTrue(wire.closed.isCompleted)
        assertEquals(emptyList(), wire.taken().map(::kind), "A frame went out after its WebSocket was cut.")
    }

    @Test
    fun `a responder whose accept waits behind a full outbox gives up at its deadline`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        val connectMs = 1_000L
        val transport = RelayForwardTransport(a.client, { X }, Random(1)::nextBytes, connectTimeoutMs = connectMs)
        backgroundScope.launch { transport.run() }
        runCurrent()
        val credit = checkNotNull(a.client.forwardCredit)

        // The writer holds a frame, and the outbox behind it is full. Then X opens a stream.
        wire.gate = CompletableDeferred()
        repeat(OUTBOX_CAPACITY + 1) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        val started = testScheduler.currentTime
        val answering = backgroundScope.async { runCatching { transport.connect("device-x", ConnectRole.RESPONDER) } }
        // `OPEN` of the stream 7…7, with a credit of one.
        wire.binary(ROOM_A, X, byteArrayOf(1) + ByteArray(8) { 7 } + byteArrayOf(0, 0, 0, 1))
        runCurrent()

        val answer = withTimeoutOrNull(2 * connectMs) { answering.await() }
        assertNotNull(answer, "The responder waited for good for room in the outbox.")
        assertTrue(answer.isFailure, "The responder took a stream whose accept never left: $answer")
        val took = testScheduler.currentTime - started
        assertTrue(took <= connectMs, "The responder took $took ms of $connectMs.")
        assertEquals(credit.total, credit.free, "The responder that gave up kept its stream's credit.")
    }

    @Test
    fun `a leave waits for the frames of its room, though sends queued behind them were cancelled`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        val b = hub.open(ROOM_B)
        start(b)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        runCurrent()

        // The writer holds the first frame of A; the rest of A fills the outbox.
        val gate = CompletableDeferred<Unit>()
        wire.gate = gate
        repeat(OUTBOX_CAPACITY + 1) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        aJob.cancel()
        runCurrent()
        // More sends than the outbox holds wait for room behind A's frames, and give up.
        val blocked = List(OUTBOX_CAPACITY + 1) { backgroundScope.launch { b.client.forward(Y, byteArrayOf(-1)) } }
        runCurrent()
        blocked.forEach { it.cancel() }
        runCurrent()

        gate.complete(Unit)
        advanceTimeBy(PACE_WAIT_MS)
        runCurrent()
        val sent = wire.taken()
        assertEquals(OUTBOX_CAPACITY + 2, sent.size, "Not every frame of A, then its leave.")
        sent.dropLast(1).forEachIndexed { i, frame ->
            val forward = RelayCodec.forward(ROOM_A, X, byteArrayOf(i.toByte()))
            assertContentEquals(forward, assertIs<Frame.Binary>(frame).readBytes(), "Frame $i")
        }
        val leave = sent.last().json()
        assertEquals("leave" to ROOM_A, leave.field("t") to leave.field("room"))
    }

    @Test
    fun `a WebSocket that no room keeps closes once its library wrote what was queued, its close last`() = runTest {
        // A library whose send only queues the frame: its own writer sends it later.
        val dialer = FakeDialer(lagMs = WIRE_LAG_MS)
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        advanceTimeBy(WIRE_LAG_MS * 2)
        runCurrent()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        repeat(FEW) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        runCurrent()
        // The hub wrote them all: they wait in the library.
        assertTrue(wire.taken().isEmpty())
        aJob.cancel()
        runCurrent()

        advanceTimeBy(WIRE_LAG_MS * (FEW + 2))
        runCurrent()
        val sent = wire.taken()
        assertEquals(FEW, sent.count { it is Frame.Binary }, "The library lost the tail.")
        assertIs<Frame.Close>(sent.last(), "The WebSocket did not end with its close.")
        assertTrue(wire.closed.isCompleted)
    }

    @Test
    fun `a sender that waits for room in the outbox returns once the connection drops while it drains`() = runTest {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.text(joined(ROOM_A, X))
        runCurrent()
        wire.gate = CompletableDeferred()
        repeat(OUTBOX_CAPACITY + 1) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
        // Outside the job of the room, as a transport of its own scope.
        val sender = backgroundScope.async { runCatching { a.client.forward(X, byteArrayOf(-1)) } }
        runCurrent()
        assertTrue(sender.isActive)
        aJob.cancel()
        runCurrent()
        assertFalse(wire.closed.isCompleted, "The WebSocket closed with frames queued.")
        assertTrue(sender.isActive)

        wire.close(code = 1013)
        runCurrent()
        assertTrue(wire.closed.isCompleted)
        assertTrue(sender.isCompleted, "The sender still waits for room.")
        val e = assertIs<RelayException>(sender.await().exceptionOrNull())
        assertEquals(RelayError.NotConnected, e.error)
    }

    @Test
    fun `a room or a hold opened while the last room's seat flushes takes its WebSocket, which stays open`() =
        runTest {
            val rooms = tightAddress()
            val dialer = FakeDialer(maxOpen = 1, rooms = rooms)
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            runCurrent()
            val wire = dialer.wires.receive()
            assertIs<RelayState.Joined>(a.client.state.value)
            repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            runCurrent()
            val drained = backgroundScope.async { hub.awaitDrained() }

            val c = hub.open(ROOM_C)
            start(c)
            val hold = hub.hold()
            backgroundScope.launch { hold.run() }
            runCurrent()
            assertEquals(1, dialer.dials, "A WebSocket was dialed beside the one whose seat flushes.")
            assertEquals(wire.peer, assertIs<RelayHoldState.Open>(hold.state.value).self)
            assertTrue(drained.isActive)

            // The join of C waits its turn at the send rate, among the frames of A.
            advanceTimeBy(RelayHub.DRAIN_TIMEOUT_MS * 2)
            runCurrent()
            assertEquals(RelayState.Joined(wire.peer, TICKET), c.client.state.value)
            val sent = wire.taken()
            assertEquals(PAST_BURST, sent.count { it is Frame.Binary })
            val texts = sent.filterIsInstance<Frame.Text>().map { it.json() }
            val joinsAndLeaves = listOf("join" to ROOM_A, "join" to ROOM_C, "leave" to ROOM_A)
            assertEquals(joinsAndLeaves, texts.map { it.field("t") to it.field("room") })
            assertEquals("leave", kind(sent.last()))
            assertTrue(drained.isCompleted)
            assertFalse(wire.closed.isCompleted, "The WebSocket of C and the hold closed.")
            assertEquals(1 to 0, dialer.dials to dialer.tooMany)
            assertEquals(emptyList(), rooms.refused)
        }

    @Test
    fun `a WebSocket that ends at its own close while its library still cleans up is cut at the drain bound`() =
        runTest {
            // As on Darwin: the session ends once its close is queued, the engine's cleanup waits on.
            val dialer = FakeDialer(stallsCleanup = true)
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            runCurrent()
            val first = dialer.wires.receive()
            first.nextJoin(ROOM_A)
            first.text(joined(ROOM_A, X))
            runCurrent()
            aJob.cancel()
            runCurrent()
            assertEquals(listOf("leave", "close"), first.taken().map(::kind))
            val drained = backgroundScope.async { hub.awaitDrained() }
            // A room opened during that close dials a new WebSocket, as with no drain.
            start(hub.open(ROOM_C))
            runCurrent()
            assertEquals(2, dialer.dials)
            dialer.wires.receive().nextJoin(ROOM_C)

            advanceTimeBy(RelayHub.DRAIN_TIMEOUT_MS - 1)
            runCurrent()
            assertTrue(drained.isActive)
            assertFalse(dialer.cleanupCut.isCompleted)
            advanceTimeBy(2)
            runCurrent()
            assertTrue(dialer.cleanupCut.isCompleted, "The cleanup still waits.")
            assertTrue(drained.isCompleted)
        }

    @Test
    fun `a WebSocket the relay drops while its last seat flushes takes no new room, and the drain waits for it`() =
        runTest {
            // As on Darwin: the session ends, the engine's cleanup waits on.
            val dialer = FakeDialer(stallsCleanup = true)
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            runCurrent()
            val first = dialer.wires.receive()
            first.nextJoin(ROOM_A)
            first.text(joined(ROOM_A, X))
            runCurrent()
            // The writer is held: A's tail, and the barrier behind it, wait.
            first.gate = CompletableDeferred()
            repeat(FEW) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            runCurrent()
            // The relay drops the WebSocket before the writer reached A's barrier.
            first.close(code = 1013)
            runCurrent()
            val drained = backgroundScope.async { hub.awaitDrained() }
            runCurrent()
            assertTrue(drained.isActive, "The drain returned while the dropped WebSocket still cleans up.")

            // A room opened now dials a WebSocket of its own.
            val b = hub.open(ROOM_B)
            start(b)
            runCurrent()
            assertEquals(2, dialer.dials, "A room took the WebSocket the relay dropped.")
            val second = dialer.wires.receive()
            second.nextJoin(ROOM_B)
            second.text(joined(ROOM_B, Y))
            runCurrent()
            assertEquals(RelayState.Joined(second.peer, TICKET), b.client.state.value)

            // The bound that started as A stopped cuts the cleanup.
            advanceTimeBy(RelayHub.DRAIN_TIMEOUT_MS - 1)
            runCurrent()
            assertTrue(drained.isActive)
            assertFalse(dialer.cleanupCut.isCompleted)
            advanceTimeBy(2)
            runCurrent()
            assertTrue(dialer.cleanupCut.isCompleted, "The cleanup still waits.")
            assertTrue(drained.isCompleted)
            assertFalse(second.closed.isCompleted, "The WebSocket of B closed.")
        }

    @Test
    fun `a room that leaves and comes back writes its queued frames before its leave, while the leave waits`() =
        runTest {
            val sent = leaveAndReturn(releaseMs = RelayHub.DRAIN_TIMEOUT_MS / 2)
            assertEquals(listOf("frame 1", "frame 2", "leave A", "join A"), sent)
        }

    @Test
    fun `a room that leaves and comes back drops the frames its leave gave up on, not after its join`() = runTest {
        val sent = leaveAndReturn(releaseMs = RelayHub.DRAIN_TIMEOUT_MS + 100)
        // The first frame was on its way; the relay would drop the second, of a room left.
        assertEquals(listOf("frame 1", "leave A", "join A"), sent)
    }

    @Test
    fun `a room opened while another room's seat flushes joins its WebSocket at once, if it has a free seat`() =
        runTest {
            val dialer = FakeDialer()
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            start(hub.open(ROOM_B))
            runCurrent()
            val wire = dialer.wires.receive()
            wire.nextJoin(ROOM_A)
            wire.nextJoin(ROOM_B)
            wire.text(joined(ROOM_A, X))
            wire.text(joined(ROOM_B, Y))
            runCurrent()
            repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            val c = hub.open(ROOM_C)
            start(c)
            runCurrent()

            // C's join does not wait for A's leave: the WebSocket has seats to spare.
            advanceTimeBy(PACE_WAIT_MS)
            runCurrent()
            val texts = wire.taken().filterIsInstance<Frame.Text>().map { it.json() }
            assertEquals(listOf("join" to ROOM_C, "leave" to ROOM_A), texts.map { it.field("t") to it.field("room") })
            wire.text(joined(ROOM_C, Z))
            runCurrent()
            assertEquals(RelayState.Joined(wire.peer, TICKET), c.client.state.value)
            assertEquals(1, dialer.dials)
        }

    @Test
    fun `a room that comes back while its seat flushes joins right after its own leave, never twice at the relay`() =
        runTest {
            val rooms = tightAddress()
            val dialer = FakeDialer(maxOpen = 1, rooms = rooms)
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            runCurrent()
            val wire = dialer.wires.receive()
            assertIs<RelayState.Joined>(a.client.state.value)
            repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            // The last room of the WebSocket: it comes back before its seat flushed.
            val again = hub.open(ROOM_A)
            start(again)
            runCurrent()
            assertEquals(RelayState.Connecting, again.client.state.value)

            advanceTimeBy(PACE_WAIT_MS)
            runCurrent()
            val sent = wire.taken().map(::kind)
            assertEquals(listOf("join") + List(PAST_BURST) { "frame" } + listOf("leave", "join"), sent)
            assertEquals(emptyList(), rooms.twice, "The relay saw this device twice in the room.")
            assertEquals(RelayState.Joined(wire.peer, TICKET), again.client.state.value)
            assertFalse(wire.closed.isCompleted)
            assertEquals(1 to 0, dialer.dials to dialer.tooMany)
        }

    @Test
    fun `a seat that flushes counts against the rooms of its WebSocket, so no more joins go to it than it allows`() =
        runTest {
            val rooms = AddressRooms(perAddress = RelayHub.MAX_ROOMS_PER_SOCKET, perConnection = 2)
            val dialer = FakeDialer(
                greeting = { peer -> welcome(peer, limits = """{"roomsPerConnection":2}""") },
                rooms = rooms,
            )
            val hub = hub(dialer)
            val a = hub.open(ROOM_A)
            val aJob = start(a)
            start(hub.open(ROOM_B))
            runCurrent()
            val first = dialer.wires.receive()
            repeat(PAST_BURST) { i -> a.client.forward(X, byteArrayOf(i.toByte())) }
            aJob.cancel()
            val c = hub.open(ROOM_C)
            start(c)
            runCurrent()

            // A still holds its seat: C goes to a second WebSocket.
            assertEquals(2, dialer.dials)
            val second = dialer.wires.receive()
            val limits = RelayLimits(roomsPerConnection = 2)
            assertEquals(RelayState.Joined(second.peer, TICKET, limits), c.client.state.value)
            advanceTimeBy(PACE_WAIT_MS)
            runCurrent()
            val texts = first.taken().filterIsInstance<Frame.Text>().map { it.json() }
            val joinsAndLeaves = listOf("join" to ROOM_A, "join" to ROOM_B, "leave" to ROOM_A)
            assertEquals(joinsAndLeaves, texts.map { it.field("t") to it.field("room") })

            // Once A's leave is out, its seat is free again.
            start(hub.open(ROOM_D))
            runCurrent()
            first.nextJoin(ROOM_D)
            assertEquals(emptyList(), rooms.refused)
            assertEquals(2, dialer.dials)
        }

    /**
     * Holds the writer on the first of two frames of room A, beside room B, removes A and opens it
     * again, then releases the writer after [releaseMs]: returns what the relay got from then on.
     */
    private suspend fun TestScope.leaveAndReturn(releaseMs: Long): List<String> {
        val dialer = FakeDialer()
        val hub = hub(dialer)
        val a = hub.open(ROOM_A)
        val aJob = start(a)
        start(hub.open(ROOM_B))
        runCurrent()
        val wire = dialer.wires.receive()
        wire.nextJoin(ROOM_A)
        wire.nextJoin(ROOM_B)
        wire.text(joined(ROOM_A, X))
        wire.text(joined(ROOM_B, Y))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        wire.gate = gate
        a.client.forward(X, byteArrayOf(1))
        a.client.forward(X, byteArrayOf(2))
        runCurrent()
        aJob.cancel()
        start(hub.open(ROOM_A))
        runCurrent()

        advanceTimeBy(releaseMs)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        return wire.taken().map { frame ->
            when (frame) {
                is Frame.Binary -> "frame ${RelayCodec.decodeBinary(frame.readBytes())?.payload?.single()}"
                else -> frame.json().let { "${it.field("t")} ${if (it.field("room") == ROOM_A) "A" else "?"}" }
            }
        }
    }

    /** What [frame] is: a forwarded frame, a close, or the type of a text frame. */
    private fun kind(frame: Frame): String = when (frame) {
        is Frame.Binary -> "frame"
        is Frame.Close -> "close"
        else -> frame.json().field("t")
    }

    /** As `server/relay` with `RELAY_MAX_CONNS_PER_IP=1`: two rooms an address, 16 a WebSocket. */
    private fun tightAddress() = AddressRooms(perAddress = 2, perConnection = RelayHub.MAX_ROOMS_PER_SOCKET)

    private fun TestScope.hub(dialer: FakeDialer): RelayHub = RelayHub(
        dialer = dialer,
        scope = backgroundScope,
        nowMs = { testScheduler.currentTime },
    )

    private fun TestScope.start(connection: KeyguardRelayConnection): Job =
        backgroundScope.launch { connection.run() }

    private fun <T> TestScope.collect(flow: Flow<T>): List<T> {
        val values = mutableListOf<T>()
        backgroundScope.launch { flow.collect { values += it } }
        return values
    }

    private suspend fun assertNotConnected(block: suspend () -> Unit) {
        val e = assertFailsWith<RelayException> { block() }
        assertEquals(RelayError.NotConnected, e.error)
    }

    /**
     * The relay side of a WebSocket, whose connection the relay named [peer]. The relay answers
     * a close with its own. With [lagMs], a frame reaches the relay that long after the one
     * before it, as through a library whose `send` queues it for a writer of its own: [carry]
     * moves them, and what it has not moved yet is lost once it stops.
     */
    private class FakeWire(
        val peer: String,
        private val lagMs: Long = 0L,
        /** Answers the joins, where set; else the test does. */
        private val rooms: AddressRooms? = null,
    ) : RelayWire {
        val toClient = Channel<Frame>(Channel.UNLIMITED)
        val fromClient = Channel<Frame>(Channel.UNLIMITED)
        val closed = CompletableDeferred<Unit>()

        /** `false` for a relay that stops reading: a send never returns. */
        var reading = true

        /** While set and not complete, a send waits for it: the writer is held. */
        var gate: CompletableDeferred<Unit>? = null

        /** The scope of the session on this WebSocket; cancelling it ends the connection, as a failed writer does. */
        var session: Job? = null

        /** What the client sent and the relay did not get yet, see [lagMs]. */
        private val network = Channel<Frame>(Channel.UNLIMITED)

        private var reason: CloseReason? = null

        override val incoming: ReceiveChannel<Frame> get() = toClient

        override suspend fun send(frame: Frame) {
            gate?.await()
            if (!reading) awaitCancellation()
            if (lagMs > 0L) network.send(frame) else arrive(frame)
        }

        /** Moves what the client sent to the relay, [lagMs] apart, until cancelled. */
        suspend fun carry() {
            for (frame in network) {
                delay(lagMs)
                arrive(frame)
            }
        }

        private fun arrive(frame: Frame) {
            fromClient.trySend(frame)
            rooms?.arrive(this, frame)
            if (frame is Frame.Close) close(code = CloseReason.Codes.NORMAL.code)
        }

        /** Takes every frame the client sent so far, in order. */
        fun taken(): List<Frame> = buildList {
            while (true) add(fromClient.tryReceive().getOrNull() ?: break)
        }

        override suspend fun closeReason(): CloseReason? = reason

        fun text(text: String) {
            toClient.trySend(Frame.Text(text))
        }

        /** A frame the relay forwards from [from] in [room]. */
        fun binary(room: String, from: String, payload: ByteArray) {
            toClient.trySend(Frame.Binary(true, RelayCodec.forward(room, from, payload)))
        }

        fun close(code: Short) {
            reason = CloseReason(code, "")
            toClient.close()
        }

        /** The next text frame the client sent. */
        fun next(): JsonObject {
            val frame = assertIs<Frame.Text>(fromClient.tryReceive().getOrThrow())
            return Json.parseToJsonElement(frame.readText()).jsonObject
        }

        /** Takes the join of [room]. */
        fun nextJoin(room: String): JsonObject {
            val join = next()
            assertEquals("join", join.field("t"))
            assertEquals(room, join.field("room"))
            return join
        }
    }

    /**
     * Opens a [FakeWire] per dial, under a new peer id, on which the relay first sends what
     * [greeting] returns for that id, if anything; or refuses it with the next of [refusals].
     */
    private class FakeDialer(
        private val greeting: (peer: String) -> String? = { peer -> welcome(peer) },
        /** The WebSockets the relay lets this address hold at once; it refuses one more as too many. */
        private val maxOpen: Int = Int.MAX_VALUE,
        /** See [FakeWire]. */
        private val lagMs: Long = 0L,
        /** See [FakeWire]. */
        private val rooms: AddressRooms? = null,
        /**
         * Whether the library's cleanup waits on once the session returned, until cancelled, as
         * an engine whose socket still sends may: the WebSocket stays open meanwhile.
         */
        private val stallsCleanup: Boolean = false,
    ) : RelayDialer {
        val wires = Channel<FakeWire>(Channel.UNLIMITED)
        val refusals = ArrayDeque<RelayError>()
        var dials = 0

        /** The dials refused because the address held as many WebSockets as it may. */
        var tooMany = 0
            private set

        /** Completes once a cleanup that waited on was cancelled. */
        val cleanupCut = CompletableDeferred<Unit>()

        /** The WebSockets open now. */
        var open = 0
            private set

        override suspend fun dial(session: suspend (RelayWire) -> RelayError?): RelayError? {
            dials += 1
            val refusal = refusals.removeFirstOrNull()
                // HTTP 429, as `server/relay` answers past the connections of an address.
                ?: RelayError.TooManyConnections.takeIf { open >= maxOpen }?.also { tooMany += 1 }
            if (refusal != null) return refusal
            val wire = FakeWire(peer = (0x10 + dials).toString(16).repeat(16), lagMs = lagMs, rooms = rooms)
            greeting(wire.peer)?.let(wire::text)
            wires.send(wire)
            open += 1
            return coroutineScope {
                wire.session = coroutineContext.job
                val carrier = if (lagMs > 0L) launch { wire.carry() } else null
                try {
                    session(wire).also { if (stallsCleanup) stall() }
                } finally {
                    carrier?.cancel()
                    rooms?.closed(wire)
                    open -= 1
                    wire.closed.complete(Unit)
                }
            }
        }

        private suspend fun stall() {
            try {
                awaitCancellation()
            } finally {
                cleanupCut.complete(Unit)
            }
        }
    }

    /**
     * The room limits `server/relay` keeps for one client address: [perAddress] rooms in all, a
     * room counted once however many WebSockets are in it, and [perConnection] on each WebSocket.
     * It answers every join as the relay does, and counts a room until its leave, or until its
     * WebSocket closes. Its refusals are kept in [refused].
     */
    private class AddressRooms(
        private val perAddress: Int,
        private val perConnection: Int,
    ) {
        private val seats = mutableMapOf<FakeWire, MutableSet<String>>()

        /** Each refused join, as its error code and room. */
        val refused = mutableListOf<Pair<String, String>>()

        /** Each room joined while this address was in it already, on any WebSocket. */
        val twice = mutableListOf<String>()

        fun arrive(
            wire: FakeWire,
            frame: Frame,
        ) {
            val json = (frame as? Frame.Text)?.json() ?: return
            val room = json["room"]?.jsonPrimitive?.content ?: return
            val own = seats.getOrPut(wire) { mutableSetOf() }
            when (json.field("t")) {
                "join" -> {
                    val all = seats.values.flatten().toSet()
                    if (room in all) twice += room
                    val refusal = when {
                        own.size >= perConnection -> "too_many_rooms"
                        room !in all && all.size >= perAddress -> "rate_limited"
                        else -> null
                    }
                    if (refusal == null) {
                        own += room
                        wire.text(joined(room))
                    } else {
                        refused += refusal to room
                        wire.text(err(refusal, room))
                    }
                }

                "leave" -> own -= room
            }
        }

        fun closed(wire: FakeWire) {
            seats -= wire
        }
    }

    private companion object {
        val ROOM_A = room(0xa)
        val ROOM_B = room(0xb)
        val ROOM_C = room(0xc)
        val ROOM_D = room(0xd)

        val X = "7a".repeat(16)
        val Y = "7b".repeat(16)
        val Z = "7c".repeat(16)
        val W = "7d".repeat(16)

        val TICKET = "e1".repeat(16)

        const val INBOUND_CAPACITY = 64

        /** More frames than the burst of the default pace, 20: the rest wait in the outbox. */
        const val PAST_BURST = 25

        /** Ample time for [PAST_BURST] frames at the default pace of 40 a second. */
        const val PACE_WAIT_MS = 1_000L

        /** The frames of one connection that wait for the writer at most. */
        const val OUTBOX_CAPACITY = 32

        /** A few frames, well within the burst of the pace. */
        const val FEW = 5

        /** How long the tail of a room takes to leave, well within the drain bound. */
        const val SLOW_TAIL_MS = 1_500L

        /** How long after the one before a frame reaches the relay, see [FakeWire]. */
        const val WIRE_LAG_MS = 50L

        /** The first backoff: 1 s with a 20 % jitter. */
        const val MAX_FIRST_BACKOFF_MS = 1_201L

        fun room(i: Int): String = (0x40 + i).toString(16).repeat(32)

        fun welcome(
            peer: String,
            version: Int = 1,
            features: String = """["room-forward","future"]""",
            limits: String = "{}",
        ): String = """{"t":"welcome","v":$version,"peer":"$peer","features":$features,"limits":$limits}"""

        /** The ticket the relay of [queueWelcome] draws for the connection [peer]. */
        fun ticketOf(peer: String): String = peer.reversed()

        /** The welcome of a relay that keeps items and queue slots, with the connection's ticket. */
        fun queueWelcome(peer: String): String =
            """{"t":"welcome","v":1,"peer":"$peer","ticket":"${ticketOf(peer)}",""" +
                """"features":["room-forward","mailbox","mailbox-queue"],"limits":{}}"""

        fun joined(room: String, vararg peers: String): String {
            val list = peers.joinToString(",") { "\"$it\"" }
            return """{"t":"joined","room":"$room","peers":[$list],"ticket":"$TICKET"}"""
        }

        fun presence(room: String, peer: String, state: String): String =
            """{"t":"presence","room":"$room","peer":"$peer","state":"$state"}"""

        fun msg(room: String, from: String, data: ByteArray): String =
            """{"t":"msg","room":"$room","from":"$from","data":"${Base64.Default.encode(data)}"}"""

        fun err(code: String, room: String? = null): String =
            if (room == null) """{"t":"err","code":"$code"}""" else """{"t":"err","code":"$code","room":"$room"}"""

        fun JsonObject.field(name: String): String = getValue(name).jsonPrimitive.content

        fun Frame.json(): JsonObject = Json.parseToJsonElement(assertIs<Frame.Text>(this).readText()).jsonObject
    }
}
