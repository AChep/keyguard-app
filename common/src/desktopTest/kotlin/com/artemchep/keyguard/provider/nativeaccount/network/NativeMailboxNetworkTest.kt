package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeLeaveRunner
import com.artemchep.keyguard.provider.nativeaccount.sync.ScriptedQueue
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.historyEvents
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeMailboxNetworkTest {
    @Test
    fun `a late mailbox item after a live edit survives a lost PUT reply and a failed delete`() = networkTest {
        val mail = TestMail()
        val a = device()
        val b = pair(a)
        assertTrue(exchange(a, b).settled)
        val row = noteRow("Away", notes = "Original")
        a.saved(NativeChange.NewItem(row))
        val queue = ScriptedQueue(mail.mailbox)
        queue.onAdd = { _, index, pass ->
            val stored = pass()
            if (index == 0) RelayQueueResult.Failed(RelayMailboxError.NETWORK) else stored
        }
        NativeLeaveRunner(a, mail, queue).use { assertTrue(it.leaveDue()) }
        assertEquals(1, queue.count("PUT"))
        assertEquals(1, mail.slot(a, b).size)

        a.restart()
        a.edit(row.cipherId, "More recent")
        exchange(a, b, NetworkProfile.mobile, cutAfter = 2)
        b.restart()
        assertTrue(exchange(a, b, NetworkProfile.poor).settled)
        val expected = b.cipher(row.cipherId)?.data_
        assertEquals("More recent", expected?.notes)
        val entries = b.store().headerCount()
        val received = b.historyEvents(row.cipherId).map { it.cursor }
        assertEquals(2, received.size)
        queue.onOther = { method ->
            RelayQueueResult.Failed(RelayMailboxError.NETWORK).takeIf { method.startsWith("DELETE") }
        }
        NativeLeaveRunner(b, mail).use {
            it.fetch().round(b.accountId, queue, mail.ticket, mail.limits)
        }
        assertTrue(queue.requests.any { it.method.startsWith("DELETE") })
        assertEquals(1, mail.slot(a, b).size)
        assertEquals(expected, b.cipher(row.cipherId)?.data_)
        b.restart()
        NativeLeaveRunner(b, mail).use { it.fetchRound() }
        assertTrue(mail.slot(a, b).isEmpty())
        assertEquals(entries, b.store().headerCount())
        assertEquals(received, b.historyEvents(row.cipherId).map { it.cursor })
        assertEquals(expected, b.cipher(row.cipherId)?.data_)
        assertComplete(a, b)
    }
}
