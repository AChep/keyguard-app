package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.util.ReconnectBackoff
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/** An open WebSocket to the relay. */
internal interface RelayWire {
    val incoming: ReceiveChannel<Frame>

    suspend fun send(frame: Frame)

    /** Why the relay closed the WebSocket, once [incoming] ended. */
    suspend fun closeReason(): CloseReason?
}

/** Opens WebSockets to one relay. */
internal fun interface RelayDialer {
    /**
     * Opens a WebSocket, runs [session] on it and closes it. Returns what [session]
     * returned, or why the relay refused the WebSocket.
     */
    suspend fun dial(session: suspend (RelayWire) -> RelayError?): RelayError?
}

/**
 * The connections to one relay. The rooms opened through it share a WebSocket and its
 * peer id, up to the rooms per connection of the relay's welcome and at most
 * [MAX_ROOMS_PER_SOCKET]; more rooms, or a second client of the same room, open another
 * WebSocket. A WebSocket opens when its first room runs and closes when its last room
 * stops and its last seat flushed: it closes once it wrote what was queued on it, and waits
 * for the relay to close too, so the WebSocket library wrote all of it, see
 * [DRAIN_TIMEOUT_MS], or until [cutDrains]. Cancelling the hub's scope closes it at once.
 *
 * A WebSocket starts with the relay's `welcome`, which names its peer id and limits; a
 * relay this build can not use is [RelayError.Incompatible]. It joins all its rooms then,
 * and reconnects with a jittered 1 s → 60 s backoff, under the new peer id the relay
 * draws. A refused join waits out a backoff of its own room, on the same WebSocket.
 * Outgoing messages of all its rooms queue together and leave at the pace of the limits,
 * see [RelayPace]. Joins go ahead of them. The relay drops the frames of a room the
 * connection left, so the seat of a room that stops flushes: its `leave` goes after the
 * frames queued before it, and the seat counts on its WebSocket until then. A room that
 * comes back meanwhile joins right behind its own `leave`, on the same WebSocket. Frames
 * of a room that are still queued once its `leave` went out are dropped.
 * It pings the relay well within its idle timeout, see [pingIntervalMs], and reconnects
 * when the relay stops answering.
 *
 * The reader waits for the collectors of each room, so a room that is not collected holds
 * up the other rooms of its WebSocket until it stops.
 *
 * A [hold] keeps a WebSocket open with no room: the first one, or a new one if there is
 * none. Rooms opened later join it, as they join any WebSocket with room for them. The
 * pings keep its ticket alive at the relay, which takes a ticket of a connection that sent
 * a frame within five minutes. With no room, a reconnect waits out the backoff until a
 * connection gets its first pong.
 */
