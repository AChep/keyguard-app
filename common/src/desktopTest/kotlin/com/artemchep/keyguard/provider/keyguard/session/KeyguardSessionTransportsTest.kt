package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.common.model.DKeyguardPeerStatus
import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.NeverOpeningTransport
import com.artemchep.keyguard.provider.keyguard.transport.SettledTransport
import com.artemchep.keyguard.provider.keyguard.transport.turnIceServers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which transports carry a session: the ones both devices list in their hellos, raced,
 * WebRTC with a head start. Linked apps with real Noise handshakes over an in-memory relay.
 */
class KeyguardSessionTransportsTest {
    @Test
    fun `a device without WebRTC is reached over the relay with no wait on WebRTC`() = realTime {
        val webRtc = NeverOpeningTransport()
        // The device with the smaller id dials: give it WebRTC, and the other one, a watch, none.
        val (low, high) = List(2) { newTestDevice("Device $it") }.sortedBy { it.deviceId }
        val factory = KeyguardTransportFactory { context ->
            if (context.session.localDeviceId == low.deviceId) {
                listOf(webRtc, context.relayForward)
            } else {
                listOf(context.relayForward)
            }
        }
        KeyguardSessionTestGroup(size = 2, transportFactory = factory, identities = listOf(high, low)).use { group ->
            val (watch, phone) = group.devices
            watch.startLive()
            phone.startLive()
            awaitConnected(phone, watch)
            awaitStatus(phone) { status -> status.transportOf(watch) == DKeyguardTransport.RELAY }
            assertEquals(0, webRtc.attempts.get())
        }
    }

    @Test
    fun `a WebRTC connection that does not open loses the race to the relay`() = realTime {
        val webRtc = NeverOpeningTransport()
        val factory = KeyguardTransportFactory { context -> listOf(webRtc, context.relayForward) }
        KeyguardSessionTestGroup(size = 2, transportFactory = factory, headStartMs = 50L).use { group ->
            val (a, b) = group.devices
            a.startLive()
            b.startLive()
            awaitConnected(a, b)
            awaitStatus(a) { status -> status.transportOf(b) == DKeyguardTransport.RELAY }
            // WebRTC was tried, and never had to give up for the relay to start.
            assertTrue(webRtc.attempts.get() > 0)
        }
    }

    @Test
    fun `a session over TURN moves to a new connection before its credentials expire`() = realTime {
        val connections = AtomicInteger()
        val factory = KeyguardTransportFactory { context ->
            listOf(SettledTransport(context, TransportPath.RELAY, connections))
        }
        val group = KeyguardSessionTestGroup(
            size = 2,
            transportFactory = factory,
            iceServers = { turnIceServers(ttlSeconds = 2) },
        )
        group.use {
            val (a, b) = group.devices
            a.startLive()
            b.startLive()
            awaitConnected(a, b)
            awaitStatus(a) { status -> status.transportOf(b) == DKeyguardTransport.TURN }
            // Both devices connect again at once: the peer never shows offline.
            val offline = AtomicInteger()
            val watcher = a.scope.launch {
                a.status().filterNotNull().collect { status ->
                    if (status.peers[b.deviceId] == DKeyguardPeerStatus.Connection.Offline) offline.incrementAndGet()
                }
            }
            // Credentials of 2 seconds: a session lasts 1.8 seconds of them. Each connection is
            // seen from both ends.
            eventually { connections.get() >= 4 }
            a.addForwarder("After a reconnect")
            eventually { "After a reconnect" in b.forwarders() }
            watcher.cancel()
            assertEquals(0, offline.get())
        }
    }

    @Test
    fun `a session over TURN moves before its credentials expire, whatever path another connection took`() =
        realTime {
            val connections = AtomicInteger()
            // The room hears of a direct path, as it would of another connection to the peer:
            // the path of the session's own connection decides.
            val factory = KeyguardTransportFactory { context ->
                listOf(SettledTransport(context, TransportPath.RELAY, connections, roomPath = TransportPath.SRFLX))
            }
            val group = KeyguardSessionTestGroup(
                size = 2,
                transportFactory = factory,
                iceServers = { turnIceServers(ttlSeconds = 1) },
            )
            group.use {
                val (a, b) = group.devices
                a.startLive()
                b.startLive()
                awaitConnected(a, b)
                awaitStatus(a) { status -> status.transportOf(b) == DKeyguardTransport.STUN }
                // Credentials of 1 second: a session lasts 0.9 seconds of them. Each connection
                // is seen from both ends.
                eventually { connections.get() >= 4 }
            }
        }

    @Test
    fun `a direct session never moves for its TURN credentials`() = realTime {
        val connections = AtomicInteger()
        val factory = KeyguardTransportFactory { context ->
            listOf(SettledTransport(context, TransportPath.SRFLX, connections))
        }
        val group = KeyguardSessionTestGroup(
            size = 2,
            transportFactory = factory,
            iceServers = { turnIceServers(ttlSeconds = 1) },
        )
        group.use {
            val (a, b) = group.devices
            a.startLive()
            b.startLive()
            awaitConnected(a, b)
            awaitStatus(a) { status -> status.transportOf(b) == DKeyguardTransport.STUN }
            // Past the 0.9 seconds that a session over TURN would last.
            delay(1_500L)
            // One connection, seen from both ends.
            assertEquals(2, connections.get())
        }
    }

    private fun KeyguardSessionStatus.transportOf(peer: SessionTestDevice): DKeyguardTransport? =
        (peers[peer.deviceId] as? DKeyguardPeerStatus.Connection.Connected)?.transport
}
