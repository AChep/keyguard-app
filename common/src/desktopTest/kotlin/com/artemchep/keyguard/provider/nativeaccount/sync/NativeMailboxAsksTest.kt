package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.nativeaccount.share.intakeOf
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/**
 * Statements asked for by their id through the mailbox: an active device that lacks a statement
 * one of its statements names leaves its givers an item that asks for it, due by that alone,
 * recorded as asked only once the relay took it; a giver answers each item's asks with rows of
 * what it holds, within the asker's answers of the day, and a device that is not active is
 * answered nothing.
 */
@Suppress("TooManyFunctions") // One test for each part of asking through the mailbox, and their fixture.
class NativeMailboxAsksTest {
    private fun SyncDevice.heldStatements(): Set<Id> = locked { store().statements().statements.keys }

    private fun SyncDevice.outboxIds(receiver: Id): NativeOutboxIds =
        locked { NativeOutbox(it, accountId).rows(receiver) }

    private fun SyncDevice.met(vararg devices: SyncDevice) = locked { database ->
        devices.forEach { NativePeers(database, accountId).recordMet(it.device, now) }
    }

    private fun SyncDevice.fetchRound(mail: TestMail): NativeFetchRound = runBlocking {
        NativeMailboxFetch(manager, primitives, sessions, clock)
            .round(accountId, mail.mailbox, mail.ticket, mail.limits)
    }

    /** The statement asks of the items of [giver]'s slot toward [receiver], item by item. */
    private fun TestMail.asksIn(
        giver: SyncDevice,
        receiver: SyncDevice,
    ): List<List<Id>> = opened(giver, receiver).map { bundle ->
        bundle.asks.filter { it.kind == AskKind.Statement }.map { it.entry }
    }

    private fun asksOf(vararg ids: Id): Bundle = Bundle(asks = ids.map { Ask(AskKind.Statement, it) })