internal class RelayHub(
    private val dialer: RelayDialer,
    /** Runs the WebSockets; cancelling it closes them at once. */
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = monotonicMs(),
    /**
     * Whether a WebSocket that no room or hold keeps any more first flushes its seats and writes
     * what was queued on it, see [DRAIN_TIMEOUT_MS]; else it closes at once.
     */
    private val drains: Boolean = true,
) {
    companion object {
        /**
         * The most rooms this client puts on one WebSocket, whatever the relay allows: they
         * share its budgets and its frame queue.
         */
        const val MAX_ROOMS_PER_SOCKET = 16

        /**
         * The most peers a room may hold, this device included, whatever the relay allows:
         * the relay names the peers, so it could otherwise make a room hold any number.
         */
        const val MAX_PEERS_PER_ROOM = 64

        /** The longest pause between two pings. */
        const val PING_INTERVAL_MS = 20_000L

        private const val MIN_PING_INTERVAL_MS = 1_000L

        private const val PINGS_PER_IDLE_TIMEOUT = 3

        private const val MILLIS_PER_SECOND = 1_000L

        /** A welcome, or the answer to a join, the relay does not send for this long ends the connection. */
        const val JOIN_TIMEOUT_MS = 15_000L

        /**
         * The longest the seat of a room that stopped flushes before its `leave` goes, and a
         * WebSocket that no room or hold keeps any more stays open for its seats that flush, what
         * was queued on it and the relay's answer to its close. Then it is cut, and its close
         * gets [CLOSE_TIMEOUT_MS] more: the end of a native link waits for both, within its own 3 s.
         */
        const val DRAIN_TIMEOUT_MS = 2_000L

        /** How long the close frame of a WebSocket that is cut may take to leave, see [RelayDialer]. */
        const val CLOSE_TIMEOUT_MS = 500L

        /** The close of a WebSocket that no room or hold keeps any more. */
        private val NORMAL_CLOSURE = CloseReason(CloseReason.Codes.NORMAL, "")

        private const val CLOSE_IDLE: Short = 1000
        private const val CLOSE_POLICY: Short = 1008
        private const val CLOSE_TOO_BIG: Short = 1009
        private const val CLOSE_TRY_AGAIN: Short = 1013

        /** The errors that refuse a join when they name a room. */
        private val JOIN_REFUSALS = setOf(
            RelayError.RoomFull,
            RelayError.RateLimited,
            RelayError.TooManyRooms,
        )

        /** The errors after which the relay closes the connection. */
        private val CLOSING_ERRORS = setOf(
            RelayError.Unauthorized,
            RelayError.BadFrame,
            RelayError.FrameTooBig,
        )

        /**
         * How often a connection pings a relay with [limits]: three times per idle timeout,
         * at most every [PING_INTERVAL_MS]. No frame for two and a half times as long, pongs
         * included, ends the connection.
         */
        fun pingIntervalMs(limits: RelayLimits): Long =
            (limits.idleSeconds * MILLIS_PER_SECOND / PINGS_PER_IDLE_TIMEOUT)
                .coerceIn(MIN_PING_INTERVAL_MS, PING_INTERVAL_MS)

        /** Pings in a row the relay may leave unanswered, and half of the next one. */
        private const val PINGS_PER_SILENCE = 2.5

        /** No frame for this long, pongs included, ends a connection that pings every [pingIntervalMs]. */
        fun silenceTimeoutMs(pingIntervalMs: Long): Long = (pingIntervalMs * PINGS_PER_SILENCE).toLong()
    }

    /** Guards the state of every socket, link and seat, and the placement of the clients. */
    private val lock = SynchronizedObject()

    private val sockets = mutableListOf<Socket>()

    /** The seats that flush, and the sockets that write what was queued on them before they close. */
    private val draining = MutableStateFlow(0)

    /** Returns a connection to the room [room]; it joins once it runs. */
    fun open(room: String): KeyguardRelayConnection {
        val client = RelayRoomClient(room, lock)
        return KeyguardRelayConnection(
            client = client,
            run = { keep(client) },
        )
    }

    /**
     * Suspends until no seat flushes and every WebSocket that no room or hold keeps any more
     * closed: each wrote what was queued on it, gave up after [DRAIN_TIMEOUT_MS], or was cut.
     */
    suspend fun awaitDrained() {
        draining.first { it == 0 }
    }

    /** Completed under the lock, by [cutDrains]. */
    private val drainsCut = CompletableDeferred<Unit>()

    /** Whether a socket that no room or hold keeps any more drains first: the hub [drains], uncut. */
    private val drainsNow: Boolean get() = drains && !drainsCut.isCompleted

    /**
     * Cuts the drains, now and later: the seat of a room that stopped leaves at once, and what
     * it queued is dropped; a WebSocket that no room or hold keeps any more closes at once, one
     * that drains too. The rooms and holds that run keep their WebSockets.
     */
    fun cutDrains() {
        // Under the lock: a socket that goes idle sees the cut, or the cut sees its deadline.
        synchronized(lock) { drainsCut.complete(Unit) }
    }

    /** Returns a connection held with no room; it connects once it runs. */
    fun hold(): KeyguardRelayHold {
        val holder = RelayHolder()
        return KeyguardRelayHold(
            state = holder.state,
            run = { keep(holder) },
        )
    }

    /**
     * Has each WebSocket that waits to connect again dial now, once: its back-off goes on from
     * where it was. Leaves alone one that dials already, or that is open.
     */
    fun wake() {
        synchronized(lock) { sockets.forEach { it.wakeUp() } }
    }

    /**
     * Keeps the WebSocket of [holder] open until cancelled.
     *
     * @throws IllegalStateException if its run runs already: the cancel of one would end
     * the other's hold.
     */
    private suspend fun keep(holder: RelayHolder): Nothing {
        synchronized(lock) {
            check(!holder.running) { "The hold runs already" }
            holder.running = true
            (sockets.firstOrNull() ?: newSocket()).hold(holder)
        }
        try {
            awaitCancellation()
        } finally {
            synchronized(lock) {
                sockets.firstOrNull { holder in it.holders }?.release(holder)
                holder.stateSink.value = RelayHoldState.Disconnected(null)
                holder.running = false
            }
        }
    }

    /** Keeps [client] in its room until cancelled. */
    private suspend fun keep(client: RelayRoomClient): Nothing {
        synchronized(lock) {
            client.attached = Job()
            place(client)
        }
        try {
            awaitCancellation()
        } finally {
            synchronized(lock) {
                sockets.firstOrNull { it.clients[client.room] === client }?.remove(client)
                client.disconnect(RelayState.Disconnected(null))
                client.attached.complete()
            }
        }
    }

    /**
     * Puts [client] on a socket that has room for it, opening one if none has; under [lock].
     * A room whose seat still flushes on a socket goes back to it, behind its own `leave`.
     */
    private fun place(client: RelayRoomClient) {
        val room = client.room
        val socket = sockets.firstOrNull { it.rejoins(room) }
            ?: sockets.firstOrNull { it.accepts(room) }
            ?: newSocket()
        socket.add(client)
    }

    /** Opens a socket; under [lock]. */
    private fun newSocket(): Socket = Socket().also { socket ->
        sockets += socket
        socket.job = scope.launch { socket.run() }
    }

    private fun closeError(reason: CloseReason?): RelayError = when (reason?.code) {
        CLOSE_IDLE -> RelayError.Timeout
        CLOSE_POLICY -> RelayError.BadFrame
        CLOSE_TOO_BIG -> RelayError.FrameTooBig
        CLOSE_TRY_AGAIN -> RelayError.SlowConsumer
        else -> RelayError.Network
    }

    /** One WebSocket, reconnected while it has rooms or holds; its state is under [lock]. */
    @Suppress("TooManyFunctions") // Its rooms, its holds and its connections.
    private inner class Socket {
        /** The rooms of this socket, by room id. */
        val clients = mutableMapOf<String, RelayRoomClient>()

        /** The holds that keep this socket open with no room. */
        val holders = mutableSetOf<RelayHolder>()

        /** The state of the open connection, once welcomed, for its [holders]. */
        private var opened: RelayHoldState.Open? = null

        /** The rooms the relay lets one connection join. */
        var capacity = MAX_ROOMS_PER_SOCKET

        /** The open connection. */
        var link: Link? = null

        var job: Job? = null

        /** Spaces the connections; reset by a join. */
        val backoff = ReconnectBackoff()

        /** Cuts the wait for the next connection short. */
        private val wake = Channel<Unit>(Channel.CONFLATED)

        /** Set while the wait for the next connection runs. */
        private var waiting = false

        /**
         * Set once neither a room, a hold nor a seat that flushes keeps the socket: it ends with
         * its connection.
         */
        private var closing = false

        /**
         * Cuts the socket [DRAIN_TIMEOUT_MS] after neither a room nor a hold kept it any more; a
         * room or hold that takes it meanwhile stops it.
         */
        private var deadline: Job? = null

        /** Whether the seat of [room] flushes here: it joins again right behind that `leave`. */
        fun rejoins(room: String): Boolean = room in link?.flushing.orEmpty() && room !in clients

        /** A seat that flushes counts: the relay counts it until its `leave`. */
        fun accepts(room: String): Boolean {
            val flushing = link?.flushing.orEmpty()
            return clients.size + flushing.count { it !in clients } < capacity && room !in clients
        }

        fun add(client: RelayRoomClient) {
            clients[client.room] = client
            keepOpen()
            val link = link
            if (link != null) {
                link.join(client)
            } else {
                client.setState(RelayState.Connecting)
                // A new room does not wait out the backoff of a failed connection.
                wake.trySend(Unit)
            }
        }

        fun remove(client: RelayRoomClient) {
            clients.remove(client.room)
            link?.leave(client.room)
            closeIfIdle()
        }

        fun hold(holder: RelayHolder) {
            holders += holder
            keepOpen()
            holder.stateSink.value = opened ?: RelayHoldState.Connecting
            // A hold does not wait out the backoff of a failed connection.
            if (link == null) wake.trySend(Unit)
        }

        /** Cuts the wait for the next connection short, if one runs, see [RelayHub.wake]. */
        fun wakeUp() {
            if (!waiting) return
            waiting = false
            connecting()
            wake.trySend(Unit)
        }

        /** Tells the rooms and holds that a connection is on its way. */
        private fun connecting() {
            clients.values.forEach { it.setState(RelayState.Connecting) }
            holders.forEach { it.stateSink.value = RelayHoldState.Connecting }
        }

        fun release(holder: RelayHolder) {
            holders -= holder
            closeIfIdle()
        }

        /** A room or hold takes the socket: the release before it no longer bounds it. */
        private fun keepOpen() {
            deadline?.cancel()
            deadline = null
        }

        /**
         * Closes the socket once neither a room nor a hold keeps it. Where the hub [drains], its
         * seats that flush keep it open and it still takes rooms and holds. Once none
         * is left, new rooms go to other sockets, and its connection writes what was queued on it
         * and closes, see [Link.drain]. The bound runs outside the connection from that release,
         * so it holds until the dial returned, the WebSocket library's cleanup included. Once the
         * drains are cut ([cutDrains]), the socket closes at once.
         */
        fun closeIfIdle() {
            if (closing || clients.isNotEmpty() || holders.isNotEmpty()) return
            val link = link
            val job = job
            if (!drainsNow || link == null || job == null) {
                closing = true
                sockets -= this
                deadline?.cancel()
                job?.cancel()
                return
            }
            if (deadline == null) {
                val timer = scope.launch {
                    delay(DRAIN_TIMEOUT_MS)
                    synchronized(lock) {
                        // A room or hold that took the socket meanwhile cancelled this, under the lock.
                        ensureActive()
                        if (!closing) close(link)
                    }
                    job.cancel()
                }
                // A cut of the drains is the deadline, now: under the lock, in the thread that cuts.
                val cut = drainsCut.invokeOnCompletion {
                    if (timer.isActive) {
                        if (!closing) close(link)
                        timer.cancel()
                        job.cancel()
                    }
                }
                timer.invokeOnCompletion { cut.dispose() }
                deadline = timer
            }
            if (link.flushing.isEmpty()) close(link)
        }

        /**
         * Takes no more rooms or holds, and closes [link] once it wrote what was queued on it; a
         * [broken] link writes nothing more. The socket counts as draining until its job is over.
         */
        private fun close(link: Link, broken: Boolean = false) {
            closing = true
            sockets -= this
            draining.update { it + 1 }
            val deadline = deadline
            job?.invokeOnCompletion {
                deadline?.cancel()
                draining.update { it - 1 }
            }
            if (!broken) link.drain()
        }

        /** Tells the [holders] of the connection in [state]. */
        fun announce(state: RelayHoldState.Open?) {
            opened = state
            if (state != null) holders.forEach { it.stateSink.value = state }
        }

        /** A connection with holds proved it works: the next one need not wait. */
        fun answered() {
            if (holders.isNotEmpty()) backoff.reset()
        }

        /** Takes the rooms per connection of [limits]; the rooms over it move to other sockets. */
        fun adopt(limits: RelayLimits) {
            capacity = limits.roomsPerConnection.coerceAtMost(MAX_ROOMS_PER_SOCKET)
            clients.values.drop(capacity).forEach { client ->
                remove(client)
                place(client)
            }
        }

        suspend fun run() {
            while (true) {
                val error = connectOnce()
                val ended = synchronized(lock) {
                    clients.values.forEach { it.disconnect(RelayState.Disconnected(error)) }
                    holders.forEach { it.stateSink.value = RelayHoldState.Disconnected(error) }
                    // A connection that ends while the socket closes ends the socket.
                    closeIfIdle()
                    waiting = !closing
                    closing
                }
                if (ended) return
                withTimeoutOrNull(backoff.nextDelayMs()) { wake.receive() }
            }
        }

        /** Runs one connection; returns why it ended. */
        private suspend fun connectOnce(): RelayError? {
            synchronized(lock) {
                // Together: a wake that came as the wait ran out is for this connection.
                waiting = false
                wake.tryReceive()
                connecting()
            }
            // ktor may end a broken session with a CancellationException of its own.
            return runCatchingUnlessCancelled {
                dialer.dial { wire -> session(wire) }
            }.getOrElse { e ->
                (e as? RelayException)?.error ?: RelayError.Network
            }
        }

        private suspend fun session(wire: RelayWire): RelayError? {
            val welcome = when (val greeting = greet(wire)) {
                is Greeting.Welcomed -> greeting.welcome
                is Greeting.Refused -> return greeting.error
            }
            val limits = welcome.limits
            val outbox = RelayOutbox()
            try {
                return coroutineScope {
                    val link = Link(
                        socket = this@Socket,
                        self = welcome.peer,
                        limits = limits,
                        outbox = outbox,
                        credit = RelayForwardCredit.of(limits),
                        sessionScope = this,
                    )
                    val reader = Reader(this@Socket, link)
                    val bucket = TokenBucket(RelayPace.of(limits), nowMs)
                    val pingIntervalMs = pingIntervalMs(limits)
                    val silenceTimeoutMs = silenceTimeoutMs(pingIntervalMs)
                    launch { link.write(wire, bucket) }
                    // Apart from the pings: a ping waits for room in the outbox, silence does not.
                    launch {
                        while (true) {
                            delay(pingIntervalMs)
                            if (nowMs() - reader.lastFrameAt > silenceTimeoutMs) {
                                throw RelayException(RelayError.Timeout)
                            }
                        }
                    }
                    launch {
                        while (true) {
                            delay(pingIntervalMs)
                            outbox.send(Frame.Text(RelayCodec.PING))
                        }
                    }
                    synchronized(lock) {
                        adopt(limits)
                        this@Socket.link = link
                        announce(RelayHoldState.Open(welcome.peer, welcome.ticket, limits))
                        clients.values.forEach(link::join)
                    }
                    try {
                        reader.read(wire)
                    } finally {
                        synchronized(lock) {
                            this@Socket.link = null
                            announce(null)
                            clients.values.forEach { it.lane = null }
                            // Only seats that flush kept the socket: it ends with the connection, and
                            // takes no new room. The drain counts it before its seats stop counting.
                            if (!closing && clients.isEmpty() && holders.isEmpty()) close(link, broken = true)
                            link.end()
                        }
                        coroutineContext.cancelChildren()
                    }
                }
            } finally {
                // Only now: the writer and the ping are done with it. A send that waits for
                // room, of a caller outside the rooms, fails.
                outbox.cancel()
            }
        }

        /** Reads the `welcome` the relay sends first; anything else first ends the connection. */
        private suspend fun greet(wire: RelayWire): Greeting = withTimeoutOrNull(JOIN_TIMEOUT_MS) {
            for (frame in wire.incoming) {
                val first = when (frame) {
                    is Frame.Text -> RelayCodec.decodeText(frame.readText())
                    is Frame.Binary -> null
                    else -> continue
                }
                return@withTimeoutOrNull when {
                    first is RelayServerFrame.Welcome && first.isCompatible -> Greeting.Welcomed(first)
                    // Without the token, the relay says so and closes the connection.
                    first is RelayServerFrame.Err -> Greeting.Refused(first.error)
                    else -> Greeting.Refused(RelayError.Incompatible)
                }
            }
            Greeting.Refused(closeError(wire.closeReason()))
        } ?: Greeting.Refused(RelayError.Timeout)
    }

    /** How the first frame of a connection went. */
    private sealed interface Greeting {
        class Welcomed(val welcome: RelayServerFrame.Welcome) : Greeting

        class Refused(val error: RelayError) : Greeting
    }

    /**
     * A room of a [Link]: joined, waiting for the answer to its join, or, where the room's old
     * seat still flushes, for that seat's `leave`, see [Link.leave].
     */
    private class Seat(
        val client: RelayRoomClient,
        val lane: RelayOutbox.Lane,
    ) {
        var joined = false
    }

    /** One connection of a [Socket]: its peer id, its queues and its seats; under [lock]. */
    @Suppress("TooManyFunctions") // Its seats, their joins and flushes, and its writes.
    private inner class Link(
        val socket: Socket,
        /** The peer id the relay drew for this connection. */
        val self: String,
        val limits: RelayLimits,
        val outbox: RelayOutbox,
        val credit: RelayForwardCredit,
        /** The scope of the connection; its timers end with it. */
        private val sessionScope: CoroutineScope,
    ) {
        /** The most other peers a room of this connection holds, see [MAX_PEERS_PER_ROOM]. */
        val maxOtherPeers: Int = limits.peersPerRoom.coerceIn(2, MAX_PEERS_PER_ROOM) - 1

        /** Joins and leaves; they go out ahead of [outbox]. */
        private val control = Channel<Frame>(Channel.UNLIMITED)

        /** The seat of each room that joined or asked to. */
        private val seats = mutableMapOf<String, Seat>()

        /** Per room, the answers to skip: those to the joins of clients that left since. */
        private val abandoned = mutableMapOf<String, Int>()

        /** The rooms that left and whose seat flushes: its `leave` waits, see [leave]. */
        private val flushingRooms = mutableSetOf<String>()

        /** The rooms whose seat flushes; the relay counts each until its `leave`. */
        val flushing: Set<String> get() = flushingRooms

        /** Joins [client]. A room whose old seat still flushes joins right behind that seat's `leave`. */
        fun join(client: RelayRoomClient) {
            val room = client.room
            if (room in seats) return
            val seat = Seat(client, lane = RelayOutbox.Lane(outbox))
            seats[room] = seat
            if (room !in flushingRooms) queueJoin(room, seat)
            client.setState(RelayState.Connecting)
        }

        /** Queues the join of [seat]; its timer starts now. */
        private fun queueJoin(room: String, seat: Seat) {
            control.trySend(Frame.Text(RelayCodec.join(room)))
            sessionScope.launch {
                delay(JOIN_TIMEOUT_MS)
                // The relay answers joins in order, so it stopped answering.
                val unanswered = synchronized(lock) { seats[room] === seat && !seat.joined }
                if (unanswered) throw RelayException(RelayError.Timeout)
            }
        }

        /** Joins [client] again after [delayMs], if it is still here and not joined. */
        fun rejoin(client: RelayRoomClient, delayMs: Long) {
            sessionScope.launch {
                delay(delayMs)
                synchronized(lock) {
                    if (socket.link === this@Link && socket.clients[client.room] === client) join(client)
                }
            }
        }

        /**
         * Leaves [room]. A joined room's seat flushes, see [flush]. A room whose join was never
         * answered queued nothing, and leaves at once; one whose join waits for the `leave` of
         * its old seat asked for nothing.
         */
        fun leave(room: String) {
            val seat = seats.remove(room) ?: return
            when {
                room in flushingRooms -> Unit
                seat.joined -> flush(room, seat)
                else -> {
                    abandoned[room] = (abandoned[room] ?: 0) + 1
                    control.trySend(Frame.Text(RelayCodec.leave(room)))
                }
            }
        }

        /**
         * The relay drops the frames of a room the connection left, so the `leave` of [seat]
         * waits until the writer reached the frames queued before it, for [DRAIN_TIMEOUT_MS] at
         * most, or until [cutDrains]; the frames of the seat still queued then are dropped. The
         * room joins again right behind it, if it came back meanwhile.
         */
        private fun flush(room: String, seat: Seat) {
            flushingRooms += room
            draining.update { it + 1 }
            sessionScope.launch {
                withTimeoutOrNull(DRAIN_TIMEOUT_MS) {
                    // A cut of the drains ends the wait at once.
                    val reached = launch { outbox.reach(RelayOutbox.Barrier(closes = false)) }
                    select {
                        reached.onJoin { }
                        drainsCut.onAwait { }
                    }
                    reached.cancel()
                }
                synchronized(lock) {
                    // The connection ended first: so did the seat.
                    if (!flushingRooms.remove(room)) return@synchronized
                    seat.lane.left = true
                    control.trySend(Frame.Text(RelayCodec.leave(room)))
                    seats[room]?.let { queueJoin(room, it) }
                    socket.closeIfIdle()
                    draining.update { it - 1 }
                }
            }
        }

        /** The connection ended: so did the seats that flush. */
        fun end() {
            draining.update { it - flushingRooms.size }
            flushingRooms.clear()
        }

        /**
         * Writes what was queued on the connection and closes it; the relay's close then ends
         * the connection: by then the WebSocket library wrote all of it. The close leaves every
         * room: a seat that still flushes at the bound needs no `leave`. Its socket bounds the
         * wait, see [Socket.closeIfIdle].
         */
        fun drain() {
            sessionScope.launch { outbox.reach(RelayOutbox.Barrier(closes = true)) }
        }

        /**
         * Takes the answer to the oldest unanswered join of [room]: returns the seat that
         * waits for it, or `null` if its client left.
         */
        fun answer(room: String): Seat? {
            val skip = abandoned[room] ?: 0
            when {
                skip > 1 -> abandoned[room] = skip - 1
                skip == 1 -> abandoned -= room
            }
            return seats[room]?.takeIf { skip == 0 && !it.joined }
        }

        /** Frees the seat of a refused join. */
        fun vacate(room: String) {
            seats -= room
        }

        fun joinedClient(room: String): RelayRoomClient? = seats[room]?.takeIf { it.joined }?.client

        /** The rooms that joined. */
        val joinedCount: Int get() = seats.values.count { it.joined }

        /** Writes the joins and leaves, then the outbox, at the pace; returns once it closed the connection. */
        suspend fun write(wire: RelayWire, bucket: TokenBucket) {
            while (true) {
                val closed = select {
                    control.onReceive { frame ->
                        send(wire, bucket, frame)
                        false
                    }
                    outbox.items.onReceive { item -> write(wire, bucket, item) }
                }
                if (closed) return
            }
        }

        /** Writes [item] of the outbox; returns whether it closed the connection. */
        private suspend fun write(
            wire: RelayWire,
            bucket: TokenBucket,
            item: Any,
        ): Boolean {
            if (item is RelayOutbox.Barrier) {
                // It costs no token: the pace counts the frames that reach the relay.
                if (item.closes) wire.send(Frame.Close(NORMAL_CLOSURE))
                item.reached.complete(Unit)
                return item.closes
            }
            val entry = item as RelayOutbox.Entry
            // The frames of a room whose `leave` went out would reach the room it joins next.
            if (entry.lane?.left != true) send(wire, bucket, entry.frame)
            outbox.wrote()
            return false
        }

        /**
         * Sends [frame] at the pace. The pace may take no suspension, so a cut while it was worked
         * out is checked before the send: past it, the frame is the WebSocket library's.
         */
        private suspend fun send(
            wire: RelayWire,
            bucket: TokenBucket,
            frame: Frame,
        ) {
            bucket.acquire(frame.data.size)
            currentCoroutineContext().ensureActive()
            wire.send(frame)
        }
    }

    /** Reads the frames of one [Link]. */
    private inner class Reader(
        private val socket: Socket,
        private val link: Link,
    ) {
        @Volatile
        var lastFrameAt = nowMs()
            private set

        /** The error the relay sent before it closed the connection. */
        private var closingError: RelayError? = null

        /** Reads until the connection ends; returns why it did. */
        suspend fun read(wire: RelayWire): RelayError? {
            for (frame in wire.incoming) {
                lastFrameAt = nowMs()
                when (frame) {
                    is Frame.Text -> onText(frame.readText())
                    // The codec copies out what it keeps.
                    is Frame.Binary -> RelayCodec.decodeBinary(frame.data)?.let { onForward(it) }
                    else -> Unit
                }
            }
            return closingError ?: closeError(wire.closeReason())
        }

        /** Handles one text frame; a frame this build does not know is ignored. */
        private suspend fun onText(text: String) {
            when (val frame = RelayCodec.decodeText(text)) {
                is RelayServerFrame.Joined -> synchronized(lock) { onJoined(frame) }
                is RelayServerFrame.Presence -> synchronized(lock) {
                    link.joinedClient(frame.room)?.updatePresence { peers ->
                        when {
                            !frame.joined -> peers - frame.peer
                            // A room never holds more peers than the relay said it would.
                            frame.peer in peers || peers.size >= link.maxOtherPeers -> peers
                            else -> peers + frame.peer
                        }
                    }
                }

                is RelayServerFrame.Msg -> synchronized(lock) { link.joinedClient(frame.room) }
                    ?.deliver(frame.message)

                is RelayServerFrame.Err -> onError(frame.error, frame.room)
                RelayServerFrame.Pong -> synchronized(lock) { socket.answered() }
                // Only the first frame is a welcome.
                is RelayServerFrame.Welcome,
                null,
                -> Unit
            }
        }

        /**
         * Hands [frame] to the room it names, if its sender is in that room. A peer id is
         * unique only within a room, so a frame never reaches another room.
         */
        private suspend fun onForward(frame: RelayForwardFrame) {
            // The frame belongs to the join it arrived in, whenever the room takes it.
            val delivery = synchronized(lock) {
                val client = link.joinedClient(frame.room)?.takeIf { frame.from in it.presence.value }
                client?.joined?.let { joined -> client to RelayForwardEvent.Forwarded(joined, frame) }
            }
            delivery?.let { (client, event) -> client.deliver(event) }
        }

        private fun onJoined(frame: RelayServerFrame.Joined) {
            val seat = link.answer(frame.room) ?: return
            seat.joined = true
            val client = seat.client
            // The join and the peers first: the frames of the room follow.
            client.lane = seat.lane
            client.credit = link.credit
            client.join(
                state = RelayState.Joined(link.self, frame.ticket, link.limits),
                peers = frame.peers.take(link.maxOtherPeers).toSet(),
            )
            client.backoff.reset()
            socket.backoff.reset()
        }

        private fun onError(error: RelayError, room: String?) {
            if (error in CLOSING_ERRORS) closingError = error
            synchronized(lock) {
                when {
                    room == null -> socket.clients.values.forEach { it.report(error) }
                    error in JOIN_REFUSALS -> onRefused(error, room)
                    else -> socket.clients[room]?.report(error)
                }
            }
        }

        /**
         * Handles the refusal of a join of [room]. A full relay, or an address in as many
         * rooms as the relay allows, is no reason for another WebSocket: the room waits out
         * a backoff on this one.
         */
        private fun onRefused(error: RelayError, room: String) {
            val client = link.answer(room)?.client ?: return
            link.vacate(room)
            client.report(error)
            // A seat that flushes counts until its `leave`.
            val seated = link.joinedCount + link.flushing.size
            if (error == RelayError.TooManyRooms && seated > 0) {
                // The relay allows fewer rooms per connection than it said: the rest move.
                socket.capacity = seated
                socket.remove(client)
                place(client)
            } else {
                client.disconnect(RelayState.Disconnected(error))
                link.rejoin(client, client.backoff.nextDelayMs())
            }
        }
    }
}

