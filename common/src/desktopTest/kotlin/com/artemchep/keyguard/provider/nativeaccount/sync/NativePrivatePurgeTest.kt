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
import kotlin.test.assertNull

class NativePrivatePurgeTest {
    private val a = firstDevice()
    private val b = pairDevice(a, "B")
    private val notes = List(5) { noteRow("Note $it") }

    @AfterTest
    fun close() {
        b.driver.close()
        a.driver.close()
    }

    private fun prepare() {
        a.saved(*notes.map { NativeChange.NewItem(it) }.toTypedArray())
        settle(listOf(a, b))
        a.givenMessages.clear()
        b.givenMessages.clear()
    }

    private fun SyncDevice.delete(index: Int) {
        val answer = assertIs<NativeHostAnswer.Signed>(purge(listOf(read(notes[index].cipherId))))
        assertEquals(1, answer.statements.size)
    }

    private fun SyncDevice.sentStatements() = givenMessages.map { it.second }
        .filterIsInstance<SessionMessage.BundlePart>().sumOf { it.bundle.statements.size }

    private fun syncOnce() = runBlocking {
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        try {
            awaitQuiet(counter, ab)
            ab.awaitOpenAndSettled()
            assertSynced(a, b)
        } finally {
            ab.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `several separate deletions transfer only the new statements`() {
        prepare()
        repeat(notes.size) { a.delete(it) }
        syncOnce()
        notes.forEach { assertNull(b.cipher(it.cipherId)) }
        assertEquals(notes.size, a.sentStatements())
        assertEquals(0, b.sentStatements())
    }

    @Test
    fun `a device with the newest deletion still receives the missing one behind it`() {
        prepare()
        a.delete(0)
        a.delete(1)
        val bundle = handOverByHand(a, b).bundles.single()
        assertEquals(2, bundle.statements.size)
        takeByHand(b, a, bundle.copy(statements = bundle.statements.takeLast(1)))
        assertNotNull(b.cipher(notes[0].cipherId))
        assertNull(b.cipher(notes[1].cipherId))
        syncOnce()
        assertNull(b.cipher(notes[0].cipherId))
    }

    @Test
    fun `unequal concurrent deletions still reach both devices on one connection`() {
        prepare()
        repeat(4) { a.delete(it) }
        b.delete(4)
        syncOnce()
        notes.forEach {
            assertNull(a.cipher(it.cipherId))
            assertNull(b.cipher(it.cipherId))
        }
    }

    private fun withholdDeletions(block: suspend (CompletableDeferred<Unit>) -> Unit) {
        prepare()
        a.delete(0)
        a.delete(1)
        val pending = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<Unit>()
        b.onGiven = { if (it is SessionMessage.BundlePart && it.bundle.statements.isNotEmpty()) sent.complete(Unit) }
        b.onPlanned = { _, plan -> if (plan.plan.deferredRepair) pending.complete(Unit) }
        runBlocking {
            val ab = link(a, b, AtomicLong(), tamper = { message ->
                if (message is SessionMessage.BundlePart) emptyList() else listOf(message)
            })
            try {
                withTimeout(5_000) {
                    pending.await()
                    assertFalse(b.sessions.isSettled(b.accountId, a.device))
                    assertEquals(0, b.sentStatements())
                    block(sent)
                }
            } finally {
                ab.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `a silent peer gets ordinary statement repair after the deadline`() {
        withholdDeletions { sent -> sent.await() }
    }

    @Test
    fun `a cancelled wait retains no evidence across connections`() {
        withholdDeletions { }
        a.givenMessages.clear()
        syncOnce()
        assertEquals(2, a.sentStatements())
        assertEquals(0, b.sentStatements())
    }
}
