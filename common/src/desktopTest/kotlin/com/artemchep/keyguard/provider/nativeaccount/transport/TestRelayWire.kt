package com.artemchep.keyguard.provider.nativeaccount.transport

import com.artemchep.keyguard.provider.keyguard.transport.RelayCodec
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueBatchLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TestRelayClient
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * messages, forwarded frames, leaves and pings.
 *
 * With a mailbox, the welcome names its features and limits. The welcome and every join
 * name the same ticket. Queue requests take it while the socket is open, and state and
 * blob requests take it while the socket is in a room. Each frame keeps it active.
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

    /** Ends every WebSocket open now, in a room or not, as a relay that restarts does. */
    fun dropAll() {
        wires.values.toList().forEach { it.drop() }
    }

    override suspend fun dial(session: suspend (RelayWire) -> RelayError?): RelayError? = coroutineScope {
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

    /** The welcome of the connection [peer]; with its [ticket], that of a relay with a mailbox. */
    private fun welcome(peer: String, ticket: String?): String {
        val mailbox = relay.limits.mailbox
        val queue = relay.limits.mailboxQueue
        val rooms = roomsPerConnection
            .takeIf { it != RelayLimits().roomsPerConnection }
            ?.let { "\"roomsPerConnection\":$it" }
        if (ticket == null || mailbox == null || queue == null) {
            val features = "[\"${RelayCodec.FEATURE_ROOM_FORWARD}\"]"
            return """{"t":"welcome","v":1,"peer":"$peer","features":$features,"limits":{${rooms.orEmpty()}}}"""
        }
        val features = buildList {
            add(RelayCodec.FEATURE_ROOM_FORWARD)
            add(RelayCodec.FEATURE_MAILBOX)
            add(RelayCodec.FEATURE_MAILBOX_QUEUE)
        }.joinToString(",", "[", "]") { "\"$it\"" }
        val limits = buildList {
            rooms?.let(::add)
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

        override val incoming: ReceiveChannel<Frame> get() = toClient

        override suspend fun closeReason(): CloseReason? = null

        fun text(text: String) {
            toClient.trySend(Frame.Text(text))
        }

        override suspend fun send(frame: Frame) {
            relay.touchTicket(ticket)
            when (frame) {
                is Frame.Text -> onText(frame.readText())
                is Frame.Binary -> RelayCodec.decodeBinary(frame.readBytes())?.let { forward ->
                    // A client names the peer it forwards to where the relay names the sender.
                    if (forward.room in rooms) relay.room(forward.room).forward(peer, forward.from, forward.payload)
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
            val member = TestRelayClient(room)
            this@TestRelayWire.rooms[peer]?.add(id)
            sending.withLock {
                room.enter(member, peer, ticket)
                relay.setTicketJoined(ticket, joined = true)
                var known = member.presence.value
                val peers = known.joinToString(",") { "\"$it\"" }
                val joinedTicket = ticket?.let { ""","ticket":"$it"""" }.orEmpty()
                text("""{"t":"joined","room":"$id","peers":[$peers]$joinedTicket}""")
                val job = scope.launch {
                    merge(
                        member.presence.map { null },
                        member.messages.map { message ->
                            val data = Base64.Default.encode(message.data)
                            """{"t":"msg","room":"$id","from":"${message.from}","data":"$data"}"""
                        },
                        member.forwarded.map { forwarded -> RelayCodec.forward(id, forwarded.from, forwarded.payload) },
                    ).collect { frame ->
                        sending.withLock {
                            // As the relay does, a peer joins before anything of it arrives.
                            val now = member.presence.value
                            (now - known).forEach { text(presence(id, it, "join")) }
                            (known - now).forEach { text(presence(id, it, "leave")) }
                            known = now
                            when (frame) {
                                is String -> text(frame)
                                is ByteArray -> toClient.trySend(Frame.Binary(true, frame))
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

        fun leaveAll() {
            rooms.keys.toList().forEach(::leave)
        }

        fun drop() {
            relay.closeTicket(ticket)
            toClient.close()
        }

        private fun presence(room: String, peer: String, state: String): String =
            """{"t":"presence","room":"$room","peer":"$peer","state":"$state"}"""
    }
}
