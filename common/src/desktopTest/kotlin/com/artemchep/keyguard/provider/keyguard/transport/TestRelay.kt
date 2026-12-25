package com.artemchep.keyguard.provider.keyguard.transport

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * TEST ONLY: a relay in memory, with any number of rooms and the relay's delivery rules.
 * The clients of its [connector] behave like the real one: the relay draws a fresh peer id
 * for each connection, a client sees its join before the others see it, and rejoins under
 * a new id after a drop. With [reachable] off, they fail to connect as without a network.
 * A test may also [join][TestRelayRoom.join] a room by hand.
 *
 * With a [mailbox], the relay also keeps items for the devices that are offline: its
 * welcome names the limits of the items, and each connection gets a ticket, see
 * [mailboxes]. It keeps queue slots too, see [queues]: a connection with no room gets a
 * ticket for them, see [openTicket].
 *
 * A client of the [connector] gets a new ticket for each room it joins. A WebSocket of
 * `TestRelayWire` uses one ticket throughout the connection.
 *
 * By default it has the limits of the production relay, and queues forwarded frames for a
 * connection as it does, see [TestRelayOutbox]: a connection that lets more wait is closed
 * as a slow consumer, and counted in [slowConsumers].
 */
class TestRelay(
    private val random: Random = Random(7),
    limits: RelayLimits = PRODUCTION_LIMITS,
    /** The items the relay keeps, or `null` for a relay that keeps none. */
    val mailbox: TestRelayMailbox? = null,
) {
    companion object {
        /** The limits the welcome of `server/relay` names with its default configuration. */
        val PRODUCTION_LIMITS: RelayLimits = RelayLimits(queuedBytes = 1L shl 20)
    }

    /** The limits of the relay's welcome. */
    val limits: RelayLimits = if (mailbox != null) {
        limits.copy(
            mailbox = limits.mailbox ?: RelayMailboxLimits(),
            mailboxQueue = limits.mailboxQueue ?: RelayMailboxQueueLimits(),
        )
    } else {
        limits
    }

    /** The items the relay keeps, as a device reaches them. */
    val mailboxes: KeyguardRelayMailboxes = KeyguardRelayMailboxes { endpoint ->
        mailbox ?: KeyguardRelayMailboxes.NONE.get(endpoint)
    }

    /** The queue slots the relay keeps, as a device reaches them. */
    val queues: KeyguardRelayQueues = KeyguardRelayQueues { endpoint ->
        mailbox ?: KeyguardRelayQueues.NONE.get(endpoint)
    }

    private val lock = Any()

    private val rooms = mutableMapOf<String, TestRelayRoom>()

    /** Every client the [connector] made, in order. */
    val clients: MutableList<TestRelayClient> = Collections.synchronizedList(mutableListOf())

    @Volatile
    var reachable: Boolean = true

    /** Why a connection fails while not [reachable]. */
    @Volatile
    var refusal: RelayError = RelayError.Network

    /** Connections never get past connecting, as behind a black hole. */
    @Volatile
    var stalled: Boolean = false

    /**
     * How long a forwarded frame of a `TestRelayWire` takes to reach the relay, as on a
     * network: half the round trip. Frames keep their order: a leave or a close arrives after
     * the frames sent before it.
     */
    @Volatile
    var forwardDelayMs: Long = 0L

    /** The connections closed as slow consumers so far. */
    val slowConsumers: AtomicInteger = AtomicInteger(0)

    val connector: KeyguardRelayConnector = KeyguardRelayConnector { _, spec ->
        val client = TestRelayClient(room(spec.id))
        clients += client
        KeyguardRelayConnection(
            client = client,
            run = { client.run() },
        )
    }

    /** The room [id]. */
    fun room(id: String = "room"): TestRelayRoom = synchronized(lock) {
        rooms.getOrPut(id) { TestRelayRoom(this, id) }
    }

    internal fun newPeerId(): String = synchronized(lock) {
        random.nextBytes(RelayCodec.PEER_ID_BYTES).toHexString()
    }

    /** A new ticket of a connection, live until [revokeTicket]; `null` if the relay keeps no items. */
    internal fun issueTicket(): String? {
        val mailbox = mailbox ?: return null
        val ticket = synchronized(lock) { random.nextBytes(RelayCodec.TICKET_BYTES).toHexString() }
        mailbox.tickets += ticket
        return ticket
    }

    internal fun revokeTicket(ticket: String?) {
        if (ticket != null) mailbox?.tickets?.remove(ticket)
    }

    /**
     * A new ticket of a connection that opened, as its welcome names it; `null` if the relay
     * keeps no items. Queue requests take it while the connection is open, until
     * [closeTicket], and sent a frame within five minutes, see [touchTicket]; opening counts.
     */
    internal fun openTicket(): String? {
        val mailbox = mailbox ?: return null
        val ticket = synchronized(lock) { random.nextBytes(RelayCodec.TICKET_BYTES).toHexString() }
        mailbox.open(ticket)
        return ticket
    }

    /** The connection of [ticket] sent a frame. */
    internal fun touchTicket(ticket: String?) {
        if (ticket != null) mailbox?.touch(ticket)
    }

    /** The connection of [ticket] joined its first room or left its last one. */
    internal fun setTicketJoined(ticket: String?, joined: Boolean) {
        if (ticket != null) mailbox?.setJoined(ticket, joined)
    }

    /** The connection of [ticket] closed, ending both scopes of the ticket. */
    internal fun closeTicket(ticket: String?) {
        if (ticket != null) mailbox?.close(ticket)
    }
}

