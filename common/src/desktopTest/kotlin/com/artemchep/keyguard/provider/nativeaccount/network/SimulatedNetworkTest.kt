@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.provider.nativeaccount.network

import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimulatedNetworkTest {
    @Test
    fun `serialization overlaps propagation and the other direction`() = runTest {
        val wire = SimulatedNetwork(NetworkProfile("test", 16, 8, 200), 1, { currentTime })
        val message = ByteArray(1_000)
        wire.a.write(message)
        wire.a.write(message)
        wire.b.write(message)
        assertContentEquals(message, wire.a.read())
        assertEquals(600, currentTime)
        assertContentEquals(message, wire.b.read())
        assertEquals(1_100, currentTime)
        assertContentEquals(message, wire.b.read())
        assertEquals(2_100, currentTime)
        assertTrue(wire.empty)
    }

    @Test
    fun `a half-open link applies backpressure and wakes both sides on close`() = runTest {
        val profile = NetworkProfile.healthy.copy(bufferFrames = 1)
        val wire = SimulatedNetwork(profile, 1, { currentTime }, uploadStall = Stall(0))
        wire.a.write(byteArrayOf(1))
        val read = async { wire.b.read() }
        val writable = async { wire.a.awaitWritable() }
        wire.b.write(byteArrayOf(2))
        assertContentEquals(byteArrayOf(2), wire.a.read())
        advanceTimeBy(60_000)
        assertFalse(read.isCompleted)
        assertFalse(writable.isCompleted)
        wire.cut()
        runCurrent()
        assertNull(read.await())
        assertTrue(writable.isCompleted)
        assertEquals(1, wire.peakQueued)
    }

    @Test
    fun `jitter stays ordered and reproducible and a cut discards buffered frames`() = runTest {
        suspend fun trace(seed: Int): List<Delivery> {
            val wire = SimulatedNetwork(NetworkProfile.poor, seed, { currentTime }, cutAfter = 6)
            repeat(8) { wire.a.write(byteArrayOf(it.toByte())) }
            repeat(6) { assertContentEquals(byteArrayOf(it.toByte()), wire.b.read()) }
            assertNull(wire.b.read())
            assertNull(wire.a.read())
            return wire.trace
        }
        val first = trace(42)
        assertEquals(first, trace(42))
        assertTrue(first != trace(43))
        assertTrue(first.zipWithNext().all { (before, after) -> before.atMs <= after.atMs })
    }
}
