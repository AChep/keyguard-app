package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.readBigEndian
import com.artemchep.keyguard.feature.p2psync.session.FrameCodec
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.feature.p2psync.transport.Transport
import com.artemchep.keyguard.feature.p2psync.transport.TransportKind
import com.artemchep.keyguard.feature.p2psync.writeBigEndian
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A [ByteStream] could not be opened or was used after it closed. */
class TransportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The receive credit of the relay-forwarded streams of one relay connection, shared by
 * every room on it: how many `DATA` frames their peers may send to this device before it
 * reads them. While this device does not read, the relay queues those frames for the
 * connection, and closes it once [RelayLimits.queuedFrames], or [RelayLimits.queuedBytes],
 * wait; [total] stays under both, each frame counted as the largest forwarded `DATA`
 * message this end takes, with a quarter left for the other frames of the connection.
 *
 * All the streams of the connection together never hold more than [total]: what each
 * granted its peer, or was handed, and has not read yet. A peer keeps the credit it was
 * granted until it uses it, so a stream takes credit only as it reads. Its first credit
 * comes from whatever is free. More comes only from the spare: what is free beyond one
 * credit for each other stream that waits for its first, and beyond one for each peer in
 * the rooms with no stream yet, or [lateStreams] for streams that open later, whichever
 * is more. A stream takes no more of it than an even share among the busy streams: those
 * that took or read credit within [RelayForwardTransport.BUSY_GAP_MS]. Credit that a
 * stream reads goes first to the streams that wait, in the order they began to, and only
 * then back to the free credit.
 */
