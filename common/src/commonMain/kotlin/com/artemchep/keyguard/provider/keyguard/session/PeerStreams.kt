package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.common.io.closeQuietly
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.keyguard.transport.PrefetchedStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile

/**
 * The streams of the sessions with peers: the stream a session starts on, made only while the
 * sessions do not close for good, and a newer stream of a peer, which replaces the session
 * that runs with it: the session runs again on it. A peer opens a stream only when it holds
 * no session with this device, so a newer one means the running session is stale: the newest
 * wins, once the first message of the peer arrived on it, see [confirmedByFirstMessage].
 *
 * Each stream made or taken here is either handed to the caller or a session, or closed, also
 * when the caller is cancelled, the session ends or a try fails meanwhile: it holds a native
 * Noise session until it is closed.
 *
 * @param T an authenticated stream, with what the caller keeps of its connection.
 * @property close closes a [T] that no session takes. A failure to close is ignored.
 * @property retryPause the pause after a try to take a newer stream that got none; it should
 *   suspend, or tries go on back to back while the session runs.
 * @property closing `true` once the sessions close for good, while the caller still runs: no
 *   stream is made or taken after it, since the peer would count what it wrote on one as
 *   delivered though no session reads it. Never set by default, where the sessions end only by
 *   cancellation, which stops a take as well.
 */
