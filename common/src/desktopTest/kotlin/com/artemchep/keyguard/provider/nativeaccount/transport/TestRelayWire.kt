package com.artemchep.keyguard.provider.nativeaccount.transport

import com.artemchep.keyguard.provider.keyguard.transport.RelayCodec
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayForwardFrame
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueBatchLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayMessage
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TestRelayClient
import com.artemchep.keyguard.provider.keyguard.transport.TestRelayOutbox
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelIterator
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64

/**
 * TEST ONLY: the WebSockets of a [TestRelay], so the real client, `RelayHub`, runs
 * against it: each [dial] is one connection under one relay peer id, which it keeps in
 * every room it joins. It speaks the relay's frames: the welcome, joins, presence,
 * messages, forwarded frames, leaves and pings. It answers a close with its own.
 *
 * The welcome names the limits of the relay, and the relay queues the forwarded frames of a
 * connection against them, see [TestRelayOutbox]. With a mailbox, the welcome names its
 * features and limits too. The welcome and every join name the same ticket. Queue requests
 * take it while the socket is open, and state and blob requests take it while the socket is
 * in a room. Each frame keeps it active.
 */
internal class TestRelayWire(
    private val relay: TestRelay,
    /** The batch limits to advertise, or `null` to leave them out of the welcome. */
    private val batch: RelayMailboxQueueBatchLimits? =
        relay.limits.mailboxQueue?.batch ?: RelayMailboxQueueBatchLimits(),
) : RelayDialer {
    /** The WebSockets opened so far. */
    val dials = AtomicInteger(0)

    /** The rooms per connection the welcome names, the relay's unless a test changes it; read at each dial. */
    @Volatile
    var roomsPerConnection: Int = relay.limits.roomsPerConnection

    /** The WebSockets open now. */
    val open = AtomicInteger(0)

    /** The rooms joined so far, each join of a WebSocket counted, a room left and joined again too. */
    val joins = AtomicInteger(0)

    /** The relay peer id of each WebSocket opened so far, and the rooms it joined. */
    val rooms: MutableMap<String, MutableSet<String>> = ConcurrentHashMap()

    /** The relay members of the WebSockets open now, by relay peer id: [TestRelayClient.drop] ends one. */
    val members: MutableMap<String, List<TestRelayClient>> = ConcurrentHashMap()

    /** The WebSockets open now, by relay peer id. */
    private val wires: MutableMap<String, Wire> = ConcurrentHashMap()

    /** What the relay queued for each WebSocket opened so far, by relay peer id. */
    val outboxes: MutableMap<String, TestRelayOutbox> = ConcurrentHashMap()

    /** Ends every WebSocket open now, in a room or not, as a relay that restarts does. */
    fun dropAll() {
        wires.values.toList().forEach { it.drop() }
    }

    /** A test may hold the connection before the relay issues a ticket. */
    var beforeDial: suspend () -> Unit = {}

    /** A test may delay a forwarded packet or drop the socket before it reaches the other member. */
    var beforeForward: suspend (ByteArray) -> Boolean = { true }

    /**
     * Sees each frame the relay hands a client of this dialer, in order, as it queues it; a test
     * may hold it, and what the relay queued after it, a while.
     */
    @Volatile
    var beforeDeliver: suspend (Frame) -> Unit = {}

    /** Runs as the relay reads the close of a client of this dialer, before it answers; a test may hold it. */
    @Volatile
    var beforeClose: suspend () -> Unit = {}

    /** Sees each frame a client of this dialer sends, once its WebSocket took it: on its way, or read. */
    @Volatile
    var afterSend: (Frame) -> Unit = {}

    override suspend fun dial(session: suspend (RelayWire) -> RelayError?): RelayError? = coroutineScope {
        beforeDial()
        // As without a network: the WebSocket does not open.
        if (!relay.reachable) {
            delay(UNREACHABLE_MS)
            return@coroutineScope relay.refusal
        }
        dials.incrementAndGet()
        open.incrementAndGet()
        val ticket = relay.openTicket()
        val wire = Wire(peer = relay.newPeerId(), ticket = ticket, scope = this)
        rooms[wire.peer] = ConcurrentHashMap.newKeySet()
        wires[wire.peer] = wire
        outboxes[wire.peer] = wire.outbox
        wire.text(welcome(wire.peer, ticket))
        try {
            session(wire)
        } finally {
            wires.remove(wire.peer)
            wire.drop()
            wire.leaveAll()
            members.remove(wire.peer)
            open.decrementAndGet()
        }
    }

    /**
     * The welcome of the connection [peer]; with its [ticket], that of a relay with a mailbox.
     * It names the limits of the relay as `server/relay` does.
     */
    private fun welcome(peer: String, ticket: String?): String {
        val mailbox = relay.limits.mailbox
        val queue = relay.limits.mailboxQueue
        val connection = relay.limits.let { limits ->
            listOfNotNull(
                "\"maxMessageBytes\":${limits.maxMessageBytes}",
                "\"messagesPerSecond\":${limits.messagesPerSecond}",
                "\"bytesPerSecond\":${limits.bytesPerSecond}",
                "\"roomsPerConnection\":$roomsPerConnection",
                "\"peersPerRoom\":${limits.peersPerRoom}",
                "\"queuedFrames\":${limits.queuedFrames}",
                limits.queuedBytes?.let { "\"queuedBytes\":$it" },
                "\"idleSeconds\":${limits.idleSeconds}",
            )
        }
        if (ticket == null || mailbox == null || queue == null) {
            val features = "[\"${RelayCodec.FEATURE_ROOM_FORWARD}\"]"
            val limits = connection.joinToString(",", "{", "}")
            return """{"t":"welcome","v":1,"peer":"$peer","features":$features,"limits":$limits}"""
        }
        val features = buildList {
            add(RelayCodec.FEATURE_ROOM_FORWARD)
            add(RelayCodec.FEATURE_MAILBOX)
            add(RelayCodec.FEATURE_MAILBOX_QUEUE)
        }.joinToString(",", "[", "]") { "\"$it\"" }
        val limits = buildList {
            addAll(connection)
            add("\"mailboxStateBytes\":${mailbox.stateBytes}")
            add("\"mailboxBlobBytes\":${mailbox.blobBytes}")
            add("\"mailboxTtlSeconds\":${mailbox.ttlSeconds}")
            add("\"mailboxQueueBytes\":${queue.itemBytes}")
            add("\"mailboxQueueItems\":${queue.items}")
            add("\"mailboxQueueSlotBytes\":${queue.slotBytes}")
            if (batch != null) {
                add("\"mailboxBatchSlots\":${batch.slots}")
                add("\"mailboxBatchItems\":${batch.items}")
            }
        }.joinToString(",", "{", "}")
        return """{"t":"welcome","v":1,"peer":"$peer","ticket":"$ticket","features":$features,"limits":$limits}"""
    }

    private companion object {
        const val UNREACHABLE_MS = 50L
    }

    private inner class Wire(
        val peer: String,
        /** The ticket of the connection, if the relay keeps items. */
        private val ticket: String?,
        private val scope: CoroutineScope,
    ) : RelayWire {
        private val toClient = Channel<Frame>(Channel.UNLIMITED)

        /** Keeps the frames of each room in the relay's order. */
        private val sending = Mutex()

        /** Room id → the member of this connection, and the job that carries its frames. */
        private val rooms: MutableMap<String, Pair<TestRelayClient, Job>> = ConcurrentHashMap()

        /** What the relay queued for this connection, from all its rooms; it closes the connection once full. */
        val outbox = TestRelayOutbox(relay) { drop() }

        /**
         * The frames on their way to the relay, with when they arrive, while forwarded frames take
         * [TestRelay.forwardDelayMs]: a frame arrives after the frames sent before it.
         */
        private val inFlight = Channel<Pair<Long, Frame>>(Channel.UNLIMITED)

        private val deliveryJob = lazy {
            scope.launch {
                for ((at, frame) in inFlight) {
                    delay(at - System.currentTimeMillis())
                    arrive(frame)
                }
            }
        }

        private val delivery by deliveryJob

        /** A forwarded frame leaves the queue as the client reads it. */
        override val incoming: ReceiveChannel<Frame> = TakingChannel(toClient) { frame ->
            if (frame is Frame.Binary) outbox.take(frame.data.size)
        }

        override suspend fun closeReason(): CloseReason? = null

        /** Hands the client [text]; `false` where the WebSocket took it no more, as after a drop. */
        suspend fun text(text: String): Boolean = deliver(Frame.Text(text))

        private suspend fun deliver(frame: Frame): Boolean {
            beforeDeliver(frame)
            return toClient.trySend(frame).isSuccess
        }

        override suspend fun send(frame: Frame) {
            relay.touchTicket(ticket)
            val delayMs = relay.forwardDelayMs
            if (delayMs > 0L) {
                // A forwarded frame takes the delay; any other frame waits for those ahead of it only.
                val at = System.currentTimeMillis() + if (frame is Frame.Binary) delayMs else 0L
                delivery.start()
                inFlight.trySend(at to frame)
            } else {
                arrive(frame)
            }
            afterSend(frame)
        }

        /** Takes [frame] as the relay reads it. */
        private suspend fun arrive(frame: Frame) {
            when (frame) {
                is Frame.Text -> onText(frame.readText())
                is Frame.Binary -> RelayCodec.decodeBinary(frame.readBytes())?.let { forward ->
                    // A client names the peer it forwards to where the relay names the sender.
                    when {
                        forward.room !in rooms -> Unit
                        beforeForward(forward.payload) ->
                            relay.room(forward.room).forward(peer, forward.from, forward.payload)

                        else -> drop()
                    }
                }

                // The relay answers a close with its own, and the connection ends.
                is Frame.Close -> {
                    beforeClose()
                    drop()
                }
                else -> Unit
            }
        }

        private suspend fun onText(text: String) {
            val json = Json.parseToJsonElement(text).jsonObject
            fun field(name: String) = json.getValue(name).jsonPrimitive.content
            when (field("t")) {
                "join" -> join(field("room"))
                "leave" -> leave(field("room"))
                "pub" -> {
                    val room = field("room")
                    if (room in rooms) relay.room(room).publish(peer, field("to"), Base64.Default.decode(field("data")))
                }

                "ping" -> sending.withLock { text("""{"t":"pong"}""") }
            }
        }

        private suspend fun join(id: String) {
            if (id in rooms) return
            joins.incrementAndGet()
            val room = relay.room(id)
            val member = TestRelayClient(room, outbox)
            this@TestRelayWire.rooms[peer]?.add(id)
            sending.withLock {
                // The peers as the room had them at the join: its first presence change is the same.
                var known = room.enter(member, peer, ticket)
                var answered = false
                try {
                    relay.setTicketJoined(ticket, joined = true)
                    val peers = known.joinToString(",") { "\"$it\"" }
                    val joinedTicket = ticket?.let { ""","ticket":"$it"""" }.orEmpty()
                    answered = text("""{"t":"joined","room":"$id","peers":[$peers]$joinedTicket}""")
                } finally {
                    // An answer cut short, or one the dropped connection did not take, lets no one
                    // in: the connection's cleanup knows only the rooms it recorded.
                    if (!answered) room.leave(member)
                }
                if (!answered) return@withLock
                // One queue per member, as the relay keeps: a peer joins before anything of it
                // arrives, and leaves after what it sent before.
                val job = scope.launch {
                    for (event in member.relayed) {
                        sending.withLock {
                            when (event) {
                                is TestRelayClient.Presence -> {
                                    val now = event.peers
                                    (now - known).forEach { text(presence(id, it, "join")) }
                                    (known - now).forEach { text(presence(id, it, "leave")) }
                                    known = now
                                }

                                is RelayMessage -> {
                                    val data = Base64.Default.encode(event.data)
                                    text("""{"t":"msg","room":"$id","from":"${event.from}","data":"$data"}""")
                                }

                                is RelayForwardFrame ->
                                    deliver(Frame.Binary(true, RelayCodec.forward(id, event.from, event.payload)))
                            }
                        }
                    }
                }
                rooms[id] = member to job
                members[peer] = members[peer].orEmpty() + member
                watchers[id] = scope.launch {
                    member.awaitDrop()
                    drop()
                }
            }
        }

        /** Room id → the job that ends the WebSocket when its member is dropped. */
        private val watchers: MutableMap<String, Job> = ConcurrentHashMap()

        private fun leave(id: String) {
            watchers.remove(id)?.cancel()
            val (member, job) = rooms.remove(id) ?: return
            if (rooms.isEmpty()) relay.setTicketJoined(ticket, joined = false)
            members[peer] = members[peer].orEmpty() - member
            job.cancel()
            relay.room(id).leave(member)
        }

        /**
         * Leaves every room once the connection ended. What is still on its way to the relay is
         * dropped first, and its delivery waited for: a join would enter a room after it is left.
         */
        suspend fun leaveAll() {
            if (deliveryJob.isInitialized()) withContext(NonCancellable) { delivery.cancelAndJoin() }
            rooms.keys.toList().forEach(::leave)
        }

        fun drop() {
            relay.closeTicket(ticket)
            toClient.close()
            inFlight.close()
        }

        private fun presence(room: String, peer: String, state: String): String =
            """{"t":"presence","room":"$room","peer":"$peer","state":"$state"}"""
    }
}

/** TEST ONLY: the frames of [inner], each passed to [onTake] as a reader takes it. */
private class TakingChannel(
    private val inner: Channel<Frame>,
    private val onTake: (Frame) -> Unit,
) : ReceiveChannel<Frame> by inner {
    override fun iterator(): ChannelIterator<Frame> {
        val iterator = inner.iterator()
        return object : ChannelIterator<Frame> {
            override suspend fun hasNext(): Boolean = iterator.hasNext()

            override fun next(): Frame = iterator.next().also(onTake)
        }
    }

    override suspend fun receive(): Frame = inner.receive().also(onTake)

    override suspend fun receiveCatching(): ChannelResult<Frame> =
        inner.receiveCatching().also { result -> result.getOrNull()?.let(onTake) }

    override fun tryReceive(): ChannelResult<Frame> =
        inner.tryReceive().also { result -> result.getOrNull()?.let(onTake) }
}
