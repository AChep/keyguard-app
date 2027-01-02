package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.feature.p2psync.transport.TransportKind
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NativePeerConnectionTest {
    @Test
    fun forwardedStreamsNeverSubscribeToIceAndAnUnreportedIcePathIsUnknown() = runBlocking {
        val path = MutableStateFlow<TransportPath?>(TransportPath.HOST)
        val relay = nativePeerConnection(TransportKind.RELAY, path)
        assertEquals(NativePeerConnection(DKeyguardTransport.RELAY), relay.first())
        path.value = null
        assertEquals(NativePeerConnection(null), nativePeerConnection(TransportKind.WEBRTC, path).first())
        assertEquals(0, path.subscriptionCount.value)
    }

    @Test
    fun aDetailOnlyTracksTheAgreedSessionAndDropsItsPathOnReplacementAndClose() = runBlocking<Unit> {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val presence = NativeDevicePresence(a.manager, a.sessions)
        val path = MutableStateFlow<TransportPath?>(TransportPath.HOST)
        val stream = nativePeerConnection(TransportKind.WEBRTC, path)
        val first = MemoryLink(counter = AtomicLong())
        val second = MemoryLink(counter = AtomicLong())
        val observed = presence.connection(a.accountId, b.device).produceIn(this)
        suspend fun next() = withTimeout(10.seconds) { observed.receive() }
        try {
            assertNull(next())
            val left = launch { a.sessions.run(a.accountId, b.device, first.a, stream) }
            withTimeout(10.seconds) { a.sessions.peerSessions(a.accountId).first { b.device in it.running } }
            assertEquals(0, path.subscriptionCount.value)
            assertNull(presence.connection(a.accountId, b.device).first())
            val right = launch { b.sessions.run(b.accountId, a.device, first.b) }
            assertEquals(NativePeerConnection(DKeyguardTransport.LAN), next())
            assertNull(presence.connection("different", b.device).first())
            assertNull(presence.connection(a.accountId, a.device).first())
            path.value = TransportPath.SRFLX
            assertEquals(NativePeerConnection(DKeyguardTransport.STUN), next())
            path.value = TransportPath.RELAY
            assertEquals(NativePeerConnection(DKeyguardTransport.TURN), next())
            path.value = null
            assertEquals(NativePeerConnection(null), next())

            // A replacement is already registered but its Hellos have not agreed yet.
            val forwarded = nativePeerConnection(TransportKind.RELAY, path)
            val replacement = launch { a.sessions.run(a.accountId, b.device, second.a, forwarded) }
            assertNull(next())
            withTimeout(10.seconds) { path.subscriptionCount.first { it == 0 } }
            val peer = launch { b.sessions.run(b.accountId, a.device, second.b) }
            assertEquals(NativePeerConnection(DKeyguardTransport.RELAY), next())
            path.value = TransportPath.HOST
            withTimeout(10.seconds) { left.join() }
            right.cancelAndJoin()
            assertTrue(observed.tryReceive().isFailure)
            assertEquals(
                NativePeerConnection(DKeyguardTransport.RELAY),
                presence.connection(a.accountId, b.device).first(),
            )
            second.cut()
            assertNull(next())
            replacement.cancelAndJoin()
            peer.cancelAndJoin()
            assertTrue(presence.contact(a.accountId, a.device, b.device).first().lastMet != null)
        } finally {
            observed.cancel()
            first.cut()
            second.cut()
        }
    }

    @Test
    fun observingPresenceAloneAndLeavingTheDetailsDoNotKeepThePathActive() = runBlocking<Unit> {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val link = MemoryLink(counter = AtomicLong())
        val path = MutableStateFlow<TransportPath?>(TransportPath.HOST)
        val route = nativePeerConnection(TransportKind.WEBRTC, path)
        val presence = NativeDevicePresence(a.manager, a.sessions)
        val left = launch { a.sessions.run(a.accountId, b.device, link.a, route) }
        val right = launch { b.sessions.run(b.accountId, a.device, link.b) }
        try {
            withTimeout(10.seconds) {
                presence.presence(a.accountId).first { it[b.device]?.lastMet != null }
                assertEquals(0, path.subscriptionCount.value)
                val details = presence.connection(a.accountId, b.device).produceIn(this)
                path.subscriptionCount.first { it == 1 }
                details.cancel()
                path.subscriptionCount.first { it == 0 }
                assertTrue(b.device in a.sessions.running(a.accountId))
            }
        } finally {
            link.cut()
            left.cancelAndJoin()
            right.cancelAndJoin()
        }
    }
}
