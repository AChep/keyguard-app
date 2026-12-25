package com.artemchep.keyguard.provider.keyguard.transport

import io.ktor.client.HttpClient
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    /**
     * Connects to the relay at [endpoint] now where its WebSocket waits to connect again, see
     * [RelayHub.wake]; else does nothing. For what a user or a sync asked for, never for what a
     * peer did.
     */
    fun wake(endpoint: RelayEndpoint) = Unit

    /**
     * Suspends until every WebSocket of the connector that no room or hold keeps any more
     * closed, each once it wrote what its rooms queued, or gave up; at once for a connector
     * whose WebSockets close at once.
     */
    suspend fun awaitDrained() = Unit

    /**
     * Cuts the drains of the connector, now and later: the seat of a room that stopped leaves at
     * once, and what it still queued is dropped; every WebSocket that no room or hold keeps any
     * more closes at once, one that drains too. The rooms and holds that run keep their
     * WebSockets. Nothing to cut for a connector whose WebSockets close at once.
     */
    fun cutDrains() = Unit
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
    /** Whether a WebSocket whose rooms all stopped first writes what they queued, see [RelayHub]. */
    private val drains: Boolean = false,
) : KeyguardRelayConnector {
    /**
     * Runs the WebSockets of every relay for the life of the app. A WebSocket closes as soon as
     * its last room stops: nothing would cut its drain short as the vault locks.
     */
    constructor(
        httpClient: HttpClient,
    ) : this(
        dialerOf = { endpoint -> KtorRelayDialer(httpClient, endpoint) },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    private data class Key(
        val webSocketUrl: String,
        val token: String?,
    ) {
        constructor(endpoint: RelayEndpoint) : this(endpoint.webSocketUrl, endpoint.token)
    }

    private val lock = SynchronizedObject()

    private val hubs = mutableMapOf<Key, RelayHub>()

    /** Set once the drains are cut: a hub made later starts cut. */
    private var cut = false

    override fun open(
        endpoint: RelayEndpoint,
        room: RelayRoom,
    ): KeyguardRelayConnection = hub(endpoint).open(room.id)

    /** Holds a connection on the WebSocket the rooms of the relay share, see [RelayHub.hold]. */
    override fun hold(endpoint: RelayEndpoint): KeyguardRelayHold = hub(endpoint).hold()

    override fun wake(endpoint: RelayEndpoint) {
        synchronized(lock) { hubs[Key(endpoint)] }?.wake()
    }

    private fun hub(endpoint: RelayEndpoint): RelayHub = synchronized(lock) {
        hubs.getOrPut(Key(endpoint)) {
            RelayHub(
                dialer = dialerOf(endpoint),
                scope = scope,
                drains = drains,
            ).also { if (cut) it.cutDrains() }
        }
    }

    override suspend fun awaitDrained() {
        synchronized(lock) { hubs.values.toList() }.forEach { it.awaitDrained() }
    }

    override fun cutDrains() {
        synchronized(lock) {
            cut = true
            hubs.values.toList()
        }.forEach { it.cutDrains() }
    }
}

/**
 * A relay connector of one owner, such as one native account, that shares nothing with the
 * app's own [KtorKeyguardRelayConnector] or with another of its kind: its rooms put their
 * own WebSocket to each relay, so the relay sees a peer id of its own; the rooms of the
 * owner share it, as in [RelayHub].
 *
 * A WebSocket whose rooms and holds all stopped first writes what they queued, for a bounded
 * time, see [RelayHub]; [awaitDrained] waits for that, and [cutDrains] cuts it. [close] ends
 * it, and so does the end of its parent job: its WebSockets close at once, those that drain
 * too, and the run of each of its connections throws a [TransportException], which ends the
 * room; a connection opened after it throws at once.
 */
class ClosableKeyguardRelayConnector internal constructor(
    dialerOf: (RelayEndpoint) -> RelayDialer,
    /** Ends the connector as it ends, such as the vault's lock; none by default. */
    parent: Job? = null,
) : KeyguardRelayConnector, AutoCloseable {
    /** Connects over ktor WebSockets; [httpClient] must have them installed. */
    constructor(
        httpClient: HttpClient,
        /** Ends the connector as it ends, such as the vault's lock; none by default. */
        parent: Job? = null,
    ) : this(
        dialerOf = { endpoint -> KtorRelayDialer(httpClient, endpoint) },
        parent = parent,
    )

    /** Runs the WebSockets until [close], or until the parent ends. */
    private val job = SupervisorJob(parent)

    private val connector = KtorKeyguardRelayConnector(
        dialerOf = dialerOf,
        scope = CoroutineScope(job + Dispatchers.Default),
        // Its owner closes it: that cuts a drain short.
        drains = true,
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

    override fun wake(endpoint: RelayEndpoint) = connector.wake(endpoint)

    override suspend fun awaitDrained() = connector.awaitDrained()

    override fun cutDrains() = connector.cutDrains()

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
