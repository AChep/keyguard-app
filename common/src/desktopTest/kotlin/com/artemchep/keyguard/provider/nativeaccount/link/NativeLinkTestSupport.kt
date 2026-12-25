package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.connectivity.ConnectivityService
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.transport.ClosableKeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardIceServers
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudgets
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncFailures
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals

/** TEST ONLY: short pauses and bounds, so the tests wait seconds, not minutes. */
internal val FAST_LINK_TIMINGS = NativeLinkTimings(
    initiatorMaxRetryMs = 300L,
    responderRetryMs = 200L,
    replacementFirstMessageMs = 3_000L,
    exchangeDeadlineMs = 20_000L,
    presenceGraceMs = 1_500L,
    // The tests time their rounds: no waits at random.
    mailboxPollJitter = 0.0,
    mailboxReconnectJitterMs = 0L,
)

/** TEST ONLY: a network that comes and goes. */
internal class TestConnectivity : ConnectivityService {
    val online = MutableStateFlow(true)

    override val availableFlow: Flow<Unit> = online.filter { it }.map { }

    /** The check throws, as it does on some devices. */
    @Volatile
    var broken = false

    override fun isInternetAvailable(): Boolean = if (broken) error("broken") else online.value
}

/** No ICE servers: the tests connect over relay forwarding, unless one gives some. */
private val testHttpClient: HttpClient by lazy {
    HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })
}

/**
 * TEST ONLY: the vault of one device with its links, on the [relay] through its real socket
 * path ([TestRelayWire]): each account's link dials its own [wire][wireOf], so a test sees what
 * the relay sees of it. [lock] closes the links as the vault's lock does; [unlock] makes them
 * again over the same database, with the device's process state thrown away.
 */
internal class LinkedVault(
    /** The device of the first account; its lock and sessions serve every account of the vault. */
    val device: SyncDevice,
    val relay: TestRelay,
    val connectivity: TestConnectivity = TestConnectivity(),
    private val timings: NativeLinkTimings = FAST_LINK_TIMINGS,
    /** The relay's queue slots as this device reaches them; a test may change the answers. */
    private val queues: KeyguardRelayQueues = relay.queues,
    /** The sessions the links run, the device's unless a test gives others. */
    private val sessions: () -> NativeSessions = { device.sessions },
    /** The transports of the rooms: relay forwarding unless a test gives others. */
    private val transportFactory: KeyguardTransportFactory = KeyguardTransportFactory.RelayOnly,
    /** The ICE servers of each connection to the relay: none unless a test gives some. */
    private val iceServers: () -> KeyguardIceServers = { KeyguardIceServers(testHttpClient) },
    /** The budget of each relay, of the process, as the app's root keeps it: it outlives a lock. */
    val relayBudgets: RelayQueueBudgets = RelayQueueBudgets(),
    private val beforeClose: () -> Unit = {},
    /**
     * How long a WebSocket takes to close once its session ended, as the close handshake of a
     * real one may: it stays open meanwhile.
     */
    private val closeDelayMs: Long = 0L,
    /** Sees the job each link opens its connection in, before it opens; a test may fail the open. */
    private val beforeOpen: (unlocked: Job) -> Unit = {},
) : AutoCloseable {
    /** Why the links do not reach the relay, as the vault keeps it. */
    val failures = NativeSyncFailures()

    private val wires = ConcurrentHashMap<String, TestRelayWire>()

    /** The links opened so far, by account. */
    val opened = ConcurrentHashMap<String, Int>()

    /** The relay connector of the last link of each account. */
    private val connectors = ConcurrentHashMap<String, ClosableKeyguardRelayConnector>()

    private val network = NativeLinkNetwork { accountId, unlocked ->
        opened.merge(accountId, 1, Int::plus)
        beforeOpen(unlocked)
        val wire = wireOf(accountId)
        val dialer = if (closeDelayMs > 0) SlowClosingDialer(wire, closeDelayMs) else wire
        val connector = ClosableKeyguardRelayConnector(dialerOf = { dialer }, parent = unlocked)
        connectors[accountId] = connector
        NativeLinkConnection(
            relayConnector = connector,
            iceServers = iceServers(),
            // The relay's queue slots, where it keeps them; else none.
            relayQueues = queues,
            onClose = {
                beforeClose()
                connector.close()
            },
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    var links: NativeLinks = newLinks()
        private set

    /** The WebSockets of the links of [accountId]. */
    fun wireOf(accountId: String = device.accountId): TestRelayWire = wires.getOrPut(accountId) { TestRelayWire(relay) }

    private fun newLinks(): NativeLinks {
        val cryptoGenerator = NativeCryptoGenerator()
        return NativeLinks(
            db = device.manager,
            crypto = testNativeCrypto,
            sessions = sessions(),
            network = network,
            transportFactory = transportFactory,
            cryptoGenerator = cryptoGenerator,
            cipherEncryptor = NativeCipherEncryptor(cryptoGenerator, Base64ServiceImpl()),
            connectivityService = connectivity,
            clock = device.clock,
            relayBudgets = relayBudgets,
            timings = timings,
            failures = failures,
        )
    }

    /** The relay connector of the last link of [accountId]. */
    fun connectorOf(accountId: String = device.accountId): ClosableKeyguardRelayConnector =
        connectors.getValue(accountId)

    /** Holds the link of [accountId], as the foreground does; cancelling the job lets it go. */
    fun hold(accountId: String = device.accountId): Job = scope.launch { links.hold(accountId) }

    /** The link of [accountId] while one runs. */
    suspend fun link(accountId: String = device.accountId): NativeAccountLink? = links.link(accountId)

    /** The vault locks. */
    fun lock() {
        links.close()
    }

    /** The vault is unlocked again: new sessions and links over the same database. */
    fun unlock() {
        device.restart()
        links = newLinks()
    }

    override fun close() {
        links.close()
        scope.cancel()
    }

    override fun toString(): String = device.toString()
}

/** TEST ONLY: a WebSocket of [inner] that stays open [closeMs] after its session ended, also a cancelled one. */
private class SlowClosingDialer(
    private val inner: RelayDialer,
    private val closeMs: Long,
) : RelayDialer {
    override suspend fun dial(session: suspend (RelayWire) -> RelayError?): RelayError? = inner.dial { wire ->
        try {
            session(wire)
        } finally {
            withContext(NonCancellable) { delay(closeMs) }
        }
    }
}

/** TEST ONLY: what [SyncDevice.synced] gives, read under the device's lock while its links run. */
internal suspend fun SyncDevice.syncedNow(): Map<String, List<String>> = manager.mutate("test") { synced() }.bind()

/** TEST ONLY: the name of the cipher [cipherId] on this device, read under its lock; null where it has none. */
internal suspend fun SyncDevice.nameOf(cipherId: String): String? =
    manager.mutate("test") { cipher(cipherId)?.data_?.name }.bind()

/** TEST ONLY: waits until [devices] hold and show the same, then checks it and each against a rebuild. */
internal suspend fun awaitSynced(vararg devices: SyncDevice) {
    eventually { devices.map { it.syncedNow() }.distinct().size == 1 }
    val first = devices.first()
    val held = first.syncedNow()
    devices.drop(1).forEach { other ->
        val theirs = other.syncedNow()
        held.keys.forEach { key -> assertEquals(held[key], theirs[key], "$first and $other differ in $key.") }
    }
    // Under the device's lock, so no arrival runs meanwhile.
    devices.forEach { it.checkAgainstRebuild() }
}