/**
 * TEST ONLY: one room of a [TestRelay]; it forwards frames only between its own members.
 * As on the relay, a member sees a peer join before any message of it, and its own join
 * before any message to it: a join and the deliveries hold the lock of the room.
 */
class TestRelayRoom internal constructor(
    internal val relay: TestRelay,
    /** The room id, as forwarded frames name it. */
    val id: String,
) {
    private val lock = Any()

    /** Relay peer id → client. */
    private val members = mutableMapOf<String, TestRelayClient>()

    /** Every message published in the room, by target, as the relay saw it. */
    val published: MutableList<Pair<String, RelayMessage>> = Collections.synchronizedList(mutableListOf())

    /** Joins a new client under a fresh relay peer id. It stays until it [leave]s. */
    fun join(): TestRelayClient = TestRelayClient(this).also { enter(it) }

    /** Takes [client] out of the room, as a closed connection does. */
    fun leave(client: TestRelayClient) {
        synchronized(lock) {
            val id = client.idOrNull ?: return
            members.remove(id)
            relay.revokeTicket(client.ticket)
            client.left()
            refreshPresence()
        }
    }

    /** Delivers [message] to [to] as if the relay sent it. */
    suspend fun inject(to: TestRelayClient, message: RelayMessage) {
        to.inbox.send(message)
    }

    /**
     * Joins [client] under the relay peer id [id], a fresh one unless given, as a new
     * connection does; a connection in several rooms has one id in all of them. Returns the
     * peers its join names, taken under the lock: the presence changes it is told come after.
     */
    internal fun enter(
        client: TestRelayClient,
        id: String = relay.newPeerId(),
        ticket: String? = relay.issueTicket(),
    ): Set<String> = synchronized(lock) {
        val peers = members.keys.toSet()
        // The relay answers the join before it tells the others.
        client.joined(
            id = id,
            peers = peers,
            credit = RelayForwardCredit.of(relay.limits),
            ticket = ticket,
        )
        members[id] = client
        refreshPresence()
        peers
    }

    internal fun publish(from: String, to: String, data: ByteArray) {
        val message = RelayMessage(from, data)
        published += to to message
        synchronized(lock) {
            val targets = if (to == RelayCodec.BROADCAST) {
                members.filterKeys { it != from }.values
            } else {
                listOfNotNull(members[to])
            }
            targets.forEach { it.relay(message) }
        }
    }

    /**
     * Forwards [payload] of the member [from] to [to]. As on the relay, a peer that left sends
     * nothing more; as on the hub, a send bound to a join of [from] that it left fails.
     */
    internal fun forward(
        from: String,
        to: String,
        payload: ByteArray,
        joined: RelayState.Joined? = null,
    ) {
        synchronized(lock) {
            val sender = members[from] ?: return
            if (joined != null && sender.joinedState !== joined) throw RelayException(RelayError.NotConnected)
            val member = members[to] ?: return
            // The relay charges the whole forwarded message to the connection it queues it for.
            if (member.outbox.push(RelayCodec.FORWARD_HEADER_SIZE + payload.size)) {
                member.relay(RelayForwardFrame(id, from, payload))
            }
        }
    }

    /** Reports [error] to [client], under the lock: in the join the client is in, as a join or leave is. */
    internal fun report(client: TestRelayClient, error: RelayError) {
        synchronized(lock) { client.reported(error) }
    }

    /** Under the lock. */
    private fun refreshPresence() {
        members.forEach { (id, client) -> client.relay(TestRelayClient.Presence(members.keys - id)) }
    }
}

