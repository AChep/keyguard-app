package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalForInheritanceCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("TooManyFunctions", "LargeClass") // One test per stream behavior and the helpers that connect them.
class RelayForwardTransportTest {
    private class Side(
        val client: TestRelayClient,
        val transport: RelayForwardTransport,
    )

    @Test
    fun `a stream carries ordered messages both ways`() = runTest {
        withPair { a, b ->
            val initiator = async { a.transport.connect("device-b", ConnectRole.INITIATOR) }
            // B starts listening once A's first open is too old to take: only a repeated one is fresh.
            delay(2 * RelayForwardTransport.OPEN_RESEND_MS + 500L)
            val sb = withTimeout(TIMEOUT) { b.transport.connect("device-a", ConnectRole.RESPONDER) }
            val sa = withTimeout(TIMEOUT) { initiator.await() }

            val forward = List(MESSAGES) { i -> message(i, 1 + i * 600) }
            val backward = List(MESSAGES) { i -> message(500 + i, RelayForwardTransport.MAX_MESSAGE_SIZE - i) }
            launch { forward.forEach { sa.write(it) } }
            launch { backward.forEach { sb.write(it) } }
            forward.forEach { assertContentEquals(it, withTimeout(TIMEOUT) { sb.read() }) }
            backward.forEach { assertContentEquals(it, withTimeout(TIMEOUT) { sa.read() }) }

            sa.close()
            assertNull(withTimeout(TIMEOUT) { sb.read() })
            assertFailsWith<TransportException> { sa.write(byteArrayOf(1)) }
        }
    }

    @Test
    fun `a busy reader's window grows to the most a stream may hold, and a writer that far ahead waits`() = runTest {
        withPair { a, b ->
            val (sa, sb) = connect(a, b)
            val credit = checkNotNull(b.client.forwardCredit)
            // A writes and B reads at once: B's window grows with each message, up to the most.
            var least = credit.free
            repeat(2 * RelayForwardTransport.MAX_WINDOW) { i ->
                withTimeout(TIMEOUT) { sa.write(message(i, 10)) }
                assertContentEquals(message(i, 10), withTimeout(TIMEOUT) { sb.read() })
                least = minOf(least, credit.free)
            }
            assertEquals(credit.total - RelayForwardTransport.MAX_WINDOW, least)

            // B stops reading: A writes as far as its credit goes, more than half a window.
            var ahead = 0
            while (withTimeoutOrNull(QUIET_MS) { sa.write(message(ahead, 10)) } != null) ahead += 1
            assertTrue(ahead in RelayForwardTransport.MAX_WINDOW / 2 + 1..RelayForwardTransport.MAX_WINDOW, "$ahead")
            val blocked = async { sa.write(message(ahead, 10)) }
            delay(QUIET_MS)
            assertFalse(blocked.isCompleted)

            // Reading returns credit.
            repeat(ahead) { i -> assertContentEquals(message(i, 10), withTimeout(TIMEOUT) { sb.read() }) }
            withTimeout(TIMEOUT) { blocked.await() }
            assertContentEquals(message(ahead, 10), withTimeout(TIMEOUT) { sb.read() })
        }
    }

    @Test
    fun `a stream that reads only now and then comes to hold one credit`() = runTest {
        withPair { a, b ->
            val (sa, sb) = connect(a, b)
            val credit = checkNotNull(b.client.forwardCredit)
            repeat(3) { i ->
                // Longer than a busy reader's pause, as between the heartbeats of a session.
                if (i > 0) delay(IDLE_READ_GAP_MS)
                withTimeout(TIMEOUT) { sa.write(message(i, 10)) }
                assertContentEquals(message(i, 10), withTimeout(TIMEOUT) { sb.read() })
            }
            assertEquals(credit.total - 1, credit.free)
        }
    }

    @Test
    fun `a second stream can send while the first holds its credit idle`() = runTest {
        val relay = TestRelay(limits = RelayLimits(queuedBytes = 1024L * 1024L))
        withHub(relay = relay) { a, b, _ ->
            assertEquals(23, a.client.forwardCredit?.total)
            val (_, first) = connect(a, b)
            withTimeout(TIMEOUT) { first.write(message(1, 10)) }
            // The first stream stays open and unread.
            val (reader, writer) = connect(a, b)
            withTimeout(TIMEOUT) { writer.write(message(2, 10)) }
            assertContentEquals(message(2, 10), withTimeout(TIMEOUT) { reader.read() })
        }
    }

