package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * TEST ONLY: a device on a [TestRelay] as the app runs it: one WebSocket (`RelayHub` over
 * `TestRelayWire`) that holds all its rooms, and a [RelayForwardTransport] in each room to
 * the device whose relay peer id [other] returns.
 */
internal class TestRelayDevice(
    relay: TestRelay,
    scope: CoroutineScope,
    roomIds: List<String>,
    other: () -> String,
) {
    class Room(
        val connection: KeyguardRelayConnection,
        val transport: RelayForwardTransport,
    )

    val wire = TestRelayWire(relay)

    val rooms: List<Room>

    /** The relay peer id of the WebSocket, once [awaitJoined] returned. */
    lateinit var self: String
        private set

    init {
        val hub = RelayHub(dialer = wire, scope = scope)
        rooms = roomIds.mapIndexed { index, id ->
            val connection = hub.open(id)
            scope.launch { connection.run() }
            val transport = RelayForwardTransport(
                client = connection.client,
                resolveRelayPeer = { other() },
                randomBytes = Random(index)::nextBytes,
            )
            scope.launch { transport.run() }
            Room(connection, transport)
        }
    }

    /** The receive credit of the WebSocket. */
    val credit: RelayForwardCredit? get() = rooms.first().connection.client.forwardCredit

    /** What the relay queued for the WebSocket, once [awaitJoined] returned. */
    val outbox: TestRelayOutbox get() = wire.outboxes.getValue(self)

    suspend fun awaitJoined() {
        self = rooms.first().connection.client.state.filterIsInstance<RelayState.Joined>().first().self
    }

    companion object {
        /** Two devices in [rooms] rooms; returns once each sees the other in every room. */
        suspend fun pair(
            relay: TestRelay,
            scope: CoroutineScope,
            rooms: Int,
        ): Pair<TestRelayDevice, TestRelayDevice> {
            val ids = List(rooms) { index -> index.toString(16).padStart(RelayCodec.ROOM_ID_BYTES * 2, '0') }
            lateinit var a: TestRelayDevice
            lateinit var b: TestRelayDevice
            a = TestRelayDevice(relay, scope, ids) { b.self }
            b = TestRelayDevice(relay, scope, ids) { a.self }
            a.awaitJoined()
            b.awaitJoined()
            (a.rooms + b.rooms).forEach { room -> room.connection.client.presence.first { it.isNotEmpty() } }
            return a to b
        }

        /** Opens a stream in the rooms [a] and [b]: A asks, B answers. Returns A's end, then B's. */
        suspend fun open(
            a: Room,
            b: Room,
        ): Pair<ByteStream, ByteStream> = coroutineScope {
            val initiator = async { a.transport.connect("device-b", ConnectRole.INITIATOR) }
            val responder = b.transport.connect("device-a", ConnectRole.RESPONDER)
            initiator.await() to responder
        }
    }
}