/**
 * TEST ONLY: what the relay queued for one connection and the connection has not taken yet,
 * as `server/relay` counts it in `Member::push`: once one more forwarded frame would pass
 * [RelayLimits.queuedFrames], or its bytes [RelayLimits.queuedBytes], the relay closes the
 * connection as a slow consumer. A frame counts until the client takes it: this relay has
 * no socket buffer that holds frames meanwhile. Only forwarded frames count; the relay's
 * own frames and messages fit in the quarter of the queue the clients leave for them.
 */
class TestRelayOutbox internal constructor(
    private val relay: TestRelay,
    private val onOverflow: () -> Unit,
) {
    private var frames = 0

    private var bytes = 0L

    private var closed = false

    /** The most frames that waited at once. */
    @Volatile
    var peakFrames: Int = 0
        private set

    /** The most bytes that waited at once. */
    @Volatile
    var peakBytes: Long = 0L
        private set

    /** Queues a frame of [length] bytes; `false`, and the connection closes, when it does not fit. */
    fun push(length: Int): Boolean {
        val fits = synchronized(this) {
            if (closed) return false
            val limits = relay.limits
            val overBytes = limits.queuedBytes?.let { bytes + length > it } ?: false
            if (overBytes || frames + 1 > limits.queuedFrames) {
                closed = true
                false
            } else {
                frames += 1
                bytes += length
                peakFrames = maxOf(peakFrames, frames)
                peakBytes = maxOf(peakBytes, bytes)
                true
            }
        }
        if (!fits) {
            relay.slowConsumers.incrementAndGet()
            System.err.println("TestRelay: a slow consumer is closed: $frames frames, $bytes bytes wait")
            onOverflow()
        }
        return fits
    }

    /** The client took a frame of [length] bytes. */
    fun take(length: Int) {
        synchronized(this) {
            frames -= 1
            bytes -= length
        }
    }
}