    @Test
    fun `the streams of a connection never hold more credit than its queue allows`() = runTest {
        // 16 queued frames: 12 for the streams, 4 for the other frames.
        val relay = TestRelay(limits = RelayLimits(queuedFrames = 16))
        withHub(relay = relay) { a, b, _ ->
            val credit = checkNotNull(a.client.forwardCredit)
            assertEquals(12, credit.total)
            val streams = List(4) { connect(a, b) }
            // Each stream is busy for a while first, so its window grows.
            streams.forEach { (sa, sb) ->
                repeat(2 * RelayForwardTransport.MAX_WINDOW) { i ->
                    launch { sb.write(message(i, 10)) }
                    assertContentEquals(message(i, 10), withTimeout(TIMEOUT) { sa.read() })
                }
            }
            // B writes to A on every stream; A does not read yet.
            val written = streams.map { (sa, sb) ->
                var count = 0
                while (withTimeoutOrNull(QUIET_MS) { sb.write(message(count, 10)) } != null) count += 1
                sa to count
            }
            val counts = written.map { it.second }
            assertTrue(counts.sum() <= credit.total, "$counts")
            assertTrue(counts.all { it >= 1 }, "$counts")
            assertEquals(0, relay.slowConsumers.get())

            // As A reads, each stream can use another window.
            for ((reader, count) in written) {
                repeat(count) { assertContentEquals(message(it, 10), withTimeout(TIMEOUT) { reader.read() }) }
            }
            for ((other, theirs) in streams) {
                launch { repeat(3) { i -> theirs.write(message(100 + i, 10)) } }
                repeat(3) { i -> assertContentEquals(message(100 + i, 10), withTimeout(TIMEOUT) { other.read() }) }
            }
            val (sa, sb) = streams.first()
            sa.close()
            sb.close()
        }
    }

    @Test
    fun `a responder never takes the open of an attempt the initiator gave up`() = runTest {
        withPair(connectTimeoutMs = 1_000L) { a, b ->
            assertFailsWith<TransportException> { a.transport.connect("device-b", ConnectRole.INITIATOR) }
            // The close follows the open. Then, well within the freshness of the open, the
            // responder finds none: the close withdrew it.
            delay(QUIET_MS)
            assertFailsWith<TransportException> { b.transport.connect("device-a", ConnectRole.RESPONDER) }
        }
    }

    @Test
    @OptIn(InternalForInheritanceCoroutinesApi::class) // Hold one event of the client, without a production hook.
    fun `a stream accepted before the transport sees its own join stays open`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        // The transport sees the join of its client only once this completes: its events
        // come in no fixed order.
        val joinSeen = CompletableDeferred<Unit>()
        val client = object : RelayClient by inner {
            override val state: StateFlow<RelayState> = object : StateFlow<RelayState> by inner.state {
                override suspend fun collect(collector: FlowCollector<RelayState>): Nothing =
                    inner.state.collect { state ->
                        if (state is RelayState.Joined) joinSeen.await()
                        collector.emit(state)
                    }
            }
        }
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        backgroundScope.launch { transport.run() }
        runCurrent()
        room.enter(inner)
        val id = ByteArray(STREAM_ID_BYTES) { 7 }
        raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
        runCurrent()
        val stream = transport.connect("device-b", ConnectRole.RESPONDER)

