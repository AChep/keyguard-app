package com.artemchep.keyguard.integration.p2p

import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.feature.p2psync.transport.PathReportingStream
import com.artemchep.keyguard.feature.p2psync.transport.Transport
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportContext
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NativeSyncE2eTest {
    @Test
    fun `a native session reconnects through a restarted forwarding relay`() =
        interruptedSession(Transports.relayOnly(), expectedPath = null)

    @Test
    fun `a direct WebRTC connection recovers from a cut during a native edit`() =
        interruptedSession(Transports.webRtcOnly(), expectedPath = TransportPath.HOST)

    @Test
    fun `devices that never overlap after pairing exchange native changes across a relay restart`() = mailboxExchange()

    /** The new device does not know the vault's relay: it gets it, and its relay storage, from the other device. */
    @Test
    fun `a device added by its own code at another relay exchanges native changes at the relay of the vault`() =
        RelayServer.start(requireToken = false).use { codeRelay ->
            // Off on the code's side: the vault has it on.
            mailboxExchange(P2pNetwork(relayUrl = codeRelay.url, relayStorage = false)) { codeRelay.close() }
        }

    private fun mailboxExchange(
        codeNetwork: P2pNetwork? = null,
        onPaired: () -> Unit = {},
    ) = p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
        nativeDevices(bed, Transports.relayOnly(), storage = true, codeNetwork) { a, b ->
            onPaired()
            val item = a.add("Mailbox only")
            assertTrue(item in a.transfers.sendingTo(b))
            val sent = a.links.exchangeResult(a.id)
            assertEquals(NativeFetchEnd.Done, sent.mailbox?.end)
            assertFalse(sent.done, "Leaving mail alone is not an exchange with the other device")
            assertNull(a.links.link(a.id))
            assertNull(a.transfers.connectionTo(b).first())
            assertFalse(item in a.transfers.sendingTo(b))
            assertNull(b.read(item))
            bed.relay.restart()
            val received = b.links.exchangeResult(b.id)
            assertTrue(received.done)
            assertEquals(NativeFetchEnd.Done, received.mailbox?.end)
            assertEquals("Mailbox only", b.read(item)?.name)
            b.assertSingleNoteEditFrom(item, a)
            assertNull(b.links.link(b.id))
            assertNull(b.transfers.connectionTo(a).first())
            val reply = b.add("Reply")
            assertEquals(NativeFetchEnd.Done, b.links.exchangeResult(b.id).mailbox?.end)
            assertTrue(a.links.exchange(a.id))
            assertEquals("Reply", a.read(reply)?.name)
            a.assertSingleNoteEditFrom(reply, b)
        }
    }
}

class NativeTurnSyncE2eTest {
    @Test
    fun `a native session recovers through packet loss and jitter on the TURN server`() {
        assumeTrue("Pass -Pkeyguard.p2pE2e.netem=true", System.getProperty("keyguard.p2pE2e.netem").toBoolean())
        check(System.getProperty("keyguard.p2pE2e.turn").toBoolean()) { "netem also requires the TURN suite" }
        CoturnContainer.start().use { coturn ->
            TurnNetworkDelay(coturn).use { delay ->
                delay.start()
                interruptedSession(Transports.turnOnly(), expectedPath = TransportPath.RELAY, turn = coturn.turn)
                delay.assertTraffic()
            }
        }
    }

    @Test
    fun `a TURN-only native session resumes an interrupted edit`() {
        assumeTrue("Pass -Pkeyguard.p2pE2e.turn=true", System.getProperty("keyguard.p2pE2e.turn").toBoolean())
        CoturnContainer.start().use { coturn ->
            runCatching {
                interruptedSession(Transports.turnOnly(), expectedPath = TransportPath.RELAY, turn = coturn.turn)
            }.onFailure { println(coturn.diagnostics()) }.getOrThrow()
        }
    }
}

private suspend fun nativeDevices(
    bed: P2pTestbed,
    factory: KeyguardTransportFactory,
    storage: Boolean,
    codeNetwork: P2pNetwork? = null,
    block: suspend (NativeE2eDevice, NativeE2eDevice) -> Unit,
) {
    fun device(name: String) = NativeE2eDevice(
        bed.device(name, factory, live = false, relayStorage = storage),
        factory,
    )
    device("Desktop").use { a ->
        device("Phone").use { b ->
            a.pair(b, codeNetwork = codeNetwork)
            block(a, b)
        }
    }
}

