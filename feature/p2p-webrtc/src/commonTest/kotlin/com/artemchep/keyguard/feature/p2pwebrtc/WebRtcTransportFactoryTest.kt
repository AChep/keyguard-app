package com.artemchep.keyguard.feature.p2pwebrtc

import com.artemchep.keyguard.feature.p2psync.transport.ConnectRole
import com.artemchep.keyguard.feature.p2psync.transport.Transport
import com.artemchep.keyguard.feature.p2psync.transport.TransportKind
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.feature.p2psync.transport.TransportSessionContext
import com.artemchep.keyguard.util.webrtc.WebRtcRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalAtomicApi::class)
class WebRtcTransportFactoryTest {
    private val runtimes = AtomicInt(0)

    private val factory = createFactory(connectTimeoutMs = SHORT_TIMEOUT_MS)

    private fun createFactory(connectTimeoutMs: Long) = WebRtcTransportFactory(
        config = WebRtcTransportConfig(
            bindAddresses = listOf("127.0.0.1:0"),
            connectTimeoutMs = connectTimeoutMs,
            offerResendMs = 200L,
        ),
        createRuntime = {
            runtimes.incrementAndFetch()
            WebRtcRuntime.create()
        },
    )

    @Test
    fun eachSessionGetsAWebRtcTransportThatConnects() = realTime {
        val hub = InMemorySignalingHub()
        val paths = MutableStateFlow(emptyList<TransportPath>())
        val sessionA = CoroutineScope(Dispatchers.Default + Job())
        val sessionB = CoroutineScope(Dispatchers.Default + Job())
        try {
            val a = transport(hub, "device-a", sessionA) { _, path -> paths.update { it + path } }
            val b = transport(hub, "device-b", sessionB)
            assertEquals(TransportKind.WEBRTC, a.kind)

            val connecting = async { a.connect("device-b", ConnectRole.INITIATOR) }
            val streamB = withTimeout(TIMEOUT) { b.connect("device-a", ConnectRole.RESPONDER) }
            val streamA = withTimeout(TIMEOUT) { connecting.await() }
            streamA.write(MESSAGE)
            assertContentEquals(MESSAGE, withTimeout(TIMEOUT) { streamB.read() })
            withTimeout(TIMEOUT) { paths.first { it.isNotEmpty() } }.forEach(::assertLoopbackPath)
            // One runtime per session, started by its first connection.
            assertEquals(2, runtimes.load())

            streamA.close()
            streamB.close()
        } finally {
            // Ending the sessions shuts their runtimes down.
            sessionA.coroutineContext.job.cancelAndJoin()
            sessionB.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun withoutTheLocalNetworkOnlyTurnIsTried() = realTime {
        val hub = InMemorySignalingHub()
        val paths = MutableStateFlow(emptyList<TransportPath>())
        val addPath = { _: String, path: TransportPath -> paths.update { it + path } }
        val sessionA = CoroutineScope(Dispatchers.Default + Job())
        val sessionB = CoroutineScope(Dispatchers.Default + Job())
        // Both attempts take all of the timeout; over loopback a connection opens well within it.
        val factory = createFactory(connectTimeoutMs = REFUSED_TIMEOUT_MS)
        try {
            val a = transport(hub, "device-a", sessionA, factory, allowLocalNetwork = false, onSelectedPath = addPath)
            val b = transport(hub, "device-b", sessionB, factory, allowLocalNetwork = false, onSelectedPath = addPath)
            // No TURN server is configured, so there is nothing to connect through; the
            // session falls back to the relay. Both sides try at once: one alone never connects.
            val connecting = async { assertFails { a.connect("device-b", ConnectRole.INITIATOR) } }
            assertFails { b.connect("device-a", ConnectRole.RESPONDER) }
            connecting.await()
            assertEquals(emptyList(), paths.value)
        } finally {
            sessionA.coroutineContext.job.cancelAndJoin()
            sessionB.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun transport(
        hub: InMemorySignalingHub,
        id: String,
        scope: CoroutineScope,
        from: WebRtcTransportFactory = factory,
        allowLocalNetwork: Boolean = true,
        onSelectedPath: (String, TransportPath) -> Unit = { _, _ -> },
    ): Transport = from
        .create(
            TransportSessionContext(
                localDeviceId = id,
                signaling = hub.join(id),
                iceServers = { emptyList() },
                scope = scope,
                allowLocalNetwork = allowLocalNetwork,
                onSelectedPath = onSelectedPath,
            ),
        )
        .single()

    private companion object {
        const val SHORT_TIMEOUT_MS = 5_000L
        const val REFUSED_TIMEOUT_MS = 2_000L
        val TIMEOUT = 20.seconds
        val MESSAGE = "hello".encodeToByteArray()
    }
}
