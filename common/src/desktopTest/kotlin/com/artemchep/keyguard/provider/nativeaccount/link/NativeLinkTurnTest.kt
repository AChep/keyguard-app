package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.SettledTransport
import com.artemchep.keyguard.provider.keyguard.transport.StalledWrites
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.turnIceServers
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The links of a native account on connections through TURN: a session moves to a new stream
 * before the TURN credentials this device gave it run out, at once and in the same room.
 * Relay forwarding passes for WebRTC there, see [SettledTransport].
 */
class NativeLinkTurnTest {
    @Test
    fun `a session over TURN moves to a new stream before its credentials expire, in the same room`() = realTime {
        val connections = AtomicInteger()
        turnLinks(connections) { syncs, joins ->
            val before = joins()
            // Credentials of 2 seconds: a stream lasts 1.8 seconds of them.
            eventually { connections.get() >= 6 }
            syncs("After a move")
            // Not one room was left and joined again for it.
            assertEquals(before, joins())
        }
    }

    @Test
    fun `a stream over TURN that fails to close moves all the same, in the same room`() = realTime {
        val connections = AtomicInteger()
        val failedCloses = AtomicInteger()
        turnLinks(connections, failedCloses) { syncs, joins ->
            val before = joins()
            eventually { connections.get() >= 6 }
            assertTrue(failedCloses.get() > 0)
            syncs("After a failed close")
            // Not one room was left and joined again for it.
            assertEquals(before, joins())
        }
    }

    @Test
    fun `a write that waits as a stream over TURN moves ends that stream, not the room`() = realTime {
        val connections = AtomicInteger()
        val stalled = StalledWrites()
        turnLinks(connections, stalledWrites = stalled) { syncs, joins ->
            val before = joins()
            // The link stops draining: a write waits for it until the stream is closed to move
            // to a new connection, and then fails.
            stalled.on.set(true)
            coroutineScope {
                launch { syncs("After a failed write") }
                eventually { stalled.failed.get() > 0 }
                stalled.on.set(false)
            }
            // Not one room was left and joined again for it.
            assertEquals(before, joins())
        }
    }

    /**
     * Runs [block] once two devices of one account synced over [SettledTransport] on TURN, with
     * credentials of 2 seconds. The room hears of a direct path, as it would of another
     * connection to the peer: the path of each stream's own connection decides. [block] gets
     * what syncs an item from the first device to the second, and the rooms joined so far.
     */
    private suspend fun turnLinks(
        connections: AtomicInteger,
        failedCloses: AtomicInteger? = null,
        stalledWrites: StalledWrites? = null,
        block: suspend (syncs: suspend (String) -> Unit, joins: () -> List<Int>) -> Unit,
    ) {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val factory = KeyguardTransportFactory { context ->
            listOf(
                SettledTransport(
                    context = context,
                    path = TransportPath.RELAY,
                    connections = connections,
                    roomPath = TransportPath.SRFLX,
                    failedCloses = failedCloses,
                    stalledWrites = stalledWrites,
                ),
            )
        }
        val vaults = listOf(a, b).map { device ->
            LinkedVault(device, relay, transportFactory = factory, iceServers = { turnIceServers(ttlSeconds = 2) })
        }
        try {
            vaults.forEach { it.hold() }
            val syncs: suspend (String) -> Unit = { name ->
                val row = noteRow(name)
                a.saved(NativeChange.NewItem(row))
                eventually { b.nameOf(row.cipherId) == name }
            }
            syncs("First")
            block(syncs) { vaults.map { it.wireOf().joins.get() } }
        } finally {
            vaults.forEach { it.close() }
        }
    }
}
