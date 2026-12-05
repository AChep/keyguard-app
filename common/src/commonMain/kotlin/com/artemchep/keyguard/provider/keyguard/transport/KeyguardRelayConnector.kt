package com.artemchep.keyguard.provider.keyguard.transport

import io.ktor.client.HttpClient
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A connection to one relay room: [client] stays in the room while [run] runs. */
class KeyguardRelayConnection(
    val client: RelayClient,
    /** Keeps the client connected, reconnecting as needed, until cancelled. */
    val run: suspend () -> Unit,
)

/**
 * A connection to a relay held open with no room: [state] tells its peer id, its ticket and
 * the relay's limits while [run] runs, and a new connection's, after a reconnect. Its pings
 * keep the connection, and its ticket, alive.
 */
class KeyguardRelayHold(
    val state: StateFlow<RelayHoldState>,
    /** Keeps the connection open, reconnecting as needed, until cancelled. */
    val run: suspend () -> Unit,
) {
    companion object {
        /** A connection that never opens, of a connector that can not hold one. */
        val UNAVAILABLE: KeyguardRelayHold = KeyguardRelayHold(
            state = MutableStateFlow(RelayHoldState.Disconnected(RelayError.NotConnected)).asStateFlow(),
            run = { awaitCancellation() },
        )
    }
}

/** Opens relay connections for the sessions and enrollments of sync groups. */
fun interface KeyguardRelayConnector {
    /** Returns a connection to [room] at [endpoint]; it connects once it runs. */
    fun open(
        endpoint: RelayEndpoint,
        room: RelayRoom,
    ): KeyguardRelayConnection

    /**
     * Returns a connection to the relay at [endpoint] held with no room; it connects once
     * it runs. The rooms this connector opens at the relay may share its WebSocket, and its
     * peer id. A connector that can not hold one returns [KeyguardRelayHold.UNAVAILABLE].
     */
    fun hold(endpoint: RelayEndpoint): KeyguardRelayHold = KeyguardRelayHold.UNAVAILABLE
}

/**
 * Connects to relays over ktor WebSockets; [httpClient] must have them installed. The rooms
 * of one relay, by URL and token, share a WebSocket: see [RelayHub].
 */
class KtorKeyguardRelayConnector internal constructor(
    /** Opens the WebSockets to one relay. */
    private val dialerOf: (RelayEndpoint) -> RelayDialer,
    /** Runs the WebSockets of every relay. */
    private val scope: CoroutineScope,
) : KeyguardRelayConnector {
    /** Runs the WebSockets of every relay for the life of the app. */
    constructor(
        httpClient: HttpClient,
    ) : this(
        dialerOf = { endpoint -> KtorRelayDialer(httpClient, endpoint) },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    private data class Key(
        val webSocketUrl: String,
        val token: String?,
    )

    private val lock = SynchronizedObject()

    private val hubs = mutableMapOf<Key, RelayHub>()

    override fun open(
        endpoint: RelayEndpoint,
        room: RelayRoom,
    ): KeyguardRelayConnection = hub(endpoint).open(room.id)

    /** Holds a connection on the WebSocket the rooms of the relay share, see [RelayHub.hold]. */
    override fun hold(endpoint: RelayEndpoint): KeyguardRelayHold = hub(endpoint).hold()

    private fun hub(endpoint: RelayEndpoint): RelayHub = synchronized(lock) {
        val key = Key(
            webSocketUrl = endpoint.webSocketUrl,
            token = endpoint.token,
        )
        hubs.getOrPut(key) {
            RelayHub(
                dialer = dialerOf(endpoint),
                scope = scope,
            )
        }
    }
}

/**
 * A relay connector of one owner, such as one native account, that shares nothing with the
 * app's own [KtorKeyguardRelayConnector] or with another of its kind: its rooms put their
 * own WebSocket to each relay, so the relay sees a peer id of its own; the rooms of the
 * owner share it, as in [RelayHub].
 *
 * [close] ends it: its WebSockets close, and the run of each of its connections throws a
 * [TransportException], which ends the room; a connection opened after it throws at once.
 */
class ClosableKeyguardRelayConnector internal constructor(
    dialerOf: (RelayEndpoint) -> RelayDialer,
) : KeyguardRelayConnector, AutoCloseable {
    /** Connects over ktor WebSockets; [httpClient] must have them installed. */
    constructor(
        httpClient: HttpClient,
    ) : this(
        dialerOf = { endpoint -> KtorRelayDialer(httpClient, endpoint) },
    )

    /** Runs the WebSockets until [close]. */
    private val job = SupervisorJob()

    private val connector = KtorKeyguardRelayConnector(
        dialerOf = dialerOf,
        scope = CoroutineScope(job + Dispatchers.Default),
    )

    /** `true` once [close]d. */
    val isClosed: Boolean get() = job.isCancelled

    override fun open(
        endpoint: RelayEndpoint,
        room: RelayRoom,
    ): KeyguardRelayConnection {
        val connection = connector.open(endpoint, room)
        return KeyguardRelayConnection(
            client = connection.client,
            run = { runUntilClosed(connection.run) },
        )
    }

    override fun hold(endpoint: RelayEndpoint): KeyguardRelayHold {
        val hold = connector.hold(endpoint)
        return KeyguardRelayHold(
            state = hold.state,
            run = { runUntilClosed(hold.run) },
        )
    }

    /** Runs [run] until cancelled, or until the connector is closed: then it throws. */
    private suspend fun runUntilClosed(run: suspend () -> Unit): Nothing {
        if (isClosed) throw closedException()
        coroutineScope {
            launch { run() }
            // Returns once the connector is closed and its WebSockets are done.
            job.join()
            throw closedException()
        }
    }

    /** Closes every WebSocket of the connector, and ends its connections. */
    override fun close() {
        job.cancel()
    }

    private fun closedException() = TransportException("The relay connector is closed")
}