/** TEST ONLY: a [RelayClient] in a [TestRelayRoom]. */
@Suppress("TooManyFunctions") // The client, and the relay's side of it.
class TestRelayClient internal constructor(
    private val room: TestRelayRoom,
    /**
     * The queue of the connection, shared by its rooms, that its own reader empties; `null`
     * for a client that is a connection of its own, and takes its frames from [forwardEvents].
     */
    wireOutbox: TestRelayOutbox? = null,
) : RelayClient {
    private companion object {
        const val RECONNECT_MS = 300L
    }

    private val ownsOutbox = wireOutbox == null

    /** The queue of the current connection. */
    @Volatile
    internal var outbox: TestRelayOutbox = wireOutbox ?: newOutbox()
        private set

    private val stateSink = MutableStateFlow<RelayState>(RelayState.Disconnected(null))
    internal val presenceSink = MutableStateFlow(emptySet<String>())
    internal val inbox = Channel<RelayMessage>(Channel.UNLIMITED)

    /**
     * For a client that is a connection of its own: the events of [forwardEvents], in the order
     * they happened, each forwarded frame with the queue it counts in until the client takes it.
     */
    private val events = Channel<Pair<RelayForwardEvent, TestRelayOutbox?>>(Channel.UNLIMITED)

    /**
     * For a member of a connection, one with a `wireOutbox`: what the relay sends it, its
     * messages, forwarded frames and [Presence] changes, in the order the relay queued them, as
     * the relay keeps one queue per member. A departure never overtakes a frame queued before it.
     */
    internal val relayed = Channel<Any>(Channel.UNLIMITED)

    /** The peers of the room changed to [peers]; an event of [relayed]. */
    internal class Presence(val peers: Set<String>)

    /** As the hub's: a report never waits. */
    private val errorSink = MutableSharedFlow<RelayError>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** A client that is a connection of its own is closed as the relay closes a slow consumer. */
    private fun newOutbox() = TestRelayOutbox(room.relay) {
        room.leave(this)
        drop()
    }

    @Volatile
    private var dropped = CompletableDeferred<Unit>()

    @Volatile
    internal var idOrNull: String? = null
        private set

    @Volatile
    private var credit: RelayForwardCredit? = null

    /** See [forwardRevision]; taken under the lock of the room, with the event, as on the hub. */
    @Volatile
    private var revision = 0L

    /** The ticket of the current connection, if the relay keeps items. */
    @Volatile
    internal var ticket: String? = null
        private set

    /** The relay peer id of the current connection. */
    val id: String get() = checkNotNull(idOrNull) { "The client is not in the room." }

    override val state: StateFlow<RelayState> = stateSink.asStateFlow()
    override val presence: StateFlow<Set<String>> = presenceSink.asStateFlow()
    override val messages: Flow<RelayMessage> = inbox.receiveAsFlow()
    override val forwardEvents: Flow<RelayForwardEvent> = events.receiveAsFlow().map { (event, queue) ->
        if (event is RelayForwardEvent.Forwarded) queue?.take(RelayCodec.FORWARD_HEADER_SIZE + event.frame.payload.size)
        event
    }
    override val errors: SharedFlow<RelayError> = errorSink.asSharedFlow()

    override val forwardRevision: Long get() = revision

    override val forwardCredit: RelayForwardCredit? get() = credit

    /** The join of the current connection, by instance. */
    internal val joinedState: RelayState.Joined? get() = stateSink.value as? RelayState.Joined

    /**
     * Hands [value] to the reader of this client: a message, a forwarded frame, or, under the
     * lock of the room, a [Presence] change.
     */
    internal fun relay(value: Any) {
        if (value is Presence) setPresence(value.peers)
        when {
            !ownsOutbox -> relayed.trySend(value)
            value is RelayMessage -> inbox.trySend(value)
            value is RelayForwardFrame -> {
                val joined = checkNotNull(joinedState) { "A frame reached a client that is not in the room." }
                tell(RelayForwardEvent.Forwarded(joined, value), outbox)
            }
        }
    }

    /** Hands [event] of the forwarded streams to [forwardEvents], for a client that is a connection of its own. */
    private fun tell(event: RelayForwardEvent, queue: TestRelayOutbox? = null) {
        if (ownsOutbox) events.trySend(event to queue)
    }

    /** Sets the state; the forwarded streams hear of a change. */
    private fun setState(state: RelayState) {
        if (stateSink.value == state) return
        stateSink.value = state
        tell(RelayForwardEvent.State(state))
    }

    /** Sets the other peers of the join; the forwarded streams hear of a change. */
    private fun setPresence(peers: Set<String>) {
        if (presenceSink.value == peers) return
        presenceSink.value = peers
        joinedState?.let { tell(RelayForwardEvent.Presence(it, peers, ++revision)) }
    }

    internal fun joined(
        id: String,
        peers: Set<String>,
        credit: RelayForwardCredit,
        ticket: String? = null,
    ) {
        idOrNull = id
        this.credit = credit
        this.ticket = ticket
        if (ownsOutbox) outbox = newOutbox()
        presenceSink.value = peers
        setState(RelayState.Joined(id, ticket = ticket, limits = room.relay.limits))
        // The peers of a join follow it.
        joinedState?.let { tell(RelayForwardEvent.Presence(it, peers, ++revision)) }
    }

    internal fun left() {
        idOrNull = null
        credit = null
        ticket = null
        // The frames of the closed connection that still wait belong to its join, as on the hub.
        presenceSink.value = emptySet()
        setState(RelayState.Disconnected(RelayError.Network))
    }

    /** Ends the current connection of a client of the [TestRelay.connector]. */
    fun drop() {
        dropped.complete(Unit)
    }

    /** Suspends until [drop] ends the current connection. */
    internal suspend fun awaitDrop() {
        dropped.await()
    }

    /** Reports [error] as the relay would, in the join of the client now. */
    fun emitError(error: RelayError) = room.report(this, error)

    /** Under the lock of the room, see [TestRelayRoom.report]. */
    internal fun reported(error: RelayError) {
        errorSink.tryEmit(error)
        tell(RelayForwardEvent.Error(joinedState, error, ++revision))
    }

    /** Connects, and connects again after each drop, as the real client does. */
    internal suspend fun run(): Nothing {
        while (true) {
            setState(RelayState.Connecting)
            if (room.relay.stalled) awaitCancellation()
            if (!room.relay.reachable) {
                setState(RelayState.Disconnected(room.relay.refusal))
                delay(RECONNECT_MS)
                continue
            }
            dropped = CompletableDeferred()
            try {
                room.enter(this)
                dropped.await()
            } finally {
                room.leave(this)
            }
            delay(RECONNECT_MS)
        }
    }

    override suspend fun publish(to: String, data: ByteArray) {
        val from = idOrNull ?: throw RelayException(RelayError.NotConnected)
        room.publish(from, to, data)
    }

    override suspend fun forward(to: String, payload: ByteArray, joined: RelayState.Joined?) {
        val from = idOrNull ?: throw RelayException(RelayError.NotConnected)
        if (payload.size > room.relay.limits.maxMessageBytes - RelayCodec.FORWARD_HEADER_SIZE) {
            throw RelayException(RelayError.FrameTooBig)
        }
        room.forward(from, to, payload, joined)
    }

    override suspend fun awaitWritable() = Unit
}

/** TEST ONLY: the frames of [RelayClient.forwardEvents], of whichever join. */
val RelayClient.forwarded: Flow<RelayForwardFrame>
    get() = forwardEvents.filterIsInstance<RelayForwardEvent.Forwarded>().map { it.frame }