private fun interruptedSession(
    factory: KeyguardTransportFactory,
    expectedPath: TransportPath?,
    turn: RelayServer.Turn? = null,
) = p2pScenario(turn = turn, requireToken = false) { bed ->
    val network = InterruptedTransport(factory)
    val expected = when (expectedPath) {
        TransportPath.HOST -> DKeyguardTransport.LAN
        TransportPath.SRFLX -> DKeyguardTransport.STUN
        TransportPath.RELAY -> DKeyguardTransport.TURN
        null -> DKeyguardTransport.RELAY
    }
    nativeDevices(bed, network, storage = false) { a, b ->
        coroutineScope {
            val left = launch { a.links.hold(a.id) }
            val right = launch { b.links.hold(b.id) }
            try {
                val first = b.add("Before")
                withTimeout(60.seconds) {
                    while (a.read(first) == null || !a.settledWith(b) || !b.settledWith(a)) delay(50)
                    a.transfers.connectionTo(b).first { it?.transport == expected }
                    b.transfers.connectionTo(a).first { it?.transport == expected }
                }
                val initial = network.connections.get()
                network.armed.set(true)
                val body = "a".repeat(150_000)
                val item = a.add("Interrupted", body)
                withTimeout(20.seconds) { network.disconnected.await() }
                withTimeout(20.seconds) { a.transfers.connectionTo(b).first { it == null } }
                assertNull(b.read(item), "A partial frame sequence must not publish a row")
                val other = b.add("Saved offline")
                if (expectedPath == null) bed.relay.restart()
                network.resume.complete(Unit)
                withTimeout(90.seconds) {
                    while (b.read(item) == null || a.read(other) == null) delay(100)
                    while (!a.settledWith(b) || !b.settledWith(a)) delay(100)
                    a.transfers.connectionTo(b).first { it?.transport == expected }
                    b.transfers.connectionTo(a).first { it?.transport == expected }
                }
                assertTrue(network.connections.get() > initial)
                assertTrue(body == b.read(item)?.notes)
                b.assertSingleNoteEditFrom(item, a)
                assertEquals("Saved offline", a.read(other)?.name)
                a.assertSingleNoteEditFrom(other, b)
                assertEquals("Before", a.read(first)?.name)
                if (expectedPath != null) assertEquals(setOf(expectedPath), network.paths.toSet())
            } finally {
                network.resume.complete(Unit)
                left.cancelAndJoin()
                right.cancelAndJoin()
            }
        }
    }
}

/**
 * Preserve real signaling, encryption, data channels and flow control. Pace writes and close the
 * actual stream just after the first large frame, holding new connections until both peers save.
 */
private class InterruptedTransport(private val factory: KeyguardTransportFactory) : KeyguardTransportFactory {
    val armed = AtomicBoolean()
    val disconnected = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    val paths = ConcurrentHashMap.newKeySet<TransportPath>()
    val connections = AtomicInteger()

    override fun create(context: KeyguardTransportContext): List<Transport> = factory.create(context).map { transport ->
        object : Transport by transport {
            override suspend fun connect(
                peerId: String,
                role: ConnectRole,
            ): ByteStream {
                if (disconnected.isCompleted) resume.await()
                val raw = transport.connect(peerId, role)
                connections.incrementAndGet()
                val paced = object : ByteStream by raw {
                    override suspend fun write(bytes: ByteArray) {
                        delay(40L + bytes.size * 8L / 1_024)
                        (raw as? PathReportingStream)?.path?.value?.let(paths::add)
                        raw.write(bytes)
                        if (bytes.size > 24 * 1024 && armed.compareAndSet(true, false)) {
                            disconnected.complete(Unit)
                            raw.close()
                        }
                    }
                }
                return if (raw is PathReportingStream) {
                    object : PathReportingStream, ByteStream by paced {
                        override val path = raw.path
                    }
                } else {
                    paced
                }
            }
        }
    }
}
