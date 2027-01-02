package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class NativeDeviceDiagnosticsTest {
    @Test
    fun sizeRefusalsRequireTheSameRegistrationStateAndAllKeysForEachReceiver() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val large = List(NATIVE_LEAVE_ROWS) { Id.of(byteArrayOf((it / 256).toByte(), it.toByte())) }
        val rows = NativeOutboxIds(entries = large)
        val last = NativeOutboxIds(statements = listOf(large.last()))
        a.locked { db ->
            val store = a.store()
            val number = store.stateNumber()
            val outbox = NativeOutbox(db, a.accountId)
            outbox.clear()
            outbox.add(b.device, rows, 0)
            outbox.add(c.device, last, 0)
            fun pending(
                local: Id = a.device,
                version: Long = number,
            ) = pendingMailboxBlocks(
                db,
                store,
                mapOf(
                    b.device to NativeMailboxBlock(local, version, rows),
                    c.device to NativeMailboxBlock(local, version, last),
                ),
            )

            assertEquals(setOf(b.device, c.device), pending())
            assertTrue(pending(local = b.device).isEmpty())
            assertTrue(pending(version = number + 1).isEmpty())
            outbox.remove(b.device, NativeOutboxIds(entries = listOf(large.last())))
            // Same ID but a different kind on B and the original entry on C.
            outbox.add(b.device, last, 0)
            outbox.add(c.device, NativeOutboxIds(entries = listOf(large.last())), 0)
            assertEquals(setOf(c.device), pending())
            outbox.removeAll(c.device)
            assertTrue(pending().isEmpty())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun senderPausesExpireOnTheUtcBoundaryAndFollowWallClockCorrections() = runTest {
        val midnight = Instant.parse("2027-01-02T00:00:00Z")
        val local = Id.of(byteArrayOf(1))
        val peer = Id.of(byteArrayOf(2))
        val now = midnight - 50.milliseconds
        var correction = 0.days
        val clock = object : Clock {
            override fun now(): Instant = now + testScheduler.currentTime.milliseconds + correction
        }
        val senders = mapOf(
            peer to NativeSessions.SenderPause(local, intakeDay(now)),
            Id.of(byteArrayOf(3)) to NativeSessions.SenderPause(local, intakeDay(now) - 1),
            Id.of(byteArrayOf(4)) to NativeSessions.SenderPause(null, intakeDay(now)),
        )
        val observations = dailyLimits(senders, clock).produceIn(backgroundScope)
        val active = mapOf(peer to NativeDeviceIssue.DailyLimit(local, midnight))
        assertEquals(active, observations.receive())
        advanceTimeBy(49.milliseconds)
        runCurrent()
        assertTrue(observations.tryReceive().isFailure)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertTrue(observations.receive().isEmpty())
        correction = -1.days
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(active, observations.receive())
        correction = 1.days
        advanceTimeBy(1.minutes)
        runCurrent()
        assertTrue(observations.receive().isEmpty())
    }
}
