package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The changes of the state that a session's driver has not handled yet are handled as one: it
 * makes one view of the state for all of them, the latest.
 */
class NativeStateChangedMergeTest {
    private fun SyncDevice.items(): Int = rows("SELECT count(*) FROM cipher WHERE accountId = ?", 1).single().toInt()

    @Test
    fun `a backlog of arrivals in one session makes each other session make a few views`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val d = pairDevice(a, "D")
        settle(listOf(a, b, c, d))
        a.saved(*Array(ITEMS) { NativeChange.NewItem(noteRow("A $it", notes = "Text")) })
        // One row a slice: B takes an arrival for each.
        a.sliceRows = 1
        a.restart()
        b.checkArrivals = false
        val counter = AtomicLong()
        val bc = link(b, c, counter)
        val bd = link(b, d, counter)
        try {
            withTimeout(WAIT_MILLIS) { awaitQuiet(counter, bc, bd) }
            // The views B's sessions make for a change of the state, by peer. Those with C and
            // D wait at their first until B took all A hands it.
            val views = ConcurrentHashMap<Id, AtomicInteger>()
            val gate = CompletableDeferred<Unit>()
            b.beforeStateChanged = { peer ->
                views.getOrPut(peer) { AtomicInteger() }.incrementAndGet()
                if (peer != a.device) gate.await()
            }
            val arrivedBefore = b.arrivals.get()
            val ab = link(a, b, counter)
            try {
                withTimeout(WAIT_MILLIS) { while (b.items() < a.items()) delay(POLL_MILLIS) }
                withTimeout(WAIT_MILLIS) { assertTrue(b.sessions.awaitSettled(b.accountId, a.device)) }
                val arrivals = b.arrivals.get() - arrivedBefore
                gate.complete(Unit)
                withTimeout(WAIT_MILLIS) { awaitQuiet(counter, ab, bc, bd) }
                val toC = views[c.device]?.get() ?: 0
                val toD = views[d.device]?.get() ?: 0
                println("B took $arrivals arrivals; its sessions with C and D made $toC and $toD views.")
                assertTrue(arrivals >= ITEMS, "B took $arrivals arrivals.")
                assertTrue(toC in 1..MOST_VIEWS && toD in 1..MOST_VIEWS, "Views for C: $toC, for D: $toD.")
            } finally {
                ab.jobs.forEach { it.cancelAndJoin() }
            }
        } finally {
            (bc.jobs + bd.jobs).forEach { it.cancelAndJoin() }
        }
        assertSynced(a, b, c, d)
        b.checkAgainstRebuild()
    }

    private companion object {
        const val ITEMS = 24
        const val MOST_VIEWS = 3
        const val WAIT_MILLIS = 60_000L
        const val POLL_MILLIS = 10L
    }
}
