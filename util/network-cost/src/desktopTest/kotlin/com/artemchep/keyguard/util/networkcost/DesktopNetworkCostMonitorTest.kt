package com.artemchep.keyguard.util.networkcost

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

private const val HANDLE = 7L

/** Answers each wait from [answers]; close wakes the wait, and opens and closes are counted. */
private class FakeBridge(
    private val handle: Long = HANDLE,
    /** [open] returns once this opens. */
    private val openGate: CountDownLatch = CountDownLatch(0),
) : NetworkCostBridge {
    val answers = LinkedBlockingQueue<Int>()
    val lasts: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    val timeouts: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    val opens = AtomicInteger()
    val closes = AtomicInteger()

    override fun open(): Long {
        opens.incrementAndGet()
        openGate.await()
        return handle
    }

    override fun waitChange(handle: Long, last: Int, timeoutMillis: Long): Int {
        assertEquals(HANDLE, handle)
        lasts += last
        timeouts += timeoutMillis
        return answers.take()
    }

    override fun close(handle: Long) {
        assertEquals(HANDLE, handle)
        closes.incrementAndGet()
        answers.put(NETWORK_COST_NONE)
    }
}

class DesktopNetworkCostMonitorTest {
    @Test
    fun firstValueIsTheCurrentCost() = runBlocking<Unit> {
        val bridge = FakeBridge()
        bridge.answers.put(2)
        val monitor = DesktopNetworkCostMonitor(10.seconds, bridge)
        assertEquals(NetworkCost.METERED, withTimeout(5.seconds) { monitor.cost.first() })
        assertEquals(NETWORK_COST_NONE, bridge.lasts.first())
        assertEquals(10_000L, bridge.timeouts.first())
    }

    @Test
    fun changesPropagateOnce() = runBlocking<Unit> {
        val bridge = FakeBridge()
        val monitor = DesktopNetworkCostMonitor(10.seconds, bridge)
        val values = Channel<NetworkCost>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.Default) {
            monitor.cost.collect { values.send(it) }
        }
        withTimeout(5.seconds) {
            bridge.answers.put(1)
            assertEquals(NetworkCost.UNMETERED, values.receive())
            bridge.answers.put(2)
            assertEquals(NetworkCost.METERED, values.receive())
            // A timed-out wait answers the same cost again; the flow drops it.
            bridge.answers.put(2)
            bridge.answers.put(0)
            assertEquals(NetworkCost.UNKNOWN, values.receive())
        }
        collector.cancelAndJoin()
        assertEquals(listOf(NETWORK_COST_NONE, 1, 2, 2, 0), bridge.lasts.toList())
        assertTrue(values.tryReceive().isFailure)
    }

    @Test
    fun cancellationClosesOnce() = runBlocking<Unit> {
        val bridge = FakeBridge()
        bridge.answers.put(1)
        val monitor = DesktopNetworkCostMonitor(10.seconds, bridge)
        withTimeout(5.seconds) { monitor.cost.first() }
        assertEquals(1, bridge.opens.get())
        assertEquals(1, bridge.closes.get())
    }

    @Test
    fun cancellationWhileOpeningClosesOnce() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val bridge = FakeBridge(openGate = gate)
        val monitor = DesktopNetworkCostMonitor(10.seconds, bridge)
        val collector = launch(Dispatchers.Default) { monitor.cost.collect() }
        withTimeout(5.seconds) {
            while (bridge.opens.get() == 0) delay(10)
        }
        collector.cancelAndJoin()
        assertEquals(0, bridge.closes.get())
        // The thread finds the flow cancelled and closes the handle itself.
        gate.countDown()
        withTimeout(5.seconds) {
            while (bridge.closes.get() == 0) delay(10)
        }
        assertEquals(1, bridge.closes.get())
        assertTrue(bridge.lasts.isEmpty())
    }

    @Test
    fun missingLibraryEmitsUnknownOnceAndCompletes() = runBlocking<Unit> {
        val bridge = FakeBridge(handle = 0L)
        val monitor = DesktopNetworkCostMonitor(10.seconds, bridge)
        assertEquals(listOf(NetworkCost.UNKNOWN), withTimeout(5.seconds) { monitor.cost.toList() })
        assertTrue(bridge.lasts.isEmpty())
        assertEquals(0, bridge.closes.get())
    }

    @Test
    fun nativeMonitorAnswersPromptly() = runBlocking<Unit> {
        // Gradle points the loader at the library built for this host.
        withTimeout(5.seconds) { DesktopNetworkCostMonitor().cost.first() }
    }

    @Test
    fun nativeCloseWakesABlockedWait() {
        val handle = NativeNetworkCost.open()
        assertNotEquals(0L, handle)
        try {
            val current = NativeNetworkCost.waitChange(handle, NETWORK_COST_NONE, 0L)
            assertTrue(current in 0..2, "$current")
            val result = AtomicInteger(Int.MIN_VALUE)
            val waiter = thread {
                result.set(NativeNetworkCost.waitChange(handle, current, 60_000L))
            }
            Thread.sleep(100)
            val closed = System.nanoTime()
            NativeNetworkCost.close(handle)
            waiter.join(5_000L)
            val elapsed = (System.nanoTime() - closed).nanoseconds
            assertFalse(waiter.isAlive)
            assertEquals(NETWORK_COST_NONE, result.get())
            assertTrue(elapsed < 1.seconds, "$elapsed")
        } finally {
            // Closing again is harmless.
            NativeNetworkCost.close(handle)
        }
        // A closed handle finds nothing.
        assertEquals(NETWORK_COST_NONE, NativeNetworkCost.waitChange(handle, NETWORK_COST_NONE, 0L))
    }
}
