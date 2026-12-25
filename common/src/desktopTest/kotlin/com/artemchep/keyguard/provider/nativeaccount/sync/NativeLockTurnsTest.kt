package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The sessions of a device share the vault's one lock, a mutex that serves its waiters in order,
 * and take it for one slice at a time: a peer that
 * keeps handing entries does not keep a removal handed in another session from being taken.
 */
class NativeLockTurnsTest {
    private fun SyncDevice.entries(): Int = rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1).size

    private fun SyncDevice.isActive(device: Id): Boolean = locked { device in activeDevices(store()) }

    @Test
    fun `a removal handed in one session is taken while another session still hands entries`() = runBlocking {
        val a = firstDevice("A")
        val c = pairDevice(a, "C")
        val d = pairDevice(a, "D")
        val b = pairDevice(a, "B")
        // C hears of D and B from A.
        handOverByHand(a, c).bundles.forEach { takeByHand(c, a, it) }
        // B holds none of these: A hands it every entry, a few rows a slice.
        repeat(ROUNDS) { round ->
            a.saved(*Array(ITEMS) { NativeChange.NewItem(noteRow("A $round $it", notes = "Text")) })
        }
        a.sliceRows = SLICE_ROWS
        a.restart()
        b.checkArrivals = false
        val total = a.entries()
        assertTrue(total >= ROUNDS * ITEMS, "A holds $total entries.")
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        try {
            withTimeout(WAIT_MILLIS) { while (b.arrivals.get() < STARTED) delay(POLL_MILLIS) }
            println("B took ${b.arrivals.get()} bundles, holds ${b.entries()} of $total entries.")
            // C removes D, and hands B the removal in a session of its own, while A still hands B entries.
            assertIs<NativeHostAnswer.Signed>(c.removeDevice(d.device))
            val cb = link(c, b, counter)
            try {
                val arrivalsAtStart = b.arrivals.get()
                withTimeout(WAIT_MILLIS) { while (b.isActive(d.device)) delay(POLL_MILLIS) }
                println("B took the removal.")
                val held = b.entries()
                val arrivalsAtRemoval = b.arrivals.get()
                assertTrue(held < total, "The removal was taken only once A had handed B all $total entries.")
                assertTrue(b.sessions.isOpen(b.accountId, a.device), "B's session with A ended.")
                // A went on handing B entries after the removal was taken.
                withTimeout(WAIT_MILLIS) { while (b.entries() < total) delay(POLL_MILLIS) }
                assertTrue(b.arrivals.get() > arrivalsAtRemoval, "Nothing arrived after the removal.")
                println(
                    "The removal was taken after ${arrivalsAtRemoval - arrivalsAtStart} arrivals, " +
                        "with $held of $total entries held; longest hold of B's lock: ${b.lockHolds.longest}.",
                )
            } finally {
                cb.jobs.forEach { it.cancelAndJoin() }
            }
            awaitQuiet(counter, ab)
        } finally {
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        assertEquals(total, b.entries())
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod") // Two sessions, the gates that order them, and what each saw.
    @Test
    fun `a removal handed while the busy session holds the lock waits behind it and is taken before its next slice`() =
        runBlocking {
            val a = firstDevice("A")
            val c = pairDevice(a, "C")
            val d = pairDevice(a, "D")
            val b = pairDevice(a, "B")
            // C hears of D and B from A.
            handOverByHand(a, c).bundles.forEach { takeByHand(c, a, it) }
            // B holds none of these: A hands it every entry, a few rows a slice.
            repeat(ROUNDS) { round ->
                a.saved(*Array(ITEMS) { NativeChange.NewItem(noteRow("A $round $it", notes = "Text")) })
            }
            a.sliceRows = SLICE_ROWS
            a.restart()
            b.checkArrivals = false
            val total = a.entries()
            // The coroutine of B's session with A that takes each arrival from A, and the one of
            // B's session with C that takes the removal; each marked when it read a bundle, so
            // that its next hold of the lock is that bundle's arrival.
            val fromA = AtomicReference<Job?>()
            val fromC = AtomicReference<Job?>()
            val readA = AtomicBoolean(false)
            val armed = AtomicBoolean(false)
            // Once armed: A's next arrival waits before the lock until C's removal was read; that
            // waits until A's arrival holds the lock, which A's holds until the gate opens.
            val aBlocked = CompletableDeferred<Unit>()
            val aGo = CompletableDeferred<Unit>()
            val cRead = CompletableDeferred<Unit>()
            val aInside = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            // Each arrival from A after the arming, and whether D was still active when it took the lock.
            val arrivals = ConcurrentLinkedQueue<Boolean>()
            b.onBundleRead = { peer, bundle ->
                val job = currentCoroutineContext()[Job]
                if (peer == a.device) {
                    fromA.set(job)
                    readA.set(true)
                    if (armed.get() && aBlocked.complete(Unit)) aGo.await()
                }
                if (peer == c.device && (bundle.statements.isNotEmpty() || bundle.removals.isNotEmpty())) {
                    fromC.set(job)
                    if (cRead.complete(Unit)) aInside.await()
                }
            }
            b.insideLock = { caller ->
                val arrivalOfA = caller != null && caller === fromA.get() && readA.getAndSet(false)
                if (arrivalOfA && armed.get()) {
                    // Under the lock: what B holds now, read without taking it again.
                    arrivals += d.device in activeDevices(b.store())
                    if (aInside.complete(Unit)) gate.await()
                }
            }
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            try {
                withTimeout(WAIT_MILLIS) { while (b.arrivals.get() < STARTED) delay(POLL_MILLIS) }
                // Both sessions of B up.
                val cb = link(c, b, counter)
                try {
                    withTimeout(WAIT_MILLIS) {
                        while (!b.sessions.isOpen(b.accountId, c.device) || !c.sessions.isOpen(c.accountId, b.device)) {
                            delay(POLL_MILLIS)
                        }
                    }
                    armed.set(true)
                    withTimeout(WAIT_MILLIS) { aBlocked.await() }
                    // C removes D and hands B the removal in its own session.
                    assertIs<NativeHostAnswer.Signed>(c.removeDevice(d.device))
                    withTimeout(WAIT_MILLIS) { cRead.await() }
                    val held = b.entries()
                    // A's arrival takes B's lock and holds it; the removal waits for the lock behind it.
                    aGo.complete(Unit)
                    withTimeout(WAIT_MILLIS) { aInside.await() }
                    withTimeout(WAIT_MILLIS) {
                        while (fromC.get()?.let { it in b.lockWaiting } != true) delay(POLL_MILLIS)
                    }
                    assertEquals(listOf(true), arrivals.toList())
                    assertTrue(held < total, "A had handed B all $total entries.")
                    gate.complete(Unit)
                    withTimeout(WAIT_MILLIS) { while (b.isActive(d.device)) delay(POLL_MILLIS) }
                    // A has more to hand: its next arrival takes the lock after the removal was taken.
                    withTimeout(WAIT_MILLIS) { while (arrivals.size < 2) delay(POLL_MILLIS) }
                    assertEquals(listOf(true, false), arrivals.take(2), "A's next arrival came before the removal.")
                    assertTrue(b.sessions.isOpen(b.accountId, a.device), "B's session with A ended.")
                    println("Longest hold of B's lock, the held arrival's among them: ${b.lockHolds.longest}.")
                } finally {
                    listOf(aGo, aInside, gate).forEach { it.complete(Unit) }
                    cb.jobs.forEach { it.cancelAndJoin() }
                }
                withTimeout(WAIT_MILLIS) { while (b.entries() < total) delay(POLL_MILLIS) }
                awaitQuiet(counter, ab)
            } finally {
                listOf(aGo, aInside, gate).forEach { it.complete(Unit) }
                ab.jobs.forEach { it.cancelAndJoin() }
            }
            assertEquals(total, b.entries())
        }

    private companion object {
        const val ROUNDS = 4
        const val ITEMS = 100
        const val SLICE_ROWS = 8

        /** B took this many bundles from A before C's session starts. */
        const val STARTED = 3L
        const val WAIT_MILLIS = 60_000L
        const val POLL_MILLIS = 5L
    }
}