internal class PeerStreams<T : Any>(
    private val close: suspend (T) -> Unit,
    private val retryPause: suspend () -> Unit,
    private val closing: StateFlow<Boolean> = MutableStateFlow(false),
) {
    /**
     * Runs [session] on [first] until it ends, and returns how. Where [takeNewer] is given, it
     * also tries to take a newer stream of the peer meanwhile, one try per call: a newer one
     * cancels the session, which runs again on it, and so on, until a session ends by itself.
     *
     * Each [session] starts, even if the caller is cancelled first, so it owns its stream from
     * its first line. A newer stream taken as the sessions close is closed, and the session
     * runs on until it ends; one taken just before they close still replaces it, and its
     * session finds them closing.
     *
     * @param takeNewer one try to take a newer stream of the peer and confirm it: `null`, or a
     *   failure, where it got none. `null` on the side that opens the streams.
     */
    suspend fun <E : Any> run(
        first: T,
        session: suspend (T) -> E,
        takeNewer: (suspend () -> T?)?,
    ): E {
        if (takeNewer == null) return session(first)
        var stream = first
        while (true) {
            val newer = Slot<T>()
            try {
                runUnlessReplaced(stream, session, takeNewer, newer)?.let { return it }
                // Out of the slot only here: a value that a cancelled coroutine returns is lost.
                // Nothing suspends before the next session starts on it.
                stream = checkNotNull(newer.take())
            } finally {
                closeLeft(newer)
            }
        }
    }

    /**
     * Runs [session] on [stream] until it ends, and returns how; or `null` once the newer
     * stream in [newer] replaced it, which cancelled it. Another stream left in [newer] is the
     * caller's to close.
     */
    private suspend fun <E : Any> runUnlessReplaced(
        stream: T,
        session: suspend (T) -> E,
        takeNewer: suspend () -> T?,
        newer: Slot<T>,
    ): E? = coroutineScope {
        // A failure of the session is kept, not thrown here: one that a session stopped for a
        // newer stream ends with, such as its old stream failing to close, must not end the
        // scope, and the newer stream with it.
        val current = async(start = CoroutineStart.UNDISPATCHED) {
            runCatchingUnlessCancelled { session(stream) }
        }
        val taking = async {
            takeUntilOne(takeNewer, into = newer, sessionRuns = { current.isActive })
        }
        select<E?> {
            current.onAwait { end ->
                taking.cancel()
                end.getOrThrow()
            }
            taking.onAwait {
                // The take stops with no stream once the session ended or the sessions close.
                if (!newer.holds || closing.value) {
                    closeLeft(newer)
                    current.await().getOrThrow()
                } else {
                    current.cancelAndJoin()
                    null
                }
            }
        }
    }

    /**
     * Returns the stream that [connect] makes or takes, if any, or `null` once the sessions
     * close for good, see [closing]: [connect] does not start then, or is stopped, a stream it
     * made meanwhile is closed, and a failure of it then is none. A stream is closed as well if
     * the caller is cancelled before it gets it.
     */
    suspend fun connectUnlessClosing(connect: suspend () -> T?): T? {
        val made = Slot<T>()
        try {
            connectInto(connect, made)
            // A caller cancelled meanwhile would not own it: it is closed below instead.
            currentCoroutineContext().ensureActive()
            return made.take()
        } finally {
            closeLeft(made)
        }
    }

    /**
     * Tries [takeNewer] until a newer stream is [in][into] its slot, with [retryPause] after
     * each try that got none, for as long as the [session runs][sessionRuns] and [closing] is
     * not set.
     */
    private suspend fun takeUntilOne(
        takeNewer: suspend () -> T?,
        into: Slot<T>,
        sessionRuns: () -> Boolean,
    ) {
        // Checked by each try, so a loop that never suspends, as on an unconfined dispatcher,
        // ends with the session too.
        while (sessionRuns()) {
            // The peer may well not open one.
            runCatchingUnlessCancelled { connectInto(takeNewer, into) }
            // Done once a stream came, or once the sessions end for good: they would close one unread.
            if (into.holds || closing.value) return
            retryPause()
            // A try and a pause that both return at once must not hold the thread from the session.
            yield()
        }
    }

    /**
     * Puts the stream that [connect] makes or takes in [into], unless the sessions close for
     * good first or meanwhile, see [closing]: then [connect] does not start, or is stopped,
     * a stream it made is closed and a failure of it is none. A try that fails keeps nothing.
     */
    private suspend fun connectInto(connect: suspend () -> T?, into: Slot<T>) {
        // A cancelled caller starts none: the start below is immediate, even then.
        currentCoroutineContext().ensureActive()
        runCatching {
            if (!closing.value) connectUntilClosed(connect, into)
        }.onFailure { e ->
            // Also what the try made before it failed, else the next one would find it there.
            closeLeft(into)
            // One stopped as the sessions close did not fail: there is nothing to connect for.
            val stoppedForClosing = closing.value &&
                currentCoroutineContext().isActive &&
                e !is Error
            if (!stoppedForClosing) throw e
        }
        // The sessions may have closed as the stream came.
        if (closing.value) closeLeft(into)
    }

    /** Puts the stream that [connect] makes or takes in [into], unless [closing] comes first. */
    private suspend fun connectUntilClosed(
        connect: suspend () -> T?,
        into: Slot<T>,
    ) = coroutineScope {
        // Starts at once, as [closing] was just read: a queued start could come after it changed.
        // The stream goes in the slot as it comes, so no cancellation from here on loses it.
        val connection = async(start = CoroutineStart.UNDISPATCHED) { into.put(connect()) }
        val closed = async { closing.first { it } }
        select {
            connection.onAwait {}
            closed.onAwait {}
        }
        connection.cancel()
        closed.cancel()
    }

    /** Closes the stream left in [slot], if any, also if the caller is cancelled. */
    private suspend fun closeLeft(slot: Slot<T>) {
        val left = slot.take() ?: return
        closeQuietly { close(left) }
    }

    /**
     * One stream in hand, outside of any coroutine's result: whoever takes it out owns it, and
     * what is left in it is closed, see [closeLeft]. Written by one coroutine and read by
     * another only after that one completed.
     */
    private class Slot<T : Any> {
        @Volatile
        private var value: T? = null

        val holds: Boolean get() = value != null

        fun put(value: T?) {
            if (value == null) return
            check(this.value == null) { "The slot holds a stream already" }
            this.value = value
        }

        fun take(): T? = value.also { value = null }
    }
}

/**
 * Returns [stream] once its first message arrived within [timeoutMs], with that message to
 * read again. Closes [stream] otherwise: returns `null` where the message did not come in
 * time or the stream ended first, and rethrows where the read failed or the caller was
 * cancelled. A message that comes later does not count, even from a read that did not stop
 * when the time ran out. Noise KKhfs confirms the initiator only with its first message: a
 * replayed handshake message completes the handshake, but never brings a message that
 * decrypts.
 */
internal suspend fun confirmedByFirstMessage(
    stream: ByteStream,
    timeoutMs: Long,
): ByteStream? {
    var first: ByteArray? = null
    try {
        first = coroutineScope {
            val reading = async { stream.read() }
            val timer = async { delay(timeoutMs) }
            select<ByteArray?> {
                reading.onAwait { it }
                timer.onAwait { null }
            }.also {
                reading.cancel()
                timer.cancel()
            }
        }
    } finally {
        if (first == null) closeQuietly { stream.close() }
    }
    return first?.let { PrefetchedStream(stream, it) }
}
