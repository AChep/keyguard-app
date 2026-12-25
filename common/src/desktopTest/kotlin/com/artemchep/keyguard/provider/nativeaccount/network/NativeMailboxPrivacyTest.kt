package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeLeaveRunner
import com.artemchep.keyguard.provider.nativeaccount.sync.ScriptedQueue
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeMailboxPrivacyTest {
    @Test
    fun offlineDeliveryAndRetry() = comparePrivateChanges(pending = true) { sender, peer, trace ->
        val mail = TestMail()
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(sender, mail, queue).use { assertTrue(it.leaveDue()) }
        val sizes = mail.slot(sender, peer).map { it.body.size }
        assertTrue(sizes.isNotEmpty())
        trace.add("padded sizes", sizes)
        mail.opened(sender, peer).forEach { trace.add("bundle", it) }

        // Fail the first delete, so that the same authenticated item is fetched after restart.
        queue.onOther = { method ->
            RelayQueueResult.Failed(RelayMailboxError.NETWORK).takeIf { method.startsWith("DELETE") }
        }
        repeat(2) { attempt ->
            NativeLeaveRunner(peer, mail).use {
                it.fetch().round(peer.accountId, queue, mail.ticket, mail.limits)
            }
            queue.requests.forEach { trace.add("queue request", it.method to it.size) }
            queue.requests.clear()
            assertEquals(attempt == 1, mail.slot(sender, peer).isEmpty())
            queue.onOther = { null }
            peer.restart()
        }
    }
}