/** A hold of a [RelayHub]: a connection kept open with no room. Its state is written under the hub's lock. */
internal class RelayHolder {
    val stateSink = MutableStateFlow<RelayHoldState>(RelayHoldState.Disconnected(null))

    /** Whether its run runs; one at a time, under the hub's lock. */
    var running = false

    val state: StateFlow<RelayHoldState> = stateSink.asStateFlow()
}

/** The outgoing queue of one connection, shared by its rooms, with [Barrier]s among its frames. */
internal class RelayOutbox {
    private companion object {
        const val CAPACITY = 32

        /** [awaitWritable] returns once fewer frames than this wait. */
        const val LOW_WATER = 8
    }

    /**
     * The frames of one room's seat on the connection: once [left], the `leave` of that seat
     * went out, and the writer drops what of them is still queued.
     */
    class Lane(val outbox: RelayOutbox) {
        @Volatile
        var left = false

        suspend fun send(frame: Frame) = outbox.send(frame, this)
    }

    /** A frame of the queue, of the [lane] of a room, if any. */
    class Entry(val frame: Frame, val lane: Lane?)

    /** A place in the queue: the writer reaches it once it wrote the frames queued before it. */
    class Barrier(
        /** Whether the writer closes the connection there, and writes nothing more. */
        val closes: Boolean,
    ) {
        val reached = CompletableDeferred<Unit>()
    }

