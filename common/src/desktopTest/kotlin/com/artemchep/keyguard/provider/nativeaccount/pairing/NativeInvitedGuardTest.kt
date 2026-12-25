package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemoveNow
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Message 3 of an invitation, which carries the account's statements, and a removal taken while
 * its write is held by the stream: of the person it added, and of the
 * account from the vault. The removal cancels the job that writes it and returns only once that
 * job is over; nothing of it reaches the stream after. The pairing that adds a device is told of
 * the account's removal the same way. On the test support's streams.
 */
class NativeInvitedGuardTest {
    /** Two messages of one frame each, as message 3 might be cut. */
    private fun messages() = listOf(
        MessageBytes(1, ByteArray(MESSAGE_SIZE) { 1 }),
        MessageBytes(1, ByteArray(MESSAGE_SIZE) { 2 }),
    )

    /**
     * Sends [messages] through [send] over a stream whose first write is held once it was called,
     * then takes [removal] on another coroutine: once it returned, nothing more reaches the stream,
     * and the send says that it did not go whole.
     */
    private fun heldWhileRemoved(
        send: suspend (NativePairingWire) -> Boolean,
        removal: suspend () -> Unit,
    ) = runBlocking {
        val link = MemoryLink(counter = AtomicLong())
        val held = HeldWriteStream(link.a).apply { hold() }
        val wire = NativePairingWire(held, idleMs = WAIT_MILLIS)
        val sending: Deferred<Boolean> = async(Dispatchers.Default) { send(wire) }
        try {
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            withTimeout(WAIT_MILLIS) { async(Dispatchers.Default) { removal() }.await() }
            val atReturn = link.a.written.get()
            assertEquals(0L, atReturn)
            held.release()
            assertFalse(withTimeout(WAIT_MILLIS) { sending.await() })
            assertEquals(atReturn, link.a.written.get(), "A frame of message 3 went after the removal returned.")
        } finally {
            held.release()
            sending.cancel()
        }
    }

    /** A host and a guest it invited; the guard of an invitation of the guest, watching. */
    private class Invited(val host: SyncDevice = shareableHost("H")) {
        val guest = inviteGuest(host, "Ann")
        val guard = NativePairingGuard(host.accountId).apply { watch(device = host.device, person = guest.person) }

        /** Message 3 goes through the guard, registered under the host's lock. */
        suspend fun send(wire: NativePairingWire): Boolean = guard.send(wire, MESSAGES) { register ->
            host.manager.mutate("check") { register() }.bind()
        }

        fun <T> listening(block: () -> T): T {
            val stopSessions = host.sessions.addKeptListener(guard)
            try {
                return block()
            } finally {
                stopSessions()
            }
        }
    }

    @Test
    fun `a removal of the person taken while message 3's write is held gives the stream nothing more`() {
        val run = Invited()
        run.listening {
            heldWhileRemoved(run::send) {
                run.host.hostRemoveNow(RemovalTarget.PersonRemove(run.guest.person))
            }
        }
        assertTrue(run.guard.removed)
    }

    @Test
    fun `a removal of the account taken while message 3's write is held gives the stream nothing more`() {
        val run = Invited()
        run.listening {
            heldWhileRemoved(run::send) {
                removeAccountUseCase(run.host.manager, run.host.sessions)(setOf(AccountId(run.host.accountId))).bind()
            }
        }
        assertTrue(run.guard.removed)
        assertEquals(0L, run.host.database.accountQueries.get().executeAsList().size.toLong())
    }

    @Test
    fun `a removal taken before the writer is registered sends nothing`() {
        val run = Invited()
        run.listening {
            runBlocking {
                removeAccountUseCase(run.host.manager, run.host.sessions)(setOf(AccountId(run.host.accountId))).bind()
                val link = MemoryLink(counter = AtomicLong())
                assertFalse(run.send(NativePairingWire(link.a, idleMs = WAIT_MILLIS)))
                assertEquals(0L, link.a.written.get())
            }
        }
    }

    @Test
    fun `a removal of another account neither cancels message 3 nor waits for it`() {
        val run = Invited()
        val other = firstDevice("O")
        run.listening {
            runBlocking {
                run.host.sessions.accountRemoved(other.accountId)
                assertFalse(run.guard.removed)
                val link = MemoryLink(counter = AtomicLong())
                assertTrue(run.send(NativePairingWire(link.a, idleMs = WAIT_MILLIS)))
                assertEquals(2L, link.a.written.get())
            }
        }
    }

    @Test
    fun `the pairing that adds a device is told of the account's removal, which waits for message 3`() {
        // Before: a removal of the account told it nothing, and message 3 went on.
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val guard = NativePairingGuard(a.accountId).apply { watch(device = b.device) }
        val stop = a.sessions.addKeptListener(guard)
        try {
            heldWhileRemoved({ wire -> guard.send(wire, messages()) }) {
                removeAccountUseCase(a.manager, a.sessions)(setOf(AccountId(a.accountId))).bind()
            }
            assertTrue(guard.removed)
        } finally {
            stop()
        }
    }

    private companion object {
        const val MESSAGE_SIZE = 64

        const val WAIT_MILLIS = 30_000L

        val MESSAGES = listOf(
            MessageBytes(1, ByteArray(MESSAGE_SIZE) { 1 }),
            MessageBytes(1, ByteArray(MESSAGE_SIZE) { 2 }),
        )
    }
}
