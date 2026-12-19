@file:OptIn(ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.keyguard.transport.TransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The streams of a peer's sessions, on the virtual clock of the test: a session against
 * newer streams of its peer, a connection against the sessions closing for good, and that
 * every stream either reaches the caller or is closed, whenever a cancellation comes.
 *
 * The tests named "as ..." run one race once for each of [SHIFTS] offsets between its two
 * events, counted in dispatches, so each interleaving of them is run; each such test checks
 * that its sweep reached the outcomes it is about.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test per race and the helpers that set them up.
class PeerStreamsTest {
    /**
     * A stream whose messages the test sends, and which counts how often it was closed. Its
     * close suspends before it counts, as a real one does, so a close that a cancellation
     * stops is not counted.
     */
    private class FakeStream(
        private val readFailure: Throwable? = null,
        private val closeFailure: Throwable? = null,
    ) : ByteStream {
        val incoming = Channel<ByteArray>(Channel.UNLIMITED)

        /** How often a close began. */
        var closeAttempts = 0
            private set

        /** How often a close finished. */
        var closes = 0
            private set

        override suspend fun read(): ByteArray? {
            readFailure?.let { throw it }
            return incoming.receiveCatching().getOrNull()
        }

        override suspend fun write(bytes: ByteArray) = Unit

        override suspend fun awaitWritable() = Unit

        override suspend fun close() {
            closeAttempts += 1
            yield()
            closes += 1
            incoming.close()
            closeFailure?.let { throw it }
        }
    }

    /** What became of the streams of one run of a race, see [outcomeOf]. */
    private enum class Outcome {
        /** No stream was made. */
        NONE,

        /** A stream was made and closed. */
        CLOSED,

        /** A stream reached the caller. */
        HANDED,
    }

    private fun streams(
        closing: MutableStateFlow<Boolean> = MutableStateFlow(false),
        retryPause: suspend () -> Unit = { delay(RETRY_MS) },
    ) = PeerStreams<FakeStream>(
        close = { it.close() },
        retryPause = retryPause,
        closing = closing,
    )

    /** Streams of any kind, such as the ones [confirmedByFirstMessage] returns. */
    private fun byteStreams() = PeerStreams<ByteStream>(
        close = { it.close() },
        retryPause = { delay(RETRY_MS) },
    )

    /**
     * The sessions of one run: the one on the [first] stream runs [onFirst], and one on a newer
     * stream keeps it as [handed], without closing it, and ends at once with [REPLACED].
     */
    private class Sessions<S : Any>(
        val first: S,
        private val onFirst: suspend () -> String,
    ) {
        /** The newer stream a session got, if any. */
        var handed: S? = null
            private set

        suspend fun on(stream: S): String {
            if (stream === first) return onFirst()
            check(handed == null) { "A second newer stream replaced the session" }
            handed = stream
            return REPLACED
        }
    }

    /**
     * Checks that [handed], if any, is one of [made] and is not closed, and that each other
     * stream of [made] was closed once; returns the outcome.
     */
    private fun outcomeOf(made: List<FakeStream>, handed: FakeStream?, case: String): Outcome {
        if (handed != null) assertTrue(made.any { it === handed }, "$case: a stream handed over that was never made")
        made.forEach { stream ->
            val expected = if (stream === handed) 0 else 1
            assertEquals(expected, stream.closes, "$case: a stream ${if (expected == 0) "handed over" else "left"}")
        }
        return when {
            handed != null -> Outcome.HANDED
            made.isNotEmpty() -> Outcome.CLOSED
            else -> Outcome.NONE
        }
    }

    /** Checks that [failure] is the one the session ended with. */
    private fun assertSessionFailed(failure: Throwable?, case: String) {
        assertEquals(SESSION_FAILED, assertIs<IllegalStateException>(failure, case).message, case)
    }

    /** Checks that a sweep reached each of the [expected] outcomes. */
    private fun assertReached(outcomes: Collection<Outcome>, vararg expected: Outcome, case: String) {
        expected.forEach { assertTrue(it in outcomes, "$case: no shift reached $it, only ${outcomes.toSet()}") }
    }

    // ------------------------------------------------------------------- a newer stream

    @Test
    fun `a newer stream that brings its first message replaces the session`() = runTest {
        val newer = FakeStream()
        var sessionStopped = false
        val sessions = Sessions<ByteStream>(FakeStream()) {
            try {
                awaitCancellation()
            } finally {
                sessionStopped = true
            }
        }
        val end = async {
            byteStreams().run(
                first = sessions.first,
                session = { sessions.on(it) },
                takeNewer = { confirmedByFirstMessage(newer, FIRST_MESSAGE_MS) },
            )
        }
        runCurrent()
        assertFalse(sessionStopped)
        newer.incoming.send(byteArrayOf(1))
        assertEquals(REPLACED, end.await())
        assertTrue(sessionStopped)
        assertEquals(0, newer.closes)
        // The first message reads again.
        assertContentEquals(byteArrayOf(1), checkNotNull(sessions.handed).read())
    }

    @Test
    fun `each newer stream replaces the session that runs then`() = runTest {
        val first = FakeStream()
        val newer = List(2) { FakeStream() }
        val ran = mutableListOf<FakeStream>()
        var taken = 0
        val end = streams().run(
            first = first,
            session = { stream ->
                ran += stream
                if (stream === newer.last()) "ended" else awaitCancellation()
            },
            takeNewer = { newer.getOrNull(taken++) },
        )
        assertEquals("ended", end)
        assertEquals(listOf(first) + newer, ran)
        // Each is the session's to close.
        assertEquals(listOf(0, 0, 0), ran.map { it.closes })
    }

    @Test
    fun `a session that fails as it stops for a newer stream does not stop the newer one`() = runTest {
        val newer = FakeStream()
        val sessions = Sessions(FakeStream()) {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                // As its old stream fails to close.
                throw TransportException("The old stream failed to close", e)
            }
        }
        val end = streams().run(
            first = sessions.first,
            session = { sessions.on(it) },
            takeNewer = { newer },
        )
        assertEquals(REPLACED, end)
        assertSame(newer, sessions.handed)
        assertEquals(0, newer.closes)
    }

    @Test
    fun `a newer stream without its first message is closed and tried again after the pause`() = runTest {
        val made = mutableListOf<FakeStream>()
        val triedAt = mutableListOf<Long>()
        val sessionEnd = CompletableDeferred<String>()
        val end = async {
            byteStreams().run(
                first = FakeStream(),
                session = { sessionEnd.await() },
                takeNewer = {
                    triedAt += currentTime
                    confirmedByFirstMessage(FakeStream().also { made += it }, FIRST_MESSAGE_MS)
                },
            )
        }
        runCurrent()
        advanceTimeBy(FIRST_MESSAGE_MS + 1)
        assertEquals(1, made.size)
        assertEquals(1, made.single().closes)
        advanceTimeBy(RETRY_MS)
        // The next try begins once the wait for the first message and then the pause ran out.
        assertEquals(listOf(0L, FIRST_MESSAGE_MS + RETRY_MS), triedAt)
        sessionEnd.complete("ended")
        assertEquals("ended", end.await())
        // The try under way when the session ended is stopped, and its stream closed.
        outcomeOf(made, handed = null, case = "the session ended")
    }

    @Test
    fun `a try that fails is tried again after the pause`() = runTest {
        val newer = FakeStream()
        var tries = 0
        val sessions = Sessions(FakeStream()) { awaitCancellation() }
        val end = streams().run(
            first = sessions.first,
            session = { sessions.on(it) },
            takeNewer = {
                tries += 1
                if (tries == 1) throw TransportException("The peer did not dial")
                newer
            },
        )
        assertEquals(REPLACED, end)
        assertSame(newer, sessions.handed)
        assertEquals(2, tries)
        assertEquals(RETRY_MS, currentTime)
    }

    @Test
    fun `a try that a network library ends with a cancellation of its own is tried again`() = runTest {
        val newer = FakeStream()
        var tries = 0
        val sessions = Sessions(FakeStream()) { awaitCancellation() }
        val end = streams().run(
            first = sessions.first,
            session = { sessions.on(it) },
            takeNewer = {
                tries += 1
                if (tries == 1) throw CancellationException("The connection broke")
                newer
            },
        )
        assertEquals(REPLACED, end)
        assertSame(newer, sessions.handed)
        assertEquals(2, tries)
    }

    @Test
    fun `tries that return at once do not keep the session from running`() = runTest {
        var tries = 0
        val sessions = Sessions(FakeStream()) {
            yield()
            "ended"
        }
        val end = streams(retryPause = {}).run(
            first = sessions.first,
            session = { sessions.on(it) },
            takeNewer = {
                tries += 1
                // A loop that never gave way would end here, instead of hanging the test.
                if (tries >= MAX_TRIES) FakeStream() else null
            },
        )
        assertEquals("ended", end)
        assertTrue(tries < MAX_TRIES, "$tries tries")
    }

    @Test
    fun `a take stops trying once the session ended even where nothing gives way`() = runBlocking {
        var tries = 0
        val end = CompletableDeferred<String>()
        // Started at once on the unconfined dispatcher, where yielding gives way to nothing.
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            val replaceable = streams(
                // A loop that never stopped would end here, instead of hanging the test.
                retryPause = { if (tries >= MAX_TRIES) awaitCancellation() },
            ).run(
                first = FakeStream(),
                session = { "ended" },
                takeNewer = {
                    tries += 1
                    null
                },
            )
            end.complete(replaceable)
        }
        assertEquals("ended", end.await())
        assertTrue(tries < MAX_TRIES, "$tries tries after the session ended")
    }

    @Test
    fun `with no newer stream to take the session just runs`() = runTest {
        val first = FakeStream()
        val end = streams().run(
            first = first,
            session = { stream ->
                assertSame(first, stream)
                "ended"
            },
            takeNewer = null,
        )
        assertEquals("ended", end)
        assertFailsWith<IllegalStateException> {
            streams().run<String>(first = FakeStream(), session = { error("The session failed") }, takeNewer = null)
        }
    }

    @Test
    fun `the session starts even if the caller was cancelled before`() = runTest {
        for (takeNewer in listOf(null, suspend { null as FakeStream? })) {
            var started = false
            val job = launch {
                coroutineContext.job.cancel()
                streams().run(
                    first = FakeStream(),
                    session = {
                        started = true
                        awaitCancellation()
                    },
                    takeNewer = takeNewer,
                )
            }
            job.join()
            assertTrue(started, "with a take: ${takeNewer != null}")
        }
    }

    // ------------------------------------------------------ a stream no session takes

    @Test
    fun `a newer stream that comes as the session ends is closed`() = runTest {
        val outcomes = (0..SHIFTS).map { shift ->
            val made = mutableListOf<FakeStream>()
            val sessions = Sessions(FakeStream()) {
                repeat(shift) { yield() }
                "ended"
            }
            val end = streams().run(
                first = sessions.first,
                session = { sessions.on(it) },
                takeNewer = {
                    // A take that finishes its step even once it was stopped, as the session ended.
                    withContext(NonCancellable) { yield() }
                    FakeStream().also { made += it }
                },
            )
            val handed = sessions.handed
            assertEquals(if (handed == null) "ended" else REPLACED, end, "shift $shift")
            outcomeOf(made, handed, "shift $shift")
        }
        assertReached(outcomes, Outcome.CLOSED, Outcome.HANDED, case = "the session ending")
    }

    @Test
    fun `a newer stream that comes as the session fails is closed`() = runTest {
        val outcomes = (0..SHIFTS).map { shift ->
            val made = mutableListOf<FakeStream>()
            val sessions = Sessions(FakeStream()) {
                repeat(shift) { yield() }
                throw IllegalStateException(SESSION_FAILED)
            }
            val result = runCatching {
                streams().run(
                    first = sessions.first,
                    session = { sessions.on(it) },
                    takeNewer = { FakeStream().also { made += it } },
                )
            }
            val handed = sessions.handed
            // The failure of the session reaches the caller.
            if (handed == null) {
                assertSessionFailed(result.exceptionOrNull(), "shift $shift")
            } else {
                assertEquals(REPLACED, result.getOrNull(), "shift $shift")
            }
            outcomeOf(made, handed, "shift $shift")
        }
        assertReached(outcomes, Outcome.CLOSED, Outcome.HANDED, case = "the session failing")
    }

    @Test
    fun `a newer stream that comes as the caller is cancelled is closed`() = runTest {
        val outcomes = (0..SHIFTS).map { shift ->
            val made = mutableListOf<FakeStream>()
            val sessions = Sessions(FakeStream()) { awaitCancellation() }
            val job = launch {
                streams().run(
                    first = sessions.first,
                    session = { sessions.on(it) },
                    takeNewer = { FakeStream().also { made += it } },
                )
            }
            launch {
                repeat(shift) { yield() }
                job.cancel()
            }
            job.join()
            outcomeOf(made, sessions.handed, "shift $shift")
        }
        assertReached(outcomes, Outcome.CLOSED, Outcome.HANDED, case = "the caller cancelled")
    }

    @Test
    fun `a newer stream is closed if the caller is cancelled while the session stops for it`() = runTest {
        val newer = FakeStream()
        val stopping = CompletableDeferred<Unit>()
        val job = launch {
            streams().run(
                first = FakeStream(),
                session = {
                    try {
                        awaitCancellation()
                    } finally {
                        // A session that takes a while to stop.
                        withContext(NonCancellable) {
                            stopping.complete(Unit)
                            delay(1_000L)
                        }
                    }
                },
                takeNewer = { newer },
            )
        }
        stopping.await()
        job.cancel()
        job.join()
        assertEquals(1, newer.closes)
    }

    @Test
    fun `a try whose job fails after it made its stream keeps nothing`() = runTest {
        for (shape in listOf("a child of the try fails", "the try cancels itself")) {
            val made = mutableListOf<FakeStream>()
            val sessionEnd = CompletableDeferred<String>()
            val sessions = Sessions(FakeStream()) { sessionEnd.await() }
            val end = async {
                streams().run(
                    first = sessions.first,
                    session = { sessions.on(it) },
                    takeNewer = {
                        val stream = FakeStream().also { made += it }
                        if (made.size == 1) {
                            val job = currentCoroutineContext().job
                            when (shape) {
                                "a child of the try fails" -> CoroutineScope(currentCoroutineContext()).launch {
                                    delay(10L)
                                    throw TransportException("A part of the try failed")
                                }
                                else -> job.cancel()
                            }
                        }
                        stream
                    },
                )
            }
            advanceTimeBy(RETRY_MS * 5)
            sessionEnd.complete("ended")
            // The failed try is tried again, and that stream replaces the session.
            assertEquals(REPLACED, end.await(), shape)
            assertEquals(2, made.size, shape)
            assertSame(made.last(), sessions.handed, shape)
            outcomeOf(made, sessions.handed, shape)
        }
    }

    @Test
    fun `a stream that fails to close does not hide how the session ended`() = runTest {
        var failedToClose = false
        for (shift in 0..SHIFTS) {
            val made = mutableListOf<FakeStream>()
            val sessions = Sessions(FakeStream()) {
                repeat(shift) { yield() }
                throw IllegalStateException(SESSION_FAILED)
            }
            val result = runCatching {
                streams().run(
                    first = sessions.first,
                    session = { sessions.on(it) },
                    takeNewer = {
                        FakeStream(closeFailure = TransportException("The close failed")).also { made += it }
                    },
                )
            }
            if (sessions.handed == null) {
                assertSessionFailed(result.exceptionOrNull(), "shift $shift")
            } else {
                assertEquals(REPLACED, result.getOrNull(), "shift $shift")
            }
            outcomeOf(made, sessions.handed, "shift $shift")
            failedToClose = failedToClose || made.any { it.closeAttempts > 0 }
        }
        assertTrue(failedToClose, "no stream failed to close")
    }

    // ---------------------------------------------------------- the sessions closing

    @Test
    fun `once the sessions close for good no newer stream is taken`() = runTest {
        val closing = MutableStateFlow(false)
        val opened = CompletableDeferred<Unit>()
        val made = mutableListOf<FakeStream>()
        val sessionEnd = CompletableDeferred<String>()
        var tries = 0
        val end = async {
            streams(closing).run(
                first = FakeStream(),
                session = { sessionEnd.await() },
                takeNewer = {
                    tries += 1
                    // A connection that finishes even though it was stopped.
                    withContext(NonCancellable) { opened.await() }
                    FakeStream().also { made += it }
                },
            )
        }
        runCurrent()
        closing.value = true
        runCurrent()
        // Opened after the sessions closed: nobody takes it.
        opened.complete(Unit)
        advanceTimeBy(RETRY_MS * 10)
        assertEquals(1, tries)
        assertEquals(1, made.size)
        assertEquals(Outcome.CLOSED, outcomeOf(made, handed = null, case = "opened after closing"))
        sessionEnd.complete("ended")
        assertEquals("ended", end.await())
    }

    @Test
    fun `a newer stream taken as the sessions close is closed and the session runs on`() = runTest {
        val scope: TestScope = this
        val outcomes = (0..SHIFTS).map { shift ->
            val closing = MutableStateFlow(false)
            val newer = FakeStream()
            val sessionEnd = CompletableDeferred<String>()
            var sessionJob: Job? = null
            // Whether the session was being stopped for the newer stream as the sessions closed.
            var stoppedBeforeClosing = false
            val sessions = Sessions(FakeStream()) {
                sessionJob = currentCoroutineContext().job
                sessionEnd.await()
            }
            val end = async {
                streams(closing).run(
                    first = sessions.first,
                    session = { sessions.on(it) },
                    takeNewer = {
                        scope.launch {
                            repeat(shift) { yield() }
                            closing.value = true
                            stoppedBeforeClosing = sessionJob?.isCancelled == true
                        }
                        newer
                    },
                )
            }
            advanceUntilIdle()
            if (end.isCompleted) {
                // Only a stream taken before the sessions closed replaces the session.
                assertEquals(REPLACED, end.await(), "shift $shift")
                assertSame(newer, sessions.handed, "shift $shift")
                assertTrue(stoppedBeforeClosing, "shift $shift: replaced after the sessions closed")
                assertEquals(0, newer.closes, "shift $shift")
                Outcome.HANDED
            } else {
                assertEquals(1, newer.closes, "shift $shift")
                assertEquals(false, sessionJob?.isCancelled, "shift $shift")
                sessionEnd.complete("ended")
                assertEquals("ended", end.await(), "shift $shift")
                assertEquals(1, newer.closes, "shift $shift")
                Outcome.CLOSED
            }
        }
        assertReached(outcomes, Outcome.CLOSED, Outcome.HANDED, case = "the sessions closing")
    }

    @Test
    fun `no connection starts once the sessions close for good`() = runTest {
        var started = false
        val stream = streams(MutableStateFlow(true)).connectUnlessClosing {
            started = true
            FakeStream()
        }
        assertNull(stream)
        assertFalse(started)
    }

    @Test
    fun `no connection starts once the caller was cancelled`() = runTest {
        var started = false
        val job = launch {
            coroutineContext.job.cancel()
            streams().connectUnlessClosing {
                started = true
                FakeStream()
            }
        }
        job.join()
        assertFalse(started)
    }

    @Test
    fun `a connection does not start as the sessions close`() = runTest {
        val outcomes = (0..SHIFTS).map { shift ->
            val closing = MutableStateFlow(false)
            var closingAtStart: Boolean? = null
            val made = mutableListOf<FakeStream>()
            val stream = async {
                streams(closing).connectUnlessClosing {
                    closingAtStart = closing.value
                    FakeStream().also { made += it }
                }
            }
            launch {
                repeat(shift) { yield() }
                closing.value = true
            }
            val handed = stream.await()
            assertNotEquals(true, closingAtStart, "shift $shift: the connection started after the sessions closed")
            outcomeOf(made, handed, "shift $shift")
        }
        // A connection that starts at once is never behind the sessions closing.
        assertReached(outcomes, Outcome.HANDED, case = "the sessions closing")
    }

    @Test
    fun `a connection made as the sessions close is closed`() = runTest {
        val closing = MutableStateFlow(false)
        val made = FakeStream()
        val stream = streams(closing).connectUnlessClosing {
            // The sessions close as the stream comes.
            closing.value = true
            made
        }
        assertNull(stream)
        assertEquals(1, made.closes)
    }

    @Test
    fun `a connection that finishes after the sessions closed is closed`() = runTest {
        val closing = MutableStateFlow(false)
        val made = FakeStream()
        val stream = async {
            streams(closing).connectUnlessClosing {
                // A connection that finishes even though it was stopped.
                withContext(NonCancellable) { delay(1_000L) }
                made
            }
        }
        runCurrent()
        closing.value = true
        assertNull(stream.await())
        assertEquals(1, made.closes)
    }

    @Test
    fun `a connection that fails as the sessions close is no failure`() = runTest {
        val closing = MutableStateFlow(false)
        val stream = async {
            streams(closing).connectUnlessClosing {
                try {
                    awaitCancellation()
                } catch (e: CancellationException) {
                    throw TransportException("The transport failed as it was stopped", e)
                }
            }
        }
        runCurrent()
        closing.value = true
        assertNull(stream.await())
    }

    @Test
    fun `a connection either reaches the caller or is closed as the sessions close`() = runTest {
        val outcomes = (0..SHIFTS).map { shift ->
            val closing = MutableStateFlow(false)
            val made = mutableListOf<FakeStream>()
            val stream = async {
                streams(closing).connectUnlessClosing {
                    yield()
                    FakeStream().also { made += it }
                }
            }
            launch {
                repeat(shift) { yield() }
                closing.value = true
            }
            val handed = stream.await()
            outcomeOf(made, handed, "shift $shift")
        }
        assertReached(outcomes, Outcome.CLOSED, Outcome.HANDED, case = "the sessions closing")
    }

    @Test
    fun `a connection either reaches the caller or is closed as the caller is cancelled`() = runTest {
        val outcomes = (0..SHIFTS).map { shift ->
            val made = mutableListOf<FakeStream>()
            var handed: FakeStream? = null
            val job = launch {
                handed = streams().connectUnlessClosing {
                    yield()
                    FakeStream().also { made += it }
                }
            }
            launch {
                repeat(shift) { yield() }
                job.cancel()
            }
            job.join()
            outcomeOf(made, handed, "shift $shift")
        }
        assertReached(outcomes, Outcome.NONE, Outcome.HANDED, case = "the caller cancelled")
    }

    @Test
    fun `a connection that finishes after its caller was cancelled is closed`() = runTest {
        val made = FakeStream()
        var handed: FakeStream? = null
        val job = launch {
            handed = streams().connectUnlessClosing {
                withContext(NonCancellable) { delay(1_000L) }
                made
            }
        }
        runCurrent()
        job.cancel()
        job.join()
        assertNull(handed, "a cancelled caller got the stream")
        assertEquals(1, made.closes)
    }

    @Test
    fun `a connection that fails reaches the caller as a failure`() = runTest {
        assertFailsWith<TransportException> {
            streams().connectUnlessClosing { throw TransportException("The peer did not answer") }
        }
    }

    // --------------------------------------------------------------- the first message

    @Test
    fun `a stream that ends before its first message is closed`() = runTest {
        val stream = FakeStream()
        stream.incoming.close()
        assertNull(confirmedByFirstMessage(stream, FIRST_MESSAGE_MS))
        assertEquals(1, stream.closes)
    }

    @Test
    fun `a stream whose first read fails is closed`() = runTest {
        val stream = FakeStream(readFailure = TransportException("The read failed"))
        assertFailsWith<TransportException> { confirmedByFirstMessage(stream, FIRST_MESSAGE_MS) }
        assertEquals(1, stream.closes)
    }

    @Test
    fun `a stream that waits for its first message is closed if the caller is cancelled`() = runTest {
        val stream = FakeStream()
        val job = launch { confirmedByFirstMessage(stream, FIRST_MESSAGE_MS) }
        runCurrent()
        job.cancel()
        job.join()
        assertEquals(1, stream.closes)
    }

    @Test
    fun `a stream that fails to close does not hide why its first read ended`() = runTest {
        val closeFailure = TransportException("The close failed")
        // The read failed.
        val failed = FakeStream(readFailure = IllegalStateException("The read failed"), closeFailure = closeFailure)
        val failure = assertFailsWith<IllegalStateException> { confirmedByFirstMessage(failed, FIRST_MESSAGE_MS) }
        assertEquals("The read failed", failure.message)
        assertEquals(1, failed.closeAttempts)
        // The stream ended.
        val ended = FakeStream(closeFailure = closeFailure).apply { incoming.close() }
        assertNull(confirmedByFirstMessage(ended, FIRST_MESSAGE_MS))
        assertEquals(1, ended.closeAttempts)
        // The caller was cancelled: it ends cancelled, not failed.
        val waiting = FakeStream(closeFailure = closeFailure)
        var cause: Throwable? = null
        val job = launch { confirmedByFirstMessage(waiting, FIRST_MESSAGE_MS) }
        job.invokeOnCompletion { cause = it }
        runCurrent()
        job.cancel()
        job.join()
        assertIs<CancellationException>(cause)
        assertEquals(1, waiting.closeAttempts)
    }

    @Test
    fun `a first message that comes after the wait ran out does not confirm the stream`() = runTest {
        val scheduler = testScheduler
        val stream = object : ByteStream {
            var closes = 0

            override suspend fun read(): ByteArray {
                // A read that returns without ever suspending, long after the wait ran out.
                scheduler.advanceTimeBy(FIRST_MESSAGE_MS * 2)
                return byteArrayOf(1)
            }

            override suspend fun write(bytes: ByteArray) = Unit

            override suspend fun awaitWritable() = Unit

            override suspend fun close() {
                closes += 1
            }
        }
        assertNull(confirmedByFirstMessage(stream, FIRST_MESSAGE_MS))
        assertEquals(1, stream.closes)
    }

    private companion object {
        const val FIRST_MESSAGE_MS = 3_000L
        const val RETRY_MS = 1_000L

        /** The most dispatches between the two events of a race, see the class. */
        const val SHIFTS = 12

        /** The tries after which a take that never gives way hands over a stream, ending the test. */
        const val MAX_TRIES = 1_000

        const val SESSION_FAILED = "The session failed"

        /** How a session on a newer stream ends, see [Sessions]. */
        const val REPLACED = "replaced"
    }
}