        joinSeen.complete(Unit)
        runCurrent()
        raw.forward(inner.id, byteArrayOf(TYPE_DATA) + id + byteArrayOf(9))
        runCurrent()
        assertContentEquals(byteArrayOf(9), stream.read(), "The join closed a stream of its own.")
    }

    @Test
    fun `a stream that starts while the transport lags behind a reconnect opens in the new join`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = PausingClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        backgroundScope.launch { transport.run() }
        backgroundScope.launch { raw.forwarded.collect { frames.send(it.payload) } }
        room.enter(inner)
        runCurrent()

        room.leave(inner)
        var opening: Deferred<Result<ByteStream>>? = null
        // Just before the transport handles the drop, the room joins again, and a stream starts.
        client.beforeState = {
            room.enter(inner)
            opening = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { transport.connect("device-b", ConnectRole.INITIATOR) }
            }
        }
        runCurrent()
        // It waited for the transport to see the new join, and opened in it: no close follows.
        val open = assertNotNull(frames.tryReceive().getOrNull(), "No stream opened.")
        assertEquals(TYPE_OPEN, open[0])
        assertNull(frames.tryReceive().getOrNull(), "The stream opened in the old join, and closed with it.")
        val id = open.copyOfRange(1, 1 + STREAM_ID_BYTES)
        raw.forward(inner.id, byteArrayOf(TYPE_ACCEPT) + id + byteArrayOf(0, 0, 0, 1))
        runCurrent()
        raw.forward(inner.id, byteArrayOf(TYPE_DATA) + id + byteArrayOf(9))
        runCurrent()
        assertContentEquals(byteArrayOf(9), assertNotNull(opening).await().getOrThrow().read())
    }

    @Test
    fun `an open of a join the room left is not answered on its next connection`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = PausingClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes, connectTimeoutMs = 1_000L)
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        backgroundScope.launch { transport.run() }
        backgroundScope.launch { raw.forwarded.collect { frames.send(it.payload) } }
        room.enter(inner)
        runCurrent()

        // B's open arrives, then A reconnects, and B stays. A responder takes the open just
        // before the transport hears of the reconnect.
        val id = ByteArray(STREAM_ID_BYTES) { 7 }
        raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
        room.leave(inner)
        room.enter(inner)
        var answering: Deferred<Result<ByteStream>>? = null
        client.beforeState = {
            answering = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { transport.connect("device-b", ConnectRole.RESPONDER) }
            }
        }
        runCurrent()

        val answer = assertNotNull(answering).await()
        assertTrue(answer.isFailure, "The transport accepted an open of the old join: $answer")
        assertNull(frames.tryReceive().getOrNull(), "The open of the old join was answered on the next connection.")
    }

    @Test
    fun `a stream that registers across a reconnect fails before its open goes out`() = realTime {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = PausingClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes, connectTimeoutMs = 1_000L)
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        val registering = Executors.newSingleThreadExecutor()
        val registeringThread = CompletableFuture.supplyAsync({ Thread.currentThread() }, registering).get()
        val resume = CountDownLatch(1)
        val jobs = listOf(
            launch { transport.run() },
            launch { raw.forwarded.collect { frames.send(it.payload) } },
        )
        try {
            room.enter(inner)
            client.awaitHandled(inner.state.value)

            // The registration pauses right after it read the credit, as a thread that stalls there.
            val paused = CompletableDeferred<Unit>()
            client.afterCreditRead = registeringThread to {
                paused.complete(Unit)
                resume.await()
            }
            val opening = async(registering.asCoroutineDispatcher()) {
                runCatching { transport.connect("device-b", ConnectRole.INITIATOR) }
            }
            withTimeout(TIMEOUT) { paused.await() }
            // Meanwhile the room joins again, and the transport handles all of it.
            room.leave(inner)
            room.enter(inner)
            client.awaitHandled(inner.state.value)
            resume.countDown()

            assertNull(
                withTimeoutOrNull(QUIET_MS) { frames.receive() },
                "A stream of the old join sent its open on the new connection.",
            )
            assertTrue(withTimeout(TIMEOUT) { opening.await() }.isFailure)
        } finally {
            resume.countDown()
            jobs.forEach { it.cancel() }
            registering.shutdown()
        }
    }

    @Test
    fun `an open whose peer left while a responder took it is not answered once the peer is back`() = realTime {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = PausingClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes, connectTimeoutMs = 1_000L)
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        val responding = Executors.newSingleThreadExecutor()
        val respondingThread = CompletableFuture.supplyAsync({ Thread.currentThread() }, responding).get()
        val resume = CountDownLatch(1)
        val jobs = listOf(
            launch { transport.run() },
            launch { raw.forwarded.collect { frames.send(it.payload) } },
        )
        try {
            room.enter(inner)
            client.awaitHandled(inner.state.value)
            val id = ByteArray(STREAM_ID_BYTES) { 7 }
            val handled = client.handledCount
            raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
            client.awaitHandled(count = handled + 1)

            // The responder pauses as it reads the credit, after it found the open, as a thread
            // that stalls there.
            val paused = CompletableDeferred<Unit>()
            client.afterCreditRead = respondingThread to {
                paused.complete(Unit)
                resume.await()
            }
            val answering = async(responding.asCoroutineDispatcher()) {
                runCatching { transport.connect("device-b", ConnectRole.RESPONDER) }
            }
            withTimeout(TIMEOUT) { paused.await() }
            // Meanwhile B leaves and comes back under the same relay id, as on a shared WebSocket,
            // and the transport hears both.
            val left = client.handledCount
            val b = raw.id
            room.leave(raw)
            room.enter(raw, b)
            client.awaitHandled(count = left + 2)
            resume.countDown()

            val answer = withTimeout(TIMEOUT) { answering.await() }
            assertTrue(answer.isFailure, "The transport accepted the open of a peer that left: $answer")
            assertNull(withTimeoutOrNull(QUIET_MS) { frames.receive() }, "The open of a peer that left was answered.")
        } finally {
            resume.countDown()
            jobs.forEach { it.cancel() }
            responding.shutdown()
        }
    }

    @Test
    fun `a responder cancelled as it registers its stream leaves no stream or credit behind`() = realTime {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = PausingClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        val responding = Executors.newSingleThreadExecutor()
        val respondingThread = CompletableFuture.supplyAsync({ Thread.currentThread() }, responding).get()
        val resume = CountDownLatch(1)
        val running = launch { transport.run() }
        try {
            room.enter(inner)
            client.awaitHandled(inner.state.value)
            // The connection stays open, and with it the credit.
            val credit = checkNotNull(inner.forwardCredit)

            // The responder finds B's open and pauses as it reads the credit to register the
            // stream, as a thread that stalls there.
            val paused = CompletableDeferred<Unit>()
            client.afterCreditRead = respondingThread to {
                paused.complete(Unit)
                resume.await()
            }
            val answering = async(responding.asCoroutineDispatcher()) {
                transport.connect("device-b", ConnectRole.RESPONDER)
            }
            val id = ByteArray(STREAM_ID_BYTES) { 7 }
            raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
            withTimeout(TIMEOUT) { paused.await() }
            // Meanwhile the room stops: its collector ends first, then the responder is cancelled.
            // It registers the stream as it resumes, and no collector is left to close it.
            running.cancelAndJoin()
            answering.cancel()
            resume.countDown()
            withTimeout(TIMEOUT) { answering.join() }

            assertEquals(credit.total, credit.free, "The cancelled responder left its stream, with its credit.")
        } finally {
            resume.countDown()
            running.cancel()
            responding.shutdown()
        }
    }

    /**
     * [inner] as the transport sees it, whose steps may pause: [beforeState] runs once, just before
     * the transport takes the next state of the room, and [afterCreditRead] once, as the next read
     * of the credit on its thread returns, as a thread that stalls just there. [awaitHandled] waits
     * for the transport to have handled a state, and every event before it, or a count of events.
     */
    private class PausingClient(private val inner: TestRelayClient) : RelayClient by inner {
        @Volatile
        var beforeState: (() -> Unit)? = null

        @Volatile
        var afterCreditRead: Pair<Thread, () -> Unit>? = null

        /** The events the transport took, and those it handled. */
        private val taken = AtomicInteger()

        private val handled = AtomicInteger()

        /** The last state the transport handled. */
        @Volatile
        private var last: RelayState? = null

        override val forwardEvents: Flow<RelayForwardEvent> = flow {
            inner.forwardEvents.collect { event ->
                taken.incrementAndGet()
                if (event is RelayForwardEvent.State) beforeState?.also { beforeState = null }?.invoke()
                emit(event)
                if (event is RelayForwardEvent.State) last = event.state
                handled.incrementAndGet()
            }
        }

        override val forwardCredit: RelayForwardCredit?
            get() = inner.forwardCredit.also {
                val pause = afterCreditRead
                if (pause != null && pause.first === Thread.currentThread()) {
                    afterCreditRead = null
                    pause.second()
                }
            }

        /** Waits until the transport handled [state], and every event before it. */
        suspend fun awaitHandled(state: RelayState) = eventually { last === state && handled.get() == taken.get() }

        /** The events the transport handled so far. */
        val handledCount: Int get() = handled.get()

        /** Waits until the transport handled [count] events. */
        suspend fun awaitHandled(count: Int) = eventually { handled.get() >= count }
    }

    @Test
    fun `a set of peers from before the join that comes late leaves the join's streams open`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        // The first set of peers the transport takes, the empty one from before the join, waits for this.
        val late = CompletableDeferred<Unit>()
        val client = GatedClient(inner).apply { presenceGate = late }
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        backgroundScope.launch { transport.run() }
        runCurrent()
        room.enter(inner)
        val id = ByteArray(STREAM_ID_BYTES) { 7 }
        raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
        runCurrent()
        val stream = transport.connect("device-b", ConnectRole.RESPONDER)

        late.complete(Unit)
        runCurrent()
        raw.forward(inner.id, byteArrayOf(TYPE_DATA) + id + byteArrayOf(9))
        runCurrent()
        assertContentEquals(byteArrayOf(9), stream.read(), "A late set of peers closed a stream of the join.")
    }

    @Test
    fun `the refusal of an earlier join that comes late leaves the streams of the join after it open`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        // The first error the transport takes waits for this.
        val late = CompletableDeferred<Unit>()
        val client = GatedClient(inner).apply { errorGate = late }
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        backgroundScope.launch { transport.run() }
        runCurrent()
        // The relay refuses the first join, as for a room over its rate; the retry joins.
        inner.emitError(RelayError.RateLimited)
        runCurrent()
        room.enter(inner)
        val id = ByteArray(STREAM_ID_BYTES) { 7 }
        raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
        runCurrent()
        val stream = transport.connect("device-b", ConnectRole.RESPONDER)

        late.complete(Unit)
        runCurrent()
        raw.forward(inner.id, byteArrayOf(TYPE_DATA) + id + byteArrayOf(9))
        runCurrent()
        assertContentEquals(byteArrayOf(9), stream.read(), "The refusal of an earlier join closed a stream.")
    }

    @Test
    fun `an open that waited across a reconnect is dropped, not answered in the new join`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = GatedClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes, connectTimeoutMs = 1_000L)
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        backgroundScope.launch { transport.run() }
        backgroundScope.launch { raw.forwarded.collect { frames.send(it.payload) } }
        room.enter(inner)
        runCurrent()

        // B's open waits until the transport takes it; meanwhile A reconnects, and B stays.
        val taken = CompletableDeferred<Unit>()
        client.frameGate = taken
        val id = ByteArray(STREAM_ID_BYTES) { 7 }
        raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
        runCurrent()
        room.leave(inner)
        room.enter(inner)
        runCurrent()
        taken.complete(Unit)
        runCurrent()

        val answer = runCatching { transport.connect("device-b", ConnectRole.RESPONDER) }
        assertTrue(answer.isFailure, "The transport accepted an open of the old join: $answer")
        assertNull(frames.tryReceive().getOrNull(), "The open of the old join was answered in the new join.")
    }

    @Test
    fun `data that arrived before its sender left is read before the stream ends`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = GatedClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        backgroundScope.launch { transport.run() }
        room.enter(inner)
        runCurrent()
        val id = ByteArray(STREAM_ID_BYTES) { 7 }
        raw.forward(inner.id, byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1))
        runCurrent()
        val stream = transport.connect("device-b", ConnectRole.RESPONDER)

        // B's data waits until the transport takes it; B leaves after it.
        val taken = CompletableDeferred<Unit>()
        client.frameGate = taken
        raw.forward(inner.id, byteArrayOf(TYPE_DATA) + id + byteArrayOf(9))
        runCurrent()
        room.leave(raw)
        runCurrent()
        taken.complete(Unit)
        runCurrent()

        assertContentEquals(byteArrayOf(9), stream.read(), "The departure of the sender overtook its data.")
        assertNull(stream.read())
    }

    @Test
    fun `an answer to a repeated open that can not leave holds up the events of the room only briefly`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = GatedClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        backgroundScope.launch { transport.run() }
        room.enter(inner)
        runCurrent()
        val id = ByteArray(STREAM_ID_BYTES) { 7 }
        val open = byteArrayOf(TYPE_OPEN) + id + byteArrayOf(0, 0, 0, 1)
        raw.forward(inner.id, open)
        runCurrent()
        val stream = transport.connect("device-b", ConnectRole.RESPONDER)

        // The queue of the connection stays full, as behind a writer that is held: the answer to
        // a repeated open can not leave. B's data follows the open.
        client.sendGate = CompletableDeferred()
        raw.forward(inner.id, open)
        raw.forward(inner.id, byteArrayOf(TYPE_DATA) + id + byteArrayOf(9))
        runCurrent()
        val data = withTimeoutOrNull(BEST_EFFORT_WAIT_MS) { stream.read() }
        assertContentEquals(byteArrayOf(9), data, "An answer that could not leave held up the events of the room")
    }

    @Test
    fun `an initiator that waits for its join finds the device's relay id after it, within one deadline`() = runTest {
        val room = TestRelay().room()
        val old = room.join()
        val inner = TestRelayClient(room)
        // The transport sees the join only once this completes.
        val joinSeen = CompletableDeferred<Unit>()
        val client = GatedClient(inner).apply { joinGate = joinSeen }
        var device = old.id
        val connectMs = 1_000L
        val transport = RelayForwardTransport(client, { device }, Random(1)::nextBytes, connectTimeoutMs = connectMs)
        backgroundScope.launch { transport.run() }
        room.enter(inner)
        runCurrent()
        val started = testScheduler.currentTime
        val opening = backgroundScope.async { runCatching { transport.connect("device-b", ConnectRole.INITIATOR) } }
        runCurrent()

        // Late in the wait, B connects again under a new relay id, and its old one leaves.
        advanceTimeBy(connectMs * 4 / 5)
        val new = room.join()
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        backgroundScope.launch { new.forwarded.collect { frames.send(it.payload) } }
        device = new.id
        room.leave(old)
        joinSeen.complete(Unit)
        runCurrent()
        val open = assertNotNull(frames.tryReceive().getOrNull(), "The open went to the old relay id of the device.")
        assertEquals(TYPE_OPEN, open[0])

        // Nobody answers: the attempt ends at the one deadline.
        assertTrue(opening.await().isFailure)
        val took = testScheduler.currentTime - started
        assertTrue(took <= connectMs, "The attempt took $took ms of $connectMs.")
    }

    @Test
    fun `a departure queued before a stream registered leaves it open once the peer is back under its id`() =
        runTest {
            val room = TestRelay().room()
            val raw = room.join()
            val inner = TestRelayClient(room)
            val client = GatedClient(inner)
            val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
            val frames = Channel<ByteArray>(Channel.UNLIMITED)
            backgroundScope.launch { transport.run() }
            backgroundScope.launch { raw.forwarded.collect { frames.send(it.payload) } }
            room.enter(inner)
            runCurrent()

            // A's collector stalls on a frame of B. Meanwhile B leaves and comes back under the same
            // relay id, as on a shared WebSocket, and A opens a stream to it.
            val stalled = CompletableDeferred<Unit>()
            client.frameGate = stalled
            raw.forward(inner.id, byteArrayOf(0))
            runCurrent()
            val b = raw.id
            room.leave(raw)
            room.enter(raw, b)
            val stream = openWhileStalled(transport, raw, inner, frames, stalled)

            // A departure after the stream registered closes it.
            room.leave(raw)
            runCurrent()
            assertNull(stream.read(), "A departure after the stream left it open.")
        }

    @Test
    fun `a dropped frame reported before a stream registered leaves it open`() = runTest {
        val room = TestRelay().room()
        val raw = room.join()
        val inner = TestRelayClient(room)
        val client = GatedClient(inner)
        val transport = RelayForwardTransport(client, { raw.id }, Random(1)::nextBytes)
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        backgroundScope.launch { transport.run() }
        backgroundScope.launch { raw.forwarded.collect { frames.send(it.payload) } }
        room.enter(inner)
        runCurrent()

        // A's collector stalls on a frame of B. Meanwhile the relay reports a frame of the
        // connection it dropped, as of another room's earlier send, and A opens a stream.
        val stalled = CompletableDeferred<Unit>()
        client.frameGate = stalled
        raw.forward(inner.id, byteArrayOf(0))
        runCurrent()
        inner.emitError(RelayError.RateLimited)
        val stream = openWhileStalled(transport, raw, inner, frames, stalled)

        // A frame dropped after the stream registered closes it.
        inner.emitError(RelayError.RateLimited)
        runCurrent()
        assertNull(stream.read(), "A frame dropped after the stream left it open.")
    }

    /**
     * Opens a stream of [transport] to [raw] while the collector of [inner] [stalled], and then
     * lets it go on: what was queued before is taken first. Returns the stream, which carries data.
     */
    private suspend fun TestScope.openWhileStalled(
        transport: RelayForwardTransport,
        raw: TestRelayClient,
        inner: TestRelayClient,
        frames: Channel<ByteArray>,
        stalled: CompletableDeferred<Unit>,
    ): ByteStream {
        val opening = backgroundScope.async { runCatching { transport.connect("device-b", ConnectRole.INITIATOR) } }
        runCurrent()
        val open = assertNotNull(frames.tryReceive().getOrNull(), "No stream opened.")
        assertEquals(TYPE_OPEN, open[0])
        val id = open.copyOfRange(1, 1 + STREAM_ID_BYTES)
        raw.forward(inner.id, byteArrayOf(TYPE_ACCEPT) + id + byteArrayOf(0, 0, 0, 1))
        stalled.complete(Unit)
        runCurrent()

        val stream = opening.await().getOrElse { e ->
            throw AssertionError("An event from before the stream closed it.", e)
        }
        raw.forward(inner.id, byteArrayOf(TYPE_DATA) + id + byteArrayOf(9))
        runCurrent()
        assertContentEquals(byteArrayOf(9), stream.read())
        return stream
    }

    /**
     * [inner] as the transport sees it, with gates on what a reader takes, as a collector that
     * stalls: the first set of peers of [presence] waits for [presenceGate], the first error of
     * [errors] for [errorGate], the next forwarded frame for [frameGate], and the next join for
     * [joinGate], each once, where set. The transport reads only the events, in order: a
     * gate on an event holds up all of them after it. While [sendGate] is set and not complete,
     * sends wait for it, as behind a queue that stays full.
     */
    @OptIn(InternalForInheritanceCoroutinesApi::class) // Hold one event of the client, without a production hook.
    private class GatedClient(private val inner: TestRelayClient) : RelayClient by inner {
        @Volatile
        var presenceGate: CompletableDeferred<Unit>? = null

        @Volatile
        var errorGate: CompletableDeferred<Unit>? = null

        @Volatile
        var frameGate: CompletableDeferred<Unit>? = null

        @Volatile
        var joinGate: CompletableDeferred<Unit>? = null

        @Volatile
        var sendGate: CompletableDeferred<Unit>? = null

        override suspend fun forward(to: String, payload: ByteArray, joined: RelayState.Joined?) {
            sendGate?.await()
            inner.forward(to, payload, joined)
        }

        override val presence: StateFlow<Set<String>> = object : StateFlow<Set<String>> by inner.presence {
            override suspend fun collect(collector: FlowCollector<Set<String>>): Nothing =
                inner.presence.collect { peers ->
                    presenceGate?.also { presenceGate = null }?.await()
                    collector.emit(peers)
                }
        }

        override val errors: SharedFlow<RelayError> = object : SharedFlow<RelayError> by inner.errors {
            override suspend fun collect(collector: FlowCollector<RelayError>): Nothing =
                inner.errors.collect { error ->
                    errorGate?.also { errorGate = null }?.await()
                    collector.emit(error)
                }
        }

        override val forwardEvents: Flow<RelayForwardEvent> = flow {
            inner.forwardEvents.collect { event ->
                if (event is RelayForwardEvent.Forwarded) frameGate?.also { frameGate = null }?.await()
                val join = event is RelayForwardEvent.State && event.joined != null
                if (join) joinGate?.also { joinGate = null }?.await()
                emit(event)
            }
        }
    }

    @Test
    fun `streams close when the peer leaves or a frame is dropped`() = runTest {
        withHub { a, b, hub ->
            val (sa, sb) = connect(a, b)
            b.client.emitError(RelayError.RateLimited)
            assertNull(withTimeout(TIMEOUT) { sb.read() })

            hub.leave(b.client)
            assertNull(withTimeout(TIMEOUT) { sa.read() })
        }
    }

    @Test
    fun `connect fails when nobody answers or the device is unknown`() = runTest {
        withPair(connectTimeoutMs = 1_000L) { a, b ->
            // No open arrives, then no accept.
            assertFailsWith<TransportException> { b.transport.connect("device-a", ConnectRole.RESPONDER) }
            assertFailsWith<TransportException> { a.transport.connect("device-b", ConnectRole.INITIATOR) }
            assertFailsWith<TransportException> { a.transport.connect("device-z", ConnectRole.INITIATOR) }
        }
    }

    @Test
    fun `sixteen rooms on one connection all move data while most of their streams idle`() = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val (a, b) = withTimeout(TIMEOUT) { TestRelayDevice.pair(relay, scope, ROOMS) }
            val streams = List(ROOMS) { i -> withTimeout(TIMEOUT) { TestRelayDevice.open(a.rooms[i], b.rooms[i]) } }
            // Twelve streams carry one message each, then idle.
            streams.take(IDLE_ROOMS).forEachIndexed { i, (reader, writer) ->
                launch { writer.write(message(i, 10)) }
                assertContentEquals(message(i, 10), withTimeout(TIMEOUT) { reader.read() })
            }
            // The other four move more than a window each, at once.
            streams.drop(IDLE_ROOMS).map { (reader, writer) ->
                async {
                    launch { repeat(MESSAGES) { i -> writer.write(message(i, 1_000)) } }
                    repeat(MESSAGES) { i ->
                        assertContentEquals(message(i, 1_000), withTimeout(TIMEOUT) { reader.read() })
                    }
                }
            }.awaitAll()
            assertEquals(0, relay.slowConsumers.get())

            // Closed streams give all their credit back.
            val credit = checkNotNull(a.credit)
            streams.forEach { (reader, writer) ->
                reader.close()
                writer.close()
            }
            eventually { credit.free == credit.total }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a peer that sends a message larger than a stream takes breaks the stream`() = realTime {
        withRawPeer { raw ->
            // A whole message passes.
            raw.data(ByteArray(RelayForwardTransport.MAX_MESSAGE_SIZE))
            assertEquals(RelayForwardTransport.MAX_MESSAGE_SIZE, withTimeout(TIMEOUT) { raw.stream.read() }?.size)

            // One byte more, within the credit, breaks the stream: A closes it.
            assertTrue(raw.openCredit > 1, "${raw.openCredit}")
            raw.data(ByteArray(RelayForwardTransport.MAX_MESSAGE_SIZE + 1))
            assertNull(withTimeout(TIMEOUT) { raw.stream.read() })
            withTimeout(TIMEOUT) { raw.awaitFrame(TYPE_CLOSE) }
            assertEquals(raw.client.forwardCredit?.total, raw.client.forwardCredit?.free)
        }
    }

    @Test
    fun `a short session's reader gives credit for at most every second message it reads`() = realTime {
        withRawPeer { raw ->
            // Each `CREDIT` takes a message of the relay connection's pace, as `DATA` does.
            var credit = raw.openCredit
            var credits = 0
            repeat(SHORT_SESSION) { i ->
                while (credit == 0) {
                    credit += withTimeout(TIMEOUT) { raw.awaitFrame(TYPE_CREDIT) }.readCount()
                    credits += 1
                }
                raw.data(message(i, 10))
                credit -= 1
                assertContentEquals(message(i, 10), withTimeout(TIMEOUT) { raw.stream.read() })
            }
            delay(QUIET_MS)
            while (true) {
                val frame = raw.frames.tryReceive().getOrNull() ?: break
                if (frame[0] == TYPE_CREDIT) credits += 1
            }
            assertTrue(credits <= SHORT_SESSION / 2, "$credits credits for $SHORT_SESSION messages")
        }
    }

    /**
     * A peer that speaks the frames of a stream by hand. A opened the [stream] to it with
     * [openCredit], and it accepted with a credit of one.
     */
    private class RawPeer(
        val client: TestRelayClient,
        private val raw: TestRelayClient,
        val frames: Channel<ByteArray>,
        private val id: ByteArray,
        val openCredit: Int,
        val stream: ByteStream,
    ) {
        suspend fun data(bytes: ByteArray) = raw.forward(client.id, byteArrayOf(TYPE_DATA) + id + bytes)

        /** Waits for a frame of [type] of the stream among [frames]; returns it. */
        suspend fun awaitFrame(type: Byte): ByteArray {
            while (true) {
                val frame = frames.receive()
                if (frame[0] == type && frame.copyOfRange(1, 1 + STREAM_ID_BYTES).contentEquals(id)) return frame
            }
        }
    }

    private suspend fun withRawPeer(block: suspend CoroutineScope.(RawPeer) -> Unit) = coroutineScope {
        val room = TestRelay().room()
        val clientA = room.join()
        val raw = room.join()
        val transport = RelayForwardTransport(clientA, { raw.id }, Random(1)::nextBytes)
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        val jobs = listOf(
            launch { transport.run() },
            launch { raw.forwarded.collect { frames.send(it.payload) } },
        )
        try {
            val opening = async { transport.connect("device-b", ConnectRole.INITIATOR) }
            val open = withTimeout(TIMEOUT) { frames.receive() }
            assertEquals(TYPE_OPEN, open[0])
            val id = open.copyOfRange(1, 1 + STREAM_ID_BYTES)
            raw.forward(clientA.id, byteArrayOf(TYPE_ACCEPT) + id + byteArrayOf(0, 0, 0, 1))
            val stream = withTimeout(TIMEOUT) { opening.await() }
            block(RawPeer(clientA, raw, frames, id, open.readCount(), stream))
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    /** The `u32` credit count of an `OPEN`, `ACCEPT` or `CREDIT` frame. */
    private fun ByteArray.readCount(): Int = ByteBuffer.wrap(this, 1 + STREAM_ID_BYTES, 4).int

    @Test
    fun `oversized messages are refused`() = runTest {
        withPair { a, b ->
            val (sa, _) = connect(a, b)
            assertFailsWith<IllegalArgumentException> {
                sa.write(ByteArray(RelayForwardTransport.MAX_MESSAGE_SIZE + 1))
            }
        }
    }

    private suspend fun CoroutineScope.connect(a: Side, b: Side): Pair<ByteStream, ByteStream> {
        val initiator = async { a.transport.connect("device-b", ConnectRole.INITIATOR) }
        val sb = withTimeout(TIMEOUT) { b.transport.connect("device-a", ConnectRole.RESPONDER) }
        return withTimeout(TIMEOUT) { initiator.await() } to sb
    }

    private suspend fun TestScope.withPair(
        connectTimeoutMs: Long = RelayForwardTransport.CONNECT_TIMEOUT_MS,
        block: suspend CoroutineScope.(Side, Side) -> Unit,
    ) = withHub(connectTimeoutMs) { a, b, _ -> block(a, b) }

    /** Runs [block] with two devices on the virtual time of the test, their transports too. */
    private suspend fun TestScope.withHub(
        connectTimeoutMs: Long = RelayForwardTransport.CONNECT_TIMEOUT_MS,
        relay: TestRelay = TestRelay(),
        block: suspend CoroutineScope.(Side, Side, TestRelayRoom) -> Unit,
    ) = coroutineScope {
        val hub = relay.room()
        val clientA = hub.join()
        val clientB = hub.join()
        val devices = mapOf("device-a" to clientA.id, "device-b" to clientB.id)
        fun side(client: TestRelayClient, seed: Int) = Side(
            client = client,
            transport = RelayForwardTransport(
                client = client,
                resolveRelayPeer = devices::get,
                randomBytes = Random(seed)::nextBytes,
                connectTimeoutMs = connectTimeoutMs,
                nowMs = { testScheduler.currentTime },
            ),
        )
        val a = side(clientA, seed = 1)
        val b = side(clientB, seed = 2)
        val jobs = listOf(launch { a.transport.run() }, launch { b.transport.run() })
        try {
            block(a, b, hub)
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    private fun message(sequence: Int, size: Int): ByteArray =
        ByteArray(size) { index -> (sequence + index).toByte() }

    private companion object {
        const val MESSAGES = 50
        const val TIMEOUT = 10_000L

        /** How long a write may wait before it counts as blocked. */
        const val QUIET_MS = 300L

        /** Well past how long the transport waits for a best-effort frame to leave. */
        const val BEST_EFFORT_WAIT_MS = 5_000L

        /** Longer than the pause after which a reader no longer counts as busy. */
        const val IDLE_READ_GAP_MS = 2_100L

        const val ROOMS = 16
        const val IDLE_ROOMS = 12

        /** The messages each way of a session's handshake and its first frames. */
        const val SHORT_SESSION = 6

        // The frames of a stream, as RelayForwardTransport writes them.
        const val TYPE_OPEN: Byte = 1
        const val TYPE_ACCEPT: Byte = 2
        const val TYPE_DATA: Byte = 3
        const val TYPE_CLOSE: Byte = 4
        const val TYPE_CREDIT: Byte = 5
        const val STREAM_ID_BYTES = 8
    }
}