    /** The frames sent and not yet written. */
    val queued = MutableStateFlow(0)

    /**
     * The [Entry]s and the [Barrier]s, in order. A frame that never reaches the writer, such as
     * one of a cancelled [send], is not queued; a barrier that never does is reached, as
     * nothing queued before it will be written any more.
     */
    val items = Channel<Any>(CAPACITY) { item ->
        if (item is Barrier) {
            item.reached.complete(Unit)
        } else {
            queued.update { n -> (n - 1).coerceAtLeast(0) }
        }
    }

    /**
     * Queues [frame], of the [lane] of a room, if any.
     *
     * @throws RelayException [RelayError.NotConnected] where the connection ended, also while
     * the frame waited for room.
     */
    suspend fun send(frame: Frame, lane: Lane? = null) {
        queued.update { it + 1 }
        try {
            items.send(Entry(frame, lane))
        } catch (e: ClosedSendChannelException) {
            throw RelayException(RelayError.NotConnected, e)
        } catch (e: CancellationException) {
            // The connection ended and cancelled the queue, unless the caller was cancelled.
            currentCoroutineContext().ensureActive()
            throw RelayException(RelayError.NotConnected, e)
        }
    }

    suspend fun awaitWritable() {
        queued.first { it < LOW_WATER }
    }