class RelayForwardCredit(
    /** The `DATA` frames the streams may hold together. */
    val total: Int,
) {
    companion object {
        /** A quarter of the queue is left for the other frames. */
        private const val RESERVE_DIVISOR = 4

        /** The most credit kept back for streams that open later. */
        private const val MAX_LATE_STREAMS = 8

        /**
         * The credit of a connection to a relay with [limits]: within its queue of frames
         * and, if it counts them, of bytes, each frame as large as the relay charges for the
         * largest `DATA` message this end takes.
         */
        fun of(limits: RelayLimits): RelayForwardCredit {
            val byFrames = limits.queuedFrames - limits.queuedFrames / RESERVE_DIVISOR
            val frameBytes = minOf(limits.maxMessageBytes, RelayForwardTransport.MIN_RELAY_MESSAGE_BYTES)
            val byBytes = limits.queuedBytes
                ?.let { bytes -> (bytes - bytes / RESERVE_DIVISOR) / frameBytes }
                ?.coerceAtMost(Int.MAX_VALUE.toLong())
                ?.toInt()
                ?: byFrames
            return RelayForwardCredit(minOf(byFrames, byBytes).coerceAtLeast(1))
        }
    }

    /** The credit of one stream of the room `room`. */
    class Holding internal constructor(internal val room: Any) {
        /** Granted to the peer, or handed to the stream, and not read yet. */
        internal var held = 0

        /** Handed to the stream while it waited; the stream has not taken it yet. */
        internal var handed = 0

        /** When the stream last took or read credit, by the clock its stream passes. */
        internal var activeMs: Long? = null

        internal var open = true
    }

    /** The peers in a room, and the streams open in it. */
    private class RoomCount {
        var peers = 0
        var streams = 0
    }

    private val lock = SynchronizedObject()

    private var freeCredit = total

    /** The open streams. */
    private val holdings = LinkedHashSet<Holding>()

    /** The open streams that hold none and asked for credit, in the order they asked. */
    private val waiting = LinkedHashSet<Holding>()

    private val rooms = HashMap<Any, RoomCount>()

    /**
     * Credit kept back for streams that open later: what a lone stream at
     * [RelayForwardTransport.MAX_WINDOW] leaves, but a quarter at least, and at most
     * [MAX_LATE_STREAMS]. The streams that hold all the rest may wait a long time before
     * they read and free any.
     */
    private val lateStreams = maxOf(total - RelayForwardTransport.MAX_WINDOW, total / RESERVE_DIVISOR)
        .coerceIn(0, MAX_LATE_STREAMS)

    /** The credit no stream holds. */
    val free: Int get() = synchronized(lock) { freeCredit }

    /** Opens the credit of a stream of the room [room], with none yet. */
    fun open(room: Any): Holding = synchronized(lock) {
        rooms.getOrPut(room, ::RoomCount).streams += 1
        Holding(room).also { holdings += it }
    }

    /** The stream of [holding] closed: all it held goes back. */
    fun close(holding: Holding) {
        synchronized(lock) {
            if (!holding.open) return@synchronized
            holding.open = false
            holdings -= holding
            waiting -= holding
            rooms[holding.room]?.let { count ->
                count.streams -= 1
                if (count.streams == 0 && count.peers == 0) rooms -= holding.room
            }
            val held = holding.held
            holding.held = 0
            holding.handed = 0
            give(held)
        }
    }

    /** The room [room] has [peers] other peers now; credit is kept for each that has no stream. */
    fun present(room: Any, peers: Int) {
        synchronized(lock) {
            val count = rooms.getOrPut(room, ::RoomCount)
            count.peers = peers
            if (count.streams == 0 && count.peers == 0) rooms -= room
        }
    }

    /**
     * Takes up to [wanted] credit for [holding], at [nowMs], what was handed to it included;
     * returns how much. A stream that holds none gets one whenever any is free; when none
     * is, it waits for the next that a stream reads.
     */
    fun take(holding: Holding, wanted: Int, nowMs: Long): Int = synchronized(lock) {
        if (!holding.open) return@synchronized 0
        holding.activeMs = nowMs
        var granted = holding.handed
        holding.handed = 0
        if (holding.held == 0) {
            if (freeCredit == 0) {
                waiting += holding
                return@synchronized 0
            }
            freeCredit -= 1
            holding.held += 1
            granted += 1
            waiting -= holding
        }
        val unopened = rooms.values.sumOf { (it.peers - it.streams).coerceAtLeast(0) }
        val reserve = maxOf(unopened, lateStreams)
        val spare = freeCredit - waiting.size - reserve
        // An even share of what the reserves leave, among the streams that are busy now.
        val busy = holdings.count { other ->
            other.activeMs?.let { nowMs - it < RelayForwardTransport.BUSY_GAP_MS } == true
        }
        val share = ((total - reserve) / busy.coerceAtLeast(1)).coerceAtLeast(1)
        val extra = minOf(wanted - granted, spare, share - holding.held).coerceAtLeast(0)
        freeCredit -= extra
        holding.held += extra
        granted + extra
    }

    /**
     * The stream of [holding] read [count] frames at [nowMs]: their credit goes to the
     * streams that wait first.
     */
    fun release(holding: Holding, count: Int, nowMs: Long) {
        synchronized(lock) {
            if (!holding.open) return@synchronized
            holding.activeMs = nowMs
            holding.held -= count
            give(count)
        }
    }

    /** Under the lock. */
    private fun give(count: Int) {
        repeat(count) {
            val next = waiting.firstOrNull()
            if (next == null) {
                freeCredit += 1
            } else {
                waiting -= next
                next.held += 1
                next.handed += 1
            }
        }
    }
}

/**
 * Streams between two devices over the relay's binary frames in the room of [client], for
 * when WebRTC can not connect them. The relay forwards the bytes as they are, only within
 * that room; the Noise session on top encrypts them.
 *
 * Inside a forwarded frame: `u8 type | u64 stream id | data`. The initiator repeats `OPEN`
 * until the responder answers `ACCEPT`, then both send `DATA` and end with `CLOSE`. Each
 * WebSocket message keeps its boundary, so each `DATA` frame is one stream message.
 *
 * Each end may send as many `DATA` frames as the other end gave it credit for, then waits.
 * `OPEN` and `ACCEPT` carry the first credit (`data` = `u32` count), and a reader gives
 * more with `CREDIT` (`data` = `u32` count) as it takes them. A reader takes its credit
 * from the [RelayForwardCredit] of its relay connection, so the relay never queues more
 * for a slow reader than it allows, and doesn't close its connection as a slow consumer.
 * A reader aims to give four credits at first. Its window grows by one with each message it
 * reads soon after the last, up to [MAX_WINDOW], and halves after a pause: a stream that
 * carries only a heartbeat now and then holds little. A peer that sends past its credit, or a
 * message larger than [MAX_MESSAGE_SIZE], breaks the stream.
 *
 * Streams live as long as the join of the room: a reconnect gives every peer a new relay
 * id, so [run] closes them, and a frame of a stream goes out only in its join. A
 * [RelayError.RateLimited] means the relay dropped a frame,
 * which a reliable stream can not hide, so it closes those of its join too. [run] takes
 * the events of the room in the order they happened, see [RelayClient.forwardEvents]. A
 * departure or an error closes only the streams that began before it: an initiator's as it
 * registered, a responder's with its `OPEN`.
 */
