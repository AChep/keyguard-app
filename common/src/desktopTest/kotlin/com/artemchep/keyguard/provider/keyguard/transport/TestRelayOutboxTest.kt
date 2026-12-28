package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.provider.keyguard.session.realTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class TestRelayOutboxTest {
    @Test
    fun `the test relay announces the production limits by default`() {
        assertEquals(TestRelay.PRODUCTION_LIMITS, TestRelay().limits)
        assertEquals(1L shl 20, TestRelay.PRODUCTION_LIMITS.queuedBytes)
    }

    @Test
    fun `the test relay closes a connection that does not take its frames as a slow consumer`() = realTime {
        val relay = TestRelay(limits = RelayLimits(queuedFrames = 4))
        val room = relay.room()
        val a = room.join()
        // B never takes what is forwarded to it.
        val b = room.join()
        val peer = b.id
        repeat(4) { a.forward(peer, ByteArray(10)) }
        assertEquals(0, relay.slowConsumers.get())

        a.forward(peer, ByteArray(10))
        assertEquals(1, relay.slowConsumers.get())
        assertIs<RelayState.Disconnected>(b.state.value)
    }
}