    /** The writer wrote a frame of [items]. */
    fun wrote() {
        queued.update { it - 1 }
    }

    /** Queues [barrier] behind every frame queued so far, and waits until the writer reached it. */
    suspend fun reach(barrier: Barrier) {
        items.send(barrier)
        barrier.reached.await()
    }

    /** Ends the queue as its connection ends: what it holds is dropped, and a [send] that waits fails. */
    fun cancel() {
        items.cancel()
        queued.value = 0
    }
}

/** A [RelayClient] for one room of a [RelayHub]. Its state is written under the hub's [lock]. */
internal class RelayRoomClient(
    /** The 64-hex room id. */
    val room: String,
    private val lock: SynchronizedObject,
) : RelayClient {
    private companion object {
        const val INBOUND_CAPACITY = 64

        const val ERROR_BUFFER = 16
    }

    private val stateSink = MutableStateFlow<RelayState>(RelayState.Disconnected(null))
    private val presenceSink = MutableStateFlow(emptySet<String>())
    private val messageChannel = Channel<RelayMessage>(INBOUND_CAPACITY)
    private val errorSink = MutableSharedFlow<RelayError>(
        extraBufferCapacity = ERROR_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * The events of [forwardEvents], in the order the hub wrote them, under its lock; a frame
     * holds one of [framePermits] until collected.
     */
    private val events = Channel<RelayForwardEvent>(Channel.UNLIMITED)

    /** One for each frame of [events] not collected yet: the reader waits once all are taken. */
    private val framePermits = Channel<Unit>(INBOUND_CAPACITY)

    /** Signalled as the collector takes a frame: a reader that waits for a permit tries again. */
    private val frameTaken = Channel<Unit>(Channel.CONFLATED)

    /** See [forwardRevision]; taken under the lock, with the event. */
    @Volatile
    private var revision = 0L

    /** Spaces the joins the relay refused; reset by a join. */
    val backoff = ReconnectBackoff()

    /** The frames of this room on the connection it is joined on. */
    @Volatile
    var lane: RelayOutbox.Lane? = null

    /** The forwarding credit of the connection this room is joined on. */
    @Volatile
    var credit: RelayForwardCredit? = null

    /** Completes when `run` stops. */
    @Volatile
    var attached: CompletableJob = Job().apply { complete() }

    override val state: StateFlow<RelayState> = stateSink.asStateFlow()

    override val presence: StateFlow<Set<String>> = presenceSink.asStateFlow()

    override val messages: Flow<RelayMessage> = messageChannel.receiveAsFlow()

    override val forwardEvents: Flow<RelayForwardEvent> = events.receiveAsFlow().onEach { event ->
        if (event is RelayForwardEvent.Forwarded) {
            framePermits.tryReceive()
            frameTaken.trySend(Unit)
        }
    }

    override val errors: SharedFlow<RelayError> = errorSink.asSharedFlow()

    override val forwardRevision: Long get() = revision

    override val forwardCredit: RelayForwardCredit? get() = credit

    /** The join of the room now, by instance; `null` while not joined. */
    val joined: RelayState.Joined? get() = stateSink.value as? RelayState.Joined

    /** The largest message the relay of the current connection takes. */
    private val maxMessageBytes: Int
        get() = joined?.limits?.maxMessageBytes ?: RelayCodec.MAX_MESSAGE_BYTES

    override suspend fun publish(to: String, data: ByteArray) {
        require(to == RelayCodec.BROADCAST || RelayCodec.isPeerId(to)) { "Not a relay peer id" }
        val text = RelayCodec.pub(room, to, data)
        // The frame is ASCII: a character is a byte.
        if (text.length > maxMessageBytes) throw RelayException(RelayError.FrameTooBig)
        enqueue(Frame.Text(text))
    }

    override suspend fun forward(to: String, payload: ByteArray, joined: RelayState.Joined?) {
        require(RelayCodec.isPeerId(to)) { "Not a relay peer id" }
        if (payload.size > maxMessageBytes - RelayCodec.FORWARD_HEADER_SIZE) {
            throw RelayException(RelayError.FrameTooBig)
        }
        enqueue(Frame.Binary(true, RelayCodec.forward(room, to, payload)), joined)
    }

    override suspend fun awaitWritable() {
        lane?.outbox?.awaitWritable()
    }

    /** Queues [frame] on the lane of the room, in the join [join] only, where given. */
    private suspend fun enqueue(frame: Frame, join: RelayState.Joined? = null) {
        // The lane with the join it belongs to: a frame of a join the room left goes nowhere else.
        val current = synchronized(lock) { lane?.takeIf { join == null || join === joined } }
            ?: throw RelayException(RelayError.NotConnected)
        current.send(frame)
    }

    /** Sets the state of the room; [forwardEvents] hears of a change. */
    fun setState(state: RelayState) {
        if (stateSink.value == state) return
        stateSink.value = state
        events.trySend(RelayForwardEvent.State(state))
    }

    /** The room joined as [state], with the other peers [peers]; the peers are set first. */
    fun join(state: RelayState.Joined, peers: Set<String>) {
        presenceSink.value = peers
        setState(state)
        joined?.let { events.trySend(RelayForwardEvent.Presence(it, peers, ++revision)) }
    }

    /** Changes the other peers of the join; [forwardEvents] hears of a change. */
    fun updatePresence(transform: (Set<String>) -> Set<String>) {
        val peers = transform(presenceSink.value)
        if (peers == presenceSink.value) return
        presenceSink.value = peers
        joined?.let { events.trySend(RelayForwardEvent.Presence(it, peers, ++revision)) }
    }

    /** The relay reported [error] for this room, in the join of the room now. */
    fun report(error: RelayError) {
        errorSink.tryEmit(error)
        events.trySend(RelayForwardEvent.Error(joined, error, ++revision))
    }

    /** Marks the room not joined, with [state]. */
    fun disconnect(state: RelayState) {
        lane = null
        credit = null
        presenceSink.value = emptySet()
        setState(state)
    }

    /** Waits for room for [message], unless `run` stops first and the message is dropped. */
    suspend fun deliver(message: RelayMessage) {
        select {
            messageChannel.onSend(message) {}
            attached.onJoin {}
        }
    }

    /**
     * Queues [frame] behind the events written before it, once fewer than [INBOUND_CAPACITY]
     * frames wait; drops it once the room left the frame's join, or `run` stops first. A frame
     * takes its permit only as it goes in, under the lock: a reader cancelled while it waits
     * took none.
     */
    suspend fun deliver(frame: RelayForwardEvent.Forwarded) {
        while (true) {
            val done = synchronized(lock) {
                joined !== frame.joined || framePermits.trySend(Unit).isSuccess && events.trySend(frame).isSuccess
            }
            if (done) return
            val taken = select {
                frameTaken.onReceive { true }
                attached.onJoin { false }
            }
            if (!taken) return
        }
    }
}
