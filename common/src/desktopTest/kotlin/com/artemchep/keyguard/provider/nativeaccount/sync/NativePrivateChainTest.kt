package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NativePrivateChainTest {
    private val a = firstDevice()
    private val b = pairDevice(a, "B")

    @AfterTest
    fun close() {
        b.driver.close()
        a.driver.close()
    }

    private fun startTogether() {
        a.saved(NativeChange.NewItem(noteRow("Shared starting point")))
        settle(listOf(a, b))
        b.givenMessages.clear()
    }

    @Test
    fun `agreement covers an earlier writer tip only until disconnect`() {
        startTogether()
        runBlocking {
            repeat(2) { attempt ->
                val counter = AtomicLong()
                val pending = CompletableDeferred<NativeHandOverPlan>()
                b.onPlanned = { _, plan -> if (plan.plan.peerShowsMore) pending.complete(plan) }
                val ab = link(a, b, counter, tamper = { message ->
                    if (message is SessionMessage.BundlePart && message.bundle.entries.isNotEmpty()) {
                        emptyList()
                    } else {
                        listOf(message)
                    }
                })
                try {
                    if (attempt == 0) {
                        awaitQuiet(counter, ab)
                        ab.awaitOpenAndSettled()
                        a.saved(NativeChange.NewItem(noteRow("Delta delayed on both connections")))
                    }
                    val plan = withTimeout(5_000) { pending.await() }.plan
                    assertTrue(plan.rows.isEmpty())
                    // First the old tip is established. On reconnect it is unknown again.
                    assertEquals(attempt == 1, plan.deferredPeerChains)
                    assertFalse(b.sessions.isSettled(b.accountId, a.device))
                } finally {
                    ab.jobs.forEach { it.cancelAndJoin() }
                }
            }
        }
    }

    @Test
    fun `a restored writer gets its missing branch on the same connection`() {
        startTogether()
        val backup = assertNotNull(a.testAccount)
        backup.backUp()
        val left = noteRow("Only on B after restore")
        a.saved(NativeChange.NewItem(left))
        settle(listOf(a, b))
        backup.restore()
        a.restart()
        val right = noteRow("New branch")
        a.saved(NativeChange.NewItem(right))
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            try {
                awaitQuiet(counter, ab)
                ab.awaitOpenAndSettled()
                assertNotNull(a.cipher(left.cipherId))
                assertNotNull(b.cipher(right.cipherId))
                assertSynced(a, b)
            } finally {
                ab.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    /** Let the writer show a tip, but withhold its delta. */
    private fun stalled(block: suspend () -> Unit) {
        startTogether()
        a.saved(NativeChange.NewItem(noteRow("Unseen")))
        val pending = CompletableDeferred<Unit>()
        b.onPlanned = { _, plan -> if (plan.plan.deferredPeerChains) pending.complete(Unit) }
        runBlocking {
            val ab = link(a, b, AtomicLong(), tamper = { message ->
                if (message is SessionMessage.BundlePart) emptyList() else listOf(message)
            })
            try {
                withTimeout(5_000) {
                    pending.await()
                    assertFalse(b.sessions.isSettled(b.accountId, a.device))
                    assertEquals(0, b.returnedRows())
                    block()
                }
            } finally {
                ab.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `a silent writer cannot prevent repair even with no other driver events`() {
        val sent = CompletableDeferred<Unit>()
        stalled {
            b.onGiven = { if (it is SessionMessage.BundlePart && it.bundle.entries.isNotEmpty()) sent.complete(Unit) }
            sent.await()
            assertEquals(1, b.returnedRows())
        }
    }

    @Test
    fun `an interrupted wait leaves the next session free to finish`() {
        stalled { }
        settle(listOf(a, b))
        assertSynced(a, b)
        assertEquals(0, b.returnedRows())
    }

    @Test
    fun `removal during the wait closes the writer without returning the chain`() {
        stalled {
            assertIs<NativeHostAnswer.Signed>(b.removeDevice(a.device))
            assertFalse(b.sessions.isOpen(b.accountId, a.device))
        }
        assertTrue(b.givenMessages.none { (_, m) -> m is SessionMessage.BundlePart && m.bundle.entries.isNotEmpty() })
    }
}