class RelayForwardTransport(
    private val client: RelayClient,
    /** Returns the relay peer id of a device, such as `RelaySignaling.relayPeerOf`. */
    private val resolveRelayPeer: (deviceId: String) -> String?,
    /** Random bytes for stream ids, such as `CryptoGenerator.seed`. */
    private val randomBytes: (Int) -> ByteArray,
    /** How long [connect] waits in all: an initiator for [run] to see the room's join, then for the other device. */
    private val connectTimeoutMs: Long = CONNECT_TIMEOUT_MS,
    /** A monotonic clock in milliseconds. */
    private val nowMs: () -> Long = monotonicMs(),
) : Transport {
    companion object {
        /** 30 seconds. */
        const val CONNECT_TIMEOUT_MS: Long = 30_000L

        /** How often an initiator repeats `OPEN`. */
        const val OPEN_RESEND_MS: Long = 2_000L

        /** A responder takes only an `OPEN` this fresh, so not one of a dead attempt. */
        private const val OPEN_FRESH_MS: Long = 2 * OPEN_RESEND_MS

        /**
         * The largest message of a stream: a whole session frame with its Noise tag. Every
         * build writes none larger; this end refuses one, so that it can count its credit
         * in messages of this size.
         */
        const val MAX_MESSAGE_SIZE: Int = FrameCodec.MAX_FRAME_SIZE + NoiseByteStream.TAG_SIZE

        /**
         * The largest forwarded `DATA` message, as the relay counts it in its queue, so the
         * smallest `maxMessageBytes` of a relay that forwards a whole session frame.
         */
        const val MIN_RELAY_MESSAGE_BYTES: Int = MAX_MESSAGE_SIZE + HEADER_SIZE + RelayCodec.FORWARD_HEADER_SIZE

        /** The most `DATA` frames a stream may have unread at the other end. */
        const val MAX_WINDOW: Int = 16

        /**
         * The window a stream opens with. A short session, such as a handshake, then needs a
         * `CREDIT` for about every second message it reads, as with a fixed window of three:
         * each `CREDIT` uses up the pace of the relay connection too.
         */
        private const val INITIAL_WINDOW = 4

        /** [RelayForwardStream.credit] of a closed stream. */
        private const val CLOSED = -1

        /** How often a reader whose peer holds no credit asks the connection for some again. */
        private const val STARVED_RETRY_MS: Long = 100L

        /**
         * A reader that takes a message this soon after the last is busy, and its window
         * grows. After a longer pause, such as between the heartbeats of a session, it halves.
         */
        internal const val BUSY_GAP_MS: Long = 2_000L

        /**
         * How long a best-effort frame may wait to leave: a `CLOSE`, or an answer of [run], which
         * holds up the events of the room meanwhile.
         */
        private const val BEST_EFFORT_TIMEOUT_MS: Long = 1_000L
    }

    override val kind: TransportKind = TransportKind.RELAY

    private val streams = MutableStateFlow<Map<StreamKey, RelayForwardStream>>(emptyMap())

    /** The latest `OPEN` of each relay peer that is not accepted yet. */
    private val opens = MutableStateFlow<Map<String, PendingOpen>>(emptyMap())

    /**
     * Held by [register] as it checks the join, claims an `OPEN` and adds the stream, and by [run]
     * as it changes the join, or the streams and `OPEN`s of a departure or a `CLOSE`: each sees
     * what the other did.
     */
    private val joinLock = SynchronizedObject()

    /**
     * The join of the room as [run] saw it last, by instance: a stream or an `OPEN` of another
     * join leads nowhere. Written by [run], under [joinLock].
     */
    private val seenJoin = MutableStateFlow<RelayState.Joined?>(null)

    /** The other peers of [seenJoin], as [run] saw them last; touched by [run] only. */
    private var seenPeers: Set<String> = emptySet()

    private data class StreamKey(val relayPeer: String, val id: Long)

    /** An `OPEN` with the [window] of credit it gives the responder, taken in the join [joined]. */
    private class PendingOpen(val id: Long, val window: Int, val receivedAt: Long, val joined: RelayState.Joined)

    /** Routes forwarded frames to their streams until cancelled: run it while the client runs. */
    suspend fun run() {
        try {
            client.forwardEvents.collect { event ->
                when (event) {
                    is RelayForwardEvent.State -> onJoin(event.joined)
                    is RelayForwardEvent.Presence -> if (event.joined === seenJoin.value) {
                        // The streams and `OPEN`s of peers that left lead nowhere. A stream to a
                        // peer not seen here yet stays. The `OPEN`s go first: a responder that
                        // claims one later finds it gone, and the stream of one claimed before closes.
                        val left = seenPeers - event.peers
                        seenPeers = event.peers
                        opens.update { map -> map.filterKeys { it in event.peers } }
                        // A stream that began after the departure is to the peer that came back.
                        closeWhere { it.key.relayPeer in left && it.since < event.revision }
                        tellPeers(event.peers)
                    }

                    is RelayForwardEvent.Error -> if (event.error == RelayError.RateLimited) {
                        closeWhere { it.joined === event.joined && it.since < event.revision }
                    }

                    is RelayForwardEvent.Forwarded -> if (event.joined === seenJoin.value) {
                        onFrame(event.frame, event.joined)
                    }
                }
            }
        } finally {
            toldCredit?.present(this, 0)
        }
    }

    /** The credit of the connection [tellPeers] last told about this room; touched by [run] only. */
    private var toldCredit: RelayForwardCredit? = null

    /** Tells the credit of the connection how many peers this room has, so it keeps credit for their streams. */
    private fun tellPeers(peers: Set<String>) {
        val credit = client.forwardCredit
        if (credit !== toldCredit) toldCredit?.present(this, 0)
        credit?.present(this, peers.size)
        toldCredit = credit
    }

    /**
     * The room joined as [now], or left its join. A new connection gave this device a new relay
     * id: the streams and `OPEN`s of another join lead nowhere. A stream that [register]s after
     * this checks the join itself.
     */
    private fun onJoin(now: RelayState.Joined?) {
        synchronized(joinLock) {
            seenJoin.value = now
            opens.update { map -> map.filterValues { it.joined === now } }
        }
        closeWhere { it.joined !== now }
        // The peers of a join follow it.
        seenPeers = emptySet()
        tellPeers(seenPeers)
    }

    /**
     * Opens a stream to the device [peerId]: the [ConnectRole.INITIATOR] asks, the
     * [ConnectRole.RESPONDER] waits for the ask. Both sides must call it.
     *
     * @throws TransportException when the device is not in the room or does not answer.
     */
    override suspend fun connect(peerId: String, role: ConnectRole): ByteStream {
        // A device that is not in the room fails at once.
        val relayPeer = resolveRelayPeer(peerId)
            ?: throw TransportException("The device is not in the relay room")
        return when (role) {
            ConnectRole.INITIATOR -> initiate(peerId)
            ConnectRole.RESPONDER -> respond(relayPeer)
        }
    }

    private suspend fun initiate(peerId: String): ByteStream {
        val id = randomBytes(STREAM_ID_BYTES).readBigEndian(0, STREAM_ID_BYTES)
        var stream: RelayForwardStream? = null
        var accepted = false
        try {
            // One deadline for all of it, the wait for the join too.
            accepted = withTimeoutOrNull(connectTimeoutMs) {
                // [run] may not have seen the room's join yet, or its reconnect: a stream of the
                // join [run] saw last would end with it.
                val joined = seenJoin.filterNotNull().first { it === client.state.value }
                // The device's relay id now: it may have a new one since [connect] began.
                val relayPeer = resolveRelayPeer(peerId)
                    ?: throw TransportException("The device left the relay room")
                val opened = register(StreamKey(relayPeer, id), joined) ?: return@withTimeoutOrNull false
                stream = opened
                val open = streamFrame(TYPE_OPEN, id, countBytes(opened.initialWindow))
                while (!opened.accepted.isCompleted) {
                    client.forward(relayPeer, open, joined)
                    withTimeoutOrNull(OPEN_RESEND_MS) { opened.accepted.await() }
                }
                // Throws if the relay connection ended instead.
                opened.accepted.await()
                true
            } ?: false
        } finally {
            val opened = stream
            if (!accepted && opened != null) {
                drop(opened)
                // The responder may have accepted it already, or may still find the open.
                withContext(NonCancellable) {
                    withTimeoutOrNull(BEST_EFFORT_TIMEOUT_MS) { forwardQuietly(opened, streamFrame(TYPE_CLOSE, id)) }
                }
            }
        }
        return stream?.takeIf { accepted } ?: throw TransportException(
            if (stream == null) "Not connected to the relay" else "The device did not accept the relay stream",
        )
    }

    private suspend fun respond(relayPeer: String): ByteStream {
        // The stream registered here, until returned. Any other way out drops it, cancellation
        // too: no [run] may be left to close it.
        var stream: RelayForwardStream? = null
        try {
            var sent = false
            // One deadline for the `OPEN` and the `ACCEPT`: the queue of the connection may be full.
            withTimeoutOrNull(connectTimeoutMs) {
                // Claims the open it saw as it registers the stream. One that went meanwhile, to a
                // departure, a `CLOSE` or a newer attempt, is not taken; the next is.
                val accepting = opens
                    .mapNotNull { map -> map[relayPeer]?.takeIf { nowMs() - it.receivedAt <= OPEN_FRESH_MS } }
                    .mapNotNull { open ->
                        register(StreamKey(relayPeer, open.id), open.joined, open)?.also { stream = it }
                    }
                    .first()
                val accept = streamFrame(TYPE_ACCEPT, accepting.key.id, countBytes(accepting.initialWindow))
                client.forward(relayPeer, accept, accepting.joined)
                sent = true
            }
            // A stream registered just as the deadline came is answered too, if its `ACCEPT` went out.
            val accepted = stream ?: throw TransportException("The device did not open a relay stream")
            if (!sent) throw TransportException("The relay stream could not be accepted in time")
            stream = null
            return accepted
        } finally {
            stream?.let(::drop)
        }
    }

    /** Handles [frame] of the join [joined], the one [run] saw last. */
    private suspend fun onFrame(frame: RelayForwardFrame, joined: RelayState.Joined) {
        val payload = frame.payload
        if (payload.size < HEADER_SIZE) return
        val type = payload[0]
        val key = StreamKey(frame.from, payload.readBigEndian(1, STREAM_ID_BYTES))
        val data = payload.copyOfRange(HEADER_SIZE, payload.size)
        // Under the lock of [register]: a responder that claims an `OPEN` sees what an `OPEN` or a
        // `CLOSE` did before, and one after sees its stream.
        val stream = synchronized(joinLock) {
            val known = streams.value[key]
            when {
                known != null -> if (type == TYPE_CLOSE) streams.update { it - key }
                type == TYPE_OPEN -> {
                    val open = PendingOpen(key.id, window = data.readCount(), receivedAt = nowMs(), joined = joined)
                    opens.update { it + (frame.from to open) }
                }
                // An attempt the initiator gave up on before it was accepted.
                type == TYPE_CLOSE -> opens.update { map ->
                    map.filterNot { (peer, open) -> peer == key.relayPeer && open.id == key.id }
                }
            }
            known
        } ?: return
        when (type) {
            // The accept crossed a repeated open, or was dropped. Best effort: the events of the
            // room wait meanwhile.
            TYPE_OPEN -> withTimeoutOrNull(BEST_EFFORT_TIMEOUT_MS) {
                forwardQuietly(stream, streamFrame(TYPE_ACCEPT, key.id, countBytes(stream.initialWindow)))
            }

            TYPE_ACCEPT -> stream.accept(data.readCount())
            TYPE_DATA -> if (!stream.deliver(data)) {
                // Sent past its credit, or more than a message: break the stream rather than hold
                // up the relay connection for it.
                drop(stream)
                withTimeoutOrNull(BEST_EFFORT_TIMEOUT_MS) { forwardQuietly(stream, streamFrame(TYPE_CLOSE, key.id)) }
            }

            TYPE_CREDIT -> stream.grant(data.readCount().toLong())
            TYPE_CLOSE -> stream.finish()
        }
    }

    /**
     * Registers the stream [key] in the join [joined], with the credit of the connection and its
     * first window, taken before [run] can see the stream. A responder's stream is accepted with
     * the credit of its [open], which it claims as it registers. Returns `null`, before anything
     * of the stream goes out, where the room is not joined, [run] saw another join since, or the
     * [open] went meanwhile.
     */
    private fun register(key: StreamKey, joined: RelayState.Joined, open: PendingOpen? = null): RelayForwardStream? {
        val pool = client.forwardCredit ?: return null
        // A responder's stream began with its `OPEN`, which [run] took before: all [run] takes later is newer.
        val since = if (open == null) client.forwardRevision else 0L
        val stream = RelayForwardStream(key, joined, since, pool, pool.open(this))
        // A repeated `OPEN` is answered with this window.
        stream.openWindow()
        open?.let { stream.accept(it.window) }
        // Under the lock of [onJoin], and of the departures and `CLOSE`s of [run]: what it handles
        // after this sees the stream.
        val registered = synchronized(joinLock) {
            val claimed = open == null || opens.value[key.relayPeer] === open
            (seenJoin.value === joined && claimed).also { current ->
                if (current) {
                    if (open != null) opens.update { it - key.relayPeer }
                    streams.update { it + (key to stream) }
                }
            }
        }
        if (!registered) stream.finish()
        return stream.takeIf { registered }
    }

    /** Forgets the [stream], then [RelayForwardStream.finish]es it. */
    private fun drop(stream: RelayForwardStream) {
        streams.update { it - stream.key }
        stream.finish()
    }

    private fun closeWhere(predicate: (RelayForwardStream) -> Boolean) {
        // Under the lock of [register]: a stream it adds meanwhile is seen here.
        val closing = synchronized(joinLock) {
            streams.value.values.filterTo(mutableSetOf(), predicate)
                .also { closing -> streams.update { map -> map.filterValues { it !in closing } } }
        }
        closing.forEach { it.finish() }
    }

    /** Forwards [payload] of [stream], in the stream's join only. */
    private suspend fun forwardQuietly(stream: RelayForwardStream, payload: ByteArray) {
        try {
            client.forward(stream.key.relayPeer, payload, stream.joined)
        } catch (expected: RelayException) {
            // The relay connection or the join is gone, and with it the stream.
        }
    }

    /**
     * One end of a relay-forwarded stream, opened in the join [joined] (by identity) after the
     * revision [since] of the room's events; it holds credit of [pool] in [holding] until it finishes.
     */
    private inner class RelayForwardStream(
        val key: StreamKey,
        val joined: RelayState.Joined,
        val since: Long,
        private val pool: RelayForwardCredit,
        private val holding: RelayForwardCredit.Holding,
    ) : ByteStream {
        val accepted = CompletableDeferred<Unit>()

        /** What the peer sent and the reader has not taken yet. */
        private val inbox = Channel<ByteArray>(Channel.UNLIMITED)

        /** `DATA` frames this end may still send, or [CLOSED]. */
        private val credit = MutableStateFlow(0)

        /** Guards the receive credit. */
        private val lock = SynchronizedObject()

        /** `DATA` frames the peer may still send to this end. */
        private var peerCredit = 0

        /** `DATA` frames that arrived and the reader has not taken. */
        private var unread = 0

        /** The credit this end aims to give the peer, see [read]. */
        private var window = INITIAL_WINDOW

        /** When the reader last took a message, by [nowMs]; at first, when the stream opened. */
        private var lastReadMs: Long = nowMs()

        private var finished = false

        /** The first credit this end gave the peer, in its `OPEN` or `ACCEPT`. */
        var initialWindow = 0
            private set

        /** Takes the first credit for the peer from the pool: the [initialWindow], to name in `OPEN` or `ACCEPT`. */
        fun openWindow() {
            synchronized(lock) {
                val grant = if (finished) 0 else pool.take(holding, window, nowMs())
                peerCredit += grant
                initialWindow = grant
            }
        }

        /** The peer accepted the stream, with [window] credit for this end. */
        fun accept(window: Int) {
            if (accepted.complete(Unit)) grant(window.toLong())
        }

        /** Takes a message from the peer; `false` when it sent past its credit, or more than a message. */
        fun deliver(bytes: ByteArray): Boolean = synchronized(lock) {
            when {
                // What arrives after this end closed is dropped.
                finished -> true
                // The credit counts each message as at most this large.
                bytes.size > MAX_MESSAGE_SIZE -> false
                peerCredit == 0 -> false
                else -> {
                    peerCredit -= 1
                    unread += 1
                    inbox.trySend(bytes)
                    true
                }
            }
        }

        /** Adds credit the peer gave; it never adds up to more than [MAX_WINDOW]. */
        fun grant(count: Long) {
            if (count <= 0L) return
            credit.update { current ->
                if (current == CLOSED) current else (current + count).coerceAtMost(MAX_WINDOW.toLong()).toInt()
            }
        }

        /** Gives the credit of this end back to the pool; once. */
        fun finish() {
            val first = synchronized(lock) {
                val first = !finished
                finished = true
                first
            }
            if (first) pool.close(holding)
            credit.value = CLOSED
            accepted.completeExceptionally(TransportException("The relay stream closed"))
            inbox.close()
        }

        override suspend fun read(): ByteArray? {
            val bytes = receive().getOrNull() ?: return null
            synchronized(lock) {
                if (!finished) {
                    unread -= 1
                    // One more while the reader is busy; half after a pause.
                    val now = nowMs()
                    pool.release(holding, 1, now)
                    val busy = now - lastReadMs < BUSY_GAP_MS
                    window = if (busy) (window + 1).coerceAtMost(MAX_WINDOW) else (window / 2).coerceAtLeast(1)
                    lastReadMs = now
                }
            }
            topUp()
            return bytes
        }

        /**
         * Waits for the next message; while the peer holds no credit, asks the pool for some
         * again, and takes what the pool handed this stream meanwhile.
         */
        private suspend fun receive(): ChannelResult<ByteArray> {
            while (true) {
                topUp()
                val starved = synchronized(lock) { !finished && peerCredit + unread == 0 }
                if (!starved) return inbox.receiveCatching()
                withTimeoutOrNull(STARVED_RETRY_MS) { inbox.receiveCatching() }?.let { return it }
            }
        }

        /** Gives the peer credit up to the window of this stream, once it holds half of it or less. */
        private suspend fun topUp() {
            val grant = synchronized(lock) {
                val held = peerCredit + unread
                if (finished || held > window / 2) {
                    0
                } else {
                    pool.take(holding, window - held, nowMs()).also { peerCredit += it }
                }
            }
            if (grant > 0) forwardQuietly(this, streamFrame(TYPE_CREDIT, key.id, countBytes(grant)))
        }

        override suspend fun write(bytes: ByteArray) {
            require(bytes.size <= MAX_MESSAGE_SIZE) { "A message is at most $MAX_MESSAGE_SIZE bytes" }
            // Waits until the peer has room for one more message, then takes it.
            do {
                val current = credit.first { it != 0 }
                if (current == CLOSED || key !in streams.value) {
                    throw TransportException("The relay stream is closed")
                }
            } while (!credit.compareAndSet(current, current - 1))
            try {
                client.forward(key.relayPeer, streamFrame(TYPE_DATA, key.id, bytes), joined)
            } catch (e: RelayException) {
                throw TransportException("The relay stream is closed", e)
            }
        }

        override suspend fun awaitWritable() {
            // The peer's reader first, then the relay connection.
            credit.first { it != 0 }
            client.awaitWritable()
        }

        override suspend fun close() {
            if (key !in streams.value) return
            drop(this)
            val close = streamFrame(TYPE_CLOSE, key.id)
            // Best effort: a queue that never drains, such as of a lost connection, holds no
            // close for good; the peer's stream times out then.
            withTimeoutOrNull(BEST_EFFORT_TIMEOUT_MS) { forwardQuietly(this@RelayForwardStream, close) }
        }
    }
}

private const val TYPE_OPEN: Byte = 1
private const val TYPE_ACCEPT: Byte = 2
private const val TYPE_DATA: Byte = 3
private const val TYPE_CLOSE: Byte = 4
private const val TYPE_CREDIT: Byte = 5

private const val STREAM_ID_BYTES = 8
private const val HEADER_SIZE = 1 + STREAM_ID_BYTES

private const val COUNT_BYTES = 4

/** Returns [count] as a big-endian `u32`. */
private fun countBytes(count: Int): ByteArray =
    ByteArray(COUNT_BYTES).apply { writeBigEndian(0, COUNT_BYTES, count.toLong()) }

/** Reads a `u32` count; a malformed one is none, and one past [Int.MAX_VALUE] is that. */
private fun ByteArray.readCount(): Int =
    if (size == COUNT_BYTES) readBigEndian(0, COUNT_BYTES).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0

/** Returns `type | id | data`, the id big-endian. */
private fun streamFrame(type: Byte, id: Long, data: ByteArray = ByteArray(0)): ByteArray {
    val out = ByteArray(HEADER_SIZE + data.size)
    out[0] = type
    out.writeBigEndian(1, STREAM_ID_BYTES, id)
    data.copyInto(out, HEADER_SIZE)
    return out
}
