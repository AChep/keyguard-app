@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkTimings
import com.artemchep.keyguard.provider.nativeaccount.link.awaitExchange
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeExchangeDeadlineTest {
    private val timings = NativeLinkTimings()

    @Test
    fun `a slow note keeps both waits alive until each driver finishes`() = runTest {
        NetworkTrial(testScheduler).use { trial ->
            val a = trial.device()
            val b = trial.pair(a)
            val large = noteRow("Steady", notes = "x".repeat(180_000))
            a.saved(NativeChange.NewItem(large))
            // A single unread frame puts real back pressure on the writer too.
            val wire = SimulatedNetwork(NetworkProfile.poor.copy(bufferFrames = 1), 42, { testScheduler.currentTime })
            val sender = launch { a.sessions.run(a.accountId, b.device, wire.a) }
            val receiver = launch { b.sessions.run(b.accountId, a.device, wire.b) }
            try {
                testScheduler.runCurrent()
                val sent = async { a.waitFor(b) }
                val received = async { b.waitFor(a) }
                delay(timings.exchangeDeadlineMs + 1)
                assertFalse(sent.isCompleted)
                assertFalse(received.isCompleted)
                assertNull(b.cipher(large.cipherId))
                assertTrue(sent.await())
                assertTrue(received.await())
                assertTrue(testScheduler.currentTime < timings.exchangeLimitMs)
                assertNull(b.sessions.transferIdleMs(b.accountId, a.device))
                assertEquals(large.notes, b.cipher(large.cipherId)?.data_?.notes)
                assertComplete(a, b)
            } finally {
                wire.cut()
                sender.cancelAndJoin()
                receiver.cancelAndJoin()
            }
        }
    }

    private suspend fun SyncDevice.waitFor(other: SyncDevice): Boolean {
        var done = false
        timings.awaitExchange({ sessions.transferIdleMs(accountId, other.device) }) {
            done = sessions.awaitSettled(accountId, other.device)
        }
        return done
    }

    @Test
    fun `a stalled partial note gets only the remaining idle allowance`() = runTest {
        NetworkTrial(testScheduler).use { trial ->
            val a = trial.device()
            val b = trial.pair(a)
            val note = noteRow("Interrupted", notes = "y".repeat(180_000))
            a.saved(NativeChange.NewItem(note))
            // Hello, Ends and four full frames arrive. Later writes can queue but never arrive.
            val wire = SimulatedNetwork(NetworkProfile.poor, 42, { testScheduler.currentTime }, uploadStall = Stall(6))
            val sender = launch { a.sessions.run(a.accountId, b.device, wire.a) }
            val receiver = launch { b.sessions.run(b.accountId, a.device, wire.b) }
            try {
                testScheduler.runCurrent()
                assertFalse(b.waitFor(a))
                val last = wire.trace.last { it.fromA }.atMs
                assertTrue(last < timings.exchangeDeadlineMs && testScheduler.currentTime > timings.exchangeDeadlineMs)
                assertEquals(last + timings.exchangeIdleMs, testScheduler.currentTime)
                assertNull(b.cipher(note.cipherId))
            } finally {
                wire.cut()
                sender.cancelAndJoin()
                receiver.cancelAndJoin()
            }
            assertNull(b.sessions.transferIdleMs(b.accountId, a.device))
        }
    }

    @Test
    fun `no progress stops on time and continuous activity cannot restart or outlive a pass`() = runTest {
        timings.awaitExchange({ null }) { awaitCancellation() }
        assertEquals(timings.exchangeDeadlineMs, testScheduler.currentTime)
        val start = testScheduler.currentTime
        var passes = 0
        var cancelled = 0
        timings.awaitExchange({ 0L }) {
            passes++
            try {
                awaitCancellation()
            } finally {
                cancelled++
            }
        }
        assertEquals(timings.exchangeLimitMs, testScheduler.currentTime - start)
        assertEquals(1, passes)
        assertEquals(1, cancelled)
    }

    @Test
    fun `caller cancellation during an extension releases the running exchange`() = runTest {
        var released = false
        val job = launch {
            timings.awaitExchange({ 0L }) {
                try {
                    awaitCancellation()
                } finally {
                    released = true
                }
            }
        }
        delay(timings.exchangeDeadlineMs + 1)
        assertFalse(released)
        job.cancelAndJoin()
        assertTrue(released)
        assertEquals(timings.exchangeDeadlineMs + 1, testScheduler.currentTime)
    }
}