    /**
     * A, B and C, devices of the host, with nothing left to each other. A signs X while C signs
     * Y; A takes Y and signs Z, which names both. B takes X and Z by hand: its tips of the host
     * are A's, and it lacks Y, which Z names. Returns A, B and Y; each met the other.
     */
    private fun behindEqualTips(): Triple<SyncDevice, SyncDevice, Id> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val x = addDevice(a)
        val y = addDevice(c)
        settle(listOf(a, c))
        val z = addDevice(a)
        val bytes = a.locked { listOf(x, z).map { PublicBytes(checkNotNull(a.store().statementBytes(it))) } }
        takeByHand(b, a, Bundle(statements = bytes))
        assertEquals(setOf(y), a.heldStatements() - b.heldStatements())
        a.locked { NativeOutbox(it, a.accountId).removeAll(b.device) }
        a.met(b)
        b.met(a)
        c.driver.close()
        return Triple(a, b, y)
    }

    @Test
    fun `a queue too small for asks leaves an unanswered ask due on the next connection`() {
        val (a, b, y) = behindEqualTips()
        try {
            val tiny = tinyMail()
            NativeLeaveRunner(b, tiny).use { runner ->
                assertFalse(runner.leaveDue())
                assertTrue(b.accountId in runner.leave.limitedAccounts.value)
                assertTrue(tiny.slot(b, a).isEmpty())
            }
            val mail = TestMail()
            NativeLeaveRunner(b, mail).use { runner ->
                assertTrue(runner.leaveDue())
                assertEquals(listOf(listOf(y)), mail.asksIn(b, a))
            }
        } finally {
            a.driver.close()
            b.driver.close()
        }
    }

    /**
     * B lacks Y behind tips equal to A's. B's leave leaves A an item that asks for Y; A answers
     * it with a row of Y alone, and no page of the host's statements while it waits; A's next
     * leave and B's next fetch fill the hole: one report.
     */
    @Test
    fun `a statement missing behind equal tips is asked for, and filled in one report`() {
        val mail = TestMail()
        val (a, b, y) = behindEqualTips()
        try {
            NativeLeaveRunner(b, mail).use { assertTrue(it.leaveDue()) }
            assertEquals(listOf(listOf(y)), mail.asksIn(b, a))
            NativeLeaveRunner(a, mail).use { runner ->
                assertEquals(1, runner.fetchRound().taken)
                assertEquals(listOf(y), a.outboxIds(b.device).statements)
                assertTrue(runner.leaveDue())
            }
            b.fetchRound(mail)
            assertEquals(a.heldStatements(), b.heldStatements())
        } finally {
            b.driver.close()
        }
    }

    /**
     * B leaves A two items of asks alone, no ends, each asking for another statement A holds:
     * both are answered. The same item taken again, as after a read that was cancelled, writes
     * the same rows.
     */
    @Test
    fun `items of asks alone are each answered, and again the same`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        try {
            settle(listOf(a, b))
            a.met(b)
            val first = a.device
            val second = b.device
            NativeLeaveRunner(a, mail).use { runner ->
                mail.put(b, a, listOf(makeItem(b, a, asksOf(first)), makeItem(b, a, asksOf(second))))
                assertEquals(2, runner.fetchRound().taken)
                assertEquals(setOf(first, second), a.outboxIds(b.device).statements.toSet())
                mail.put(b, a, listOf(makeItem(b, a, asksOf(first))))
                assertEquals(1, runner.fetchRound().taken)
                assertEquals(listOf(first, second).sorted(), a.outboxIds(b.device).statements.sorted())
            }
        } finally {
            b.driver.close()
        }
    }

    @Test
    fun `a repeated mailbox ask costs one answer per new row until the share is spent`() {
        val mail = TestMail()
        val host = shareableHost("H")
        val guest = inviteGuest(host, "G")
        try {
            settle(listOf(host, guest))
            val id = host.device
            val size = host.locked { checkNotNull(host.store().statementBytes(id)).size.toLong() }
            host.intakeLimits = IntakeLimits(answers = 2 * size)
            host.restart()
            host.met(guest)
            NativeLeaveRunner(host, mail).use { runner ->
                fun ask() {
                    mail.put(guest, host, listOf(makeItem(guest, host, asksOf(id))))
                    assertEquals(1, runner.fetchRound().taken)
                }
                repeat(2) { index ->
                    ask()
                    ask() // The first row is still waiting.
                    assertEquals(listOf(id), host.outboxIds(guest.device).statements)
                    assertEquals((index + 1) * size, host.intakeOf(guest.person, IntakeKind.Answers))
                    assertTrue(runner.leaveDue())
                    assertTrue(host.outboxIds(guest.device).isEmpty)
                }
                ask()
                assertTrue(host.outboxIds(guest.device).isEmpty)
                assertEquals(2 * size, host.intakeOf(guest.person, IntakeKind.Answers))
            }
        } finally {
            guest.driver.close()
        }
    }

    /**
     * B was removed, and A left it its removal. B leaves A an item that asks for A's own
     * `deviceAdd`, with no ends: A answers nothing of it, and owes B its removal again. B takes
     * its removal, shows it in its ends, and asks for it once more: the ends show B holds it, so
     * no row of it is written, and the ask writes none either.
     */
    @Test
    fun `asks of a device that is not active are not answered, and its letter still goes`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val before = a.heldStatements()
        runBlocking { a.removeDevice(b.device) }
        val removal = (a.heldStatements() - before).single()
        NativeLeaveRunner(a, mail).use { runner ->
            assertTrue(runner.leaveDue())
            assertTrue(a.outboxIds(b.device).isEmpty)
            mail.put(b, a, listOf(makeItem(b, a, asksOf(a.device))))
            assertEquals(1, runner.fetchRound().taken)
            assertEquals(listOf(removal), a.outboxIds(b.device).statements)
            b.fetchRound(mail)
            assertTrue(removal in b.heldStatements())
            val ends = b.locked { endsToward(b.store(), a.device) }
            mail.put(b, a, listOf(makeItem(b, a, Bundle(ends = ends, asks = listOf(Ask(AskKind.Statement, removal))))))
            assertEquals(1, runner.fetchRound().taken)
            assertTrue(a.outboxIds(b.device).isEmpty, "A wrote a row for a removed device's ask.")
        }
    }

    /**
     * An item of B's holds a statement of a later format, which waits in the item on the relay:
     * A asks nobody for that statement by its id, since an ask would bring the same bytes.
     */
    @Test
    fun `a statement that waits in an item left on the relay is asked of nobody`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        try {
            settle(listOf(a, b))
            val later = laterFormatObject(size = 64, seed = 5)
            val id = Statements(a.primitives).idOf(later.toByteArray())
            mail.put(b, a, listOf(makeItem(b, a, Bundle(statements = listOf(later)))))
            val round = a.fetchRound(mail)
            assertEquals(1, round.left)
            assertTrue(id in a.sessions.statementAsks.notAsked(a.accountId))
        } finally {
            b.driver.close()
        }
    }

    /**
     * B lacks Y. Its first add is refused, a full slot: the ask is not recorded, and the next
     * try carries it. After each accepted item the same ask can trigger a new item a day later.
     */
    @Test
    fun `an ask is recorded once the relay took it, and is due again a day later by itself`() {
        val mail = TestMail()
        val (a, b, y) = behindEqualTips()
        try {
            val queue = ScriptedQueue(mail.mailbox)
            // The first add to A's slot is refused; B's other receivers are left to as ever.
            val toA = slotOf(b, a)
            val refused = java.util.concurrent.atomic.AtomicBoolean()
            queue.onAdd = { ref, _, pass ->
                if (ref.slot == toA && refused.compareAndSet(false, true)) RelayQueueResult.SlotFull(null) else pass()
            }
            NativeLeaveRunner(b, mail, queue, retryMs = 1L).use { runner ->
                assertTrue(eventually { runner.leaveDue() && mail.asksIn(b, a).isNotEmpty() })
                assertTrue(refused.get())
                assertEquals(listOf(listOf(y)), mail.asksIn(b, a))
                assertTrue(runner.leaveDue())
                assertEquals(1, mail.slot(b, a).size)
                for (count in 2..3) {
                    b.now += 24.hours
                    assertTrue(runner.leaveDue())
                    assertEquals(List(count) { listOf(y) }, mail.asksIn(b, a))
                }
            }
        } finally {
            a.driver.close()
            b.driver.close()
        }
    }

    /**
     * B lacks Y, and its build is below the account's minimum: it still leaves A an item that
     * asks for Y. A's build is then below the minimum too: it answers no ask.
     */
    @Test
    fun `a device below the minimum still asks by mailbox, and answers nothing`() {
        val mail = TestMail()
        val (a, b, y) = behindEqualTips()
        try {
            takeByHand(b, b, Bundle(statements = listOf(b.laterBuildSettings(2uL))))
            assertTrue(b.locked { b.store().isBelowMinimum() })
            NativeLeaveRunner(b, mail).use { assertTrue(it.leaveDue()) }
            assertEquals(listOf(listOf(y)), mail.asksIn(b, a))
            takeByHand(a, a, Bundle(statements = listOf(a.laterBuildSettings(2uL))))
            NativeLeaveRunner(a, mail).use { runner ->
                assertEquals(1, runner.fetchRound().taken)
                // Its own `settings` has a row toward B, which it keeps: Y has none.
                assertTrue(y !in a.outboxIds(b.device).statements)
            }
        } finally {
            b.driver.close()
        }
    }

    /**
     * A guest's device asks the host's device for two statements in one item; the host's
     * answers of the day for the guest hold one of them. One row goes; the item taken again
     * answers nothing more, and the statement answered counts once.
     */
    @Test
    fun `answers by mailbox count against the asker's answers of the day`() {
        val mail = TestMail()
        val host = shareableHost("H")
        val guest = inviteGuest(host, "G")
        try {
            settle(listOf(host, guest))
            val (first, second) = host.locked {
                host.store().statements().statements.keys.filter { it != host.device }.sorted().take(2)
            }
            val size = host.locked { checkNotNull(host.store().statementBytes(first)).size.toLong() }
            host.intakeLimits = IntakeLimits(answers = size)
            host.restart()
            host.met(guest)
            NativeLeaveRunner(host, mail).use { runner ->
                mail.put(guest, host, listOf(makeItem(guest, host, asksOf(first, second))))
                assertEquals(1, runner.fetchRound().taken)
                assertEquals(listOf(first), host.outboxIds(guest.device).statements)
                mail.put(guest, host, listOf(makeItem(guest, host, asksOf(first, second))))
                assertEquals(1, runner.fetchRound().taken)
                assertEquals(listOf(first), host.outboxIds(guest.device).statements)
            }
        } finally {
            guest.driver.close()
        }
    }

    /**
     * C signs Y, then Z, which names Y. A and B take Z alone: both lack Y, and their rows of
     * the host are the same. Before B saw A's ends it asks A for Y; once an item of A's showed
     * them, B asks A nothing: A holds the same statements of the host, and cannot help.
     */
    @Test
    fun `a peer whose row of the signer was shown the same is not asked by mailbox`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        try {
            settle(listOf(a, b, c))
            val y = addDevice(c)
            val z = addDevice(c)
            val bytes = c.locked { PublicBytes(checkNotNull(c.store().statementBytes(z))) }
            takeByHand(a, c, Bundle(statements = listOf(bytes)))
            takeByHand(b, c, Bundle(statements = listOf(bytes)))
            assertTrue(y !in a.heldStatements() && y !in b.heldStatements())
            assertEquals(a.heldStatements(), b.heldStatements())
            b.met(a)
            NativeLeaveRunner(b, mail).use { assertTrue(it.leaveDue()) }
            assertEquals(listOf(listOf(y)), mail.asksIn(b, a))
            // A shows B its ends, and B asks it nothing more, also a day later.
            val other = TestMail()
            val ends = a.locked { endsToward(a.store(), b.device) }
            other.put(a, b, listOf(makeItem(a, b, Bundle(ends = ends))))
            b.now += 25.hours
            NativeLeaveRunner(b, other).use { runner ->
                assertEquals(1, runner.fetchRound().taken)
                assertTrue(runner.leaveDue())
            }
            assertTrue(other.asksIn(b, a).all { it.isEmpty() }, "B asked A: ${other.asksIn(b, a)}")
            // A session with unknown ends must not inherit the mailbox's matching row.
            b.locked { db ->
                val inbox = waitingStatements(db, b.accountId, Statements(b.primitives))
                val giverState = b.store().giverState()
                val prepared = checkNotNull(b.sessions.statementAsks.prepare(b.accountId, giverState, inbox))
                val now = b.now.toEpochMilliseconds()
                assertFalse(prepared.isDue(a.device, now))
                assertEquals(listOf(y), prepared.toward(a.device, now, peerRows = null).asks.due)
            }
        } finally {
            b.driver.close()
            c.driver.close()
        }
    }

    /** [block] until it answers `true`, a few times, a short pause between. */
    private fun eventually(block: () -> Boolean): Boolean {
        repeat(TRIES) {
            if (block()) return true
            Thread.sleep(PAUSE_MS)
        }
        return false
    }

    private companion object {
        const val TRIES = 20
        const val PAUSE_MS = 20L
    }
}
