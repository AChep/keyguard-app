package com.artemchep.keyguard.provider.nativeaccount.durability

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.intakeRows
import com.artemchep.keyguard.provider.nativeaccount.sync.ChangingQueue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeLeaveRunner
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.assertSynced
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.slotOf
import com.artemchep.keyguard.provider.nativeaccount.sync.statementIds
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

internal fun NativeCrashProcess.queueMail(
    giver: SyncDevice,
    receiver: SyncDevice,
    bytes: ByteArray,
): TestMail {
    root.resolve("slot").writeText(slotOf(giver, receiver))
    root.resolve("letter").writeBytes(bytes)
    return TestMail().also { it.put(giver, receiver, listOf(bytes)) }
}

internal fun SyncDevice.fetchMail(mail: TestMail) = runBlocking {
    NativeMailboxFetch(manager, primitives, sessions, clock).round(accountId, mail.mailbox, mail.ticket, mail.limits)
}

/** The controller retains the same sealed item until the receiver acknowledges it. */
internal fun receiveMail(
    database: Database,
    root: Path,
    point: CrashPoint,
) = runBlocking {
    val mail = TestMail()
    val ref = RelayQueueRef(mail.ticket, root.resolve("slot").readText())
    assertIs<RelayQueueResult.Done<*>>(mail.mailbox.add(ref, root.resolve("letter").readBytes()))
    val queue = ChangingQueue(mail.mailbox) { method, _ ->
        if (method == "DELETE") point.reached(CrashPoint.BEFORE_MAIL_DELETION)
        null
    }
    val clock = object : Clock {
        override fun now() = TEST_NOW + 2.minutes
    }
    val manager = SerializedTestDatabaseManager(database)
    val sessions = NativeSessions(manager, testNativeCrypto, clock)
    val fetch = NativeMailboxFetch(manager, testEnrolment.primitives, sessions, clock)
    fetch.round(database.accountQueries.getIds().executeAsOne(), queue, mail.ticket, mail.limits)
}

class NativeMailboxCrashTest {
    @Test
    fun `offline devices can receive each other's removal letters after restart`() = withCrashProcess {
        val original = seed {}
        withPairedDevice(original) { peer ->
            val item = noteRow("Delayed")
            peer.saved(NativeChange.NewItem(item))
            val delayed = open().use { leftItems(peer, original.reopened(it)) }
            assertTrue(delayed.isNotEmpty())
            val remote = peer.remove(original)
            val relay = TestMail()
            NativeLeaveRunner(peer, relay).use { assertTrue(it.leaveDue()) }
            val (local, mail) = open().use { driver ->
                val receiver = original.reopened(driver)
                val letter = relay.opened(peer, receiver).single()
                assertEquals(listOf(remote), letter.statementIds(receiver))
                assertTrue(letter.entries.isEmpty() && letter.payloads.isEmpty())
                // The sender is inactive locally before the receiver ever sees the letter.
                val local = receiver.remove(peer)
                assertFalse(receiver.store().isStopped())
                assertNull(receiver.store().statementBytes(remote))
                local to queueMail(peer, receiver, relay.slot(peer, receiver).single().body)
            }
            interrupt(CrashPoint.BEFORE_MAIL_DELETION)
            open().use { driver ->
                driver.checkIntegrity()
                val receiver = original.reopened(driver)
                assertNotNull(receiver.store().statementBytes(local))
                assertNotNull(receiver.store().statementBytes(remote))
                assertTrue(receiver.store().isStopped())
                assertEquals(1, mail.slot(peer, receiver).size)
                mail.put(peer, receiver, delayed)
                val intake = receiver.intakeRows()
                assertEquals(0, receiver.fetchMail(mail).taken)
                assertNull(receiver.cipher(item.cipherId))
                assertEquals(intake, receiver.intakeRows())
                receiver.checkAgainstRebuild()
            }
        }
    }

    private fun SyncDevice.remove(other: SyncDevice) =
        assertIs<NativeHostAnswer.Signed>(runBlocking { removeDevice(other.device) }).statements.single()

    @Test
    fun `replay completes an interrupted delivery`() = exercise(CrashPoint.INCOMING_ENTRY_INSERTED)

    @Test
    fun `a committed item awaiting relay deletion is safe to redeliver`() = exercise(CrashPoint.BEFORE_MAIL_DELETION)

    private fun exercise(point: CrashPoint) = withCrashProcess {
        val original = seed { it.saved(NativeChange.NewItem(noteRow("Unrelated"))) }
        val item = noteRow("Incoming edit")
        val committed = point == CrashPoint.BEFORE_MAIL_DELETION
        withPairedDevice(original) { peer ->
            peer.saved(NativeChange.NewItem(item))
            val (mail, letter) = open().use { driver ->
                val receiver = original.reopened(driver)
                val bytes = leftItems(peer, receiver).single()
                queueMail(peer, receiver, bytes) to bytes
            }
            interrupt(point)
            repeat(2) { pass ->
                open().use { driver ->
                    driver.checkIntegrity()
                    val receiver = original.reopened(driver)
                    val applied = committed || pass > 0
                    assertEquals(applied, receiver.cipher(item.cipherId) != null)
                    receiver.checkAgainstRebuild()
                    val intake = receiver.intakeRows()
                    if (pass > 0) mail.put(peer, receiver, listOf(letter))
                    assertEquals(1, mail.slot(peer, receiver).size)
                    val result = receiver.fetchMail(mail)
                    assertEquals(!applied, result.changed)
                    if (applied) assertEquals(intake, receiver.intakeRows())
                    assertTrue(mail.slot(peer, receiver).isEmpty())
                    assertEquals(item.name, receiver.cipher(item.cipherId)?.data_?.name)
                    assertSynced(peer, receiver)
                    receiver.checkAgainstRebuild()
                }
            }
        }
    }
}
