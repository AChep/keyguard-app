package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.MAILBOX_SIGNED_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.LeftItem
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueYielded
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Each case checks what reaches the receiver's slot, which rows remain pending and how many relay
 * requests the operation costs. [NativeLeaveRunner] forces turns as a sync
 * would. [ScriptedQueue] controls responses from [TestMail].
 *
 * Delivery to an inactive device is append-only. [assertNothingDeleted] checks that earlier items
 * stay in the slot.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each case of delivery, and what they share.
class NativeMailboxDeliveryTest {
    /** Keep database work on the test scheduler so each turn finishes before the next event. */
    private fun SyncDevice.scheduledLeave(): NativeMailboxLeave {
        val db = object : VaultDatabaseManager by manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = { block(database) }
        }
        return NativeMailboxLeave(db, primitives, sessions, clock, testNativeCrypto::sha256, graceMs = 0L)
    }

    @Test
    fun `fetch notices wake only the account they belong to`() = runTest {
        val a = firstDevice()
        val other = newTestNativeAccount(driver = a.driver, schema = false)
        val leave = a.scheduledLeave()
        val state = MutableStateFlow<RelayHoldState>(RelayHoldState.Connecting)
        backgroundScope.launch { leave.run(a.accountId, state, TestMail().mailbox) }
        testScheduler.runCurrent()
        val idle = leave.turns.value
        assertTrue(idle > 0)

        fun notify(accountId: String): List<Int> {
            val before = leave.turns.value
            a.locked { db -> db.transaction { leave.shown(db, accountId, a.device, Ends.None, emptyList(), this) } }
            testScheduler.runCurrent()
            val shown = leave.turns.value
            leave.roundEnded(accountId)
            testScheduler.runCurrent()
            return listOf(shown - before, leave.turns.value - shown)
        }

        assertEquals(listOf(0, 0), notify(other.accountId))
        assertEquals(listOf(1, 1), notify(a.accountId))
    }

    @Test
    fun `a relay refusal cancels the immediate turn due after a successful add`() = runTest {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        a.met(b, c)
        a.saved(NativeChange.NewItem(noteRow("Owed to B and C")))
        val mail = TestMail()
        val queue = ScriptedQueue(mail.mailbox)
        queue.onAdd = { _, index, pass ->
            if (index == 0) pass() else RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, 60L)
        }
        val leave = a.scheduledLeave()
        val state = MutableStateFlow<RelayHoldState>(RelayHoldState.Connecting)
        backgroundScope.launch { leave.run(a.accountId, state, queue) }
        testScheduler.runCurrent()
        val before = leave.turns.value
        state.value = RelayHoldState.Open(self = "giver", ticket = mail.ticket, limits = mail.relay.limits)
        testScheduler.runCurrent()
        assertEquals(2, queue.count("PUT"))
        assertEquals(1, leave.turns.value - before)
    }

    // ------------------------------------------------------------------------ (a)

    /**
     * B has an unread removal. A later `settings` writes no row for B and leaves its slot
     * untouched. Case (i) checks a later cut and a restore.
     */
    @Test
    fun `a - an unread removal survives a later settings of the host`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val removal: Id
        val settings: Id
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            assertEquals(listOf(removal), mail.statementsIn(a, b))
            val first = mail.slot(a, b).map { it.entry }
            // B is away. The host signs a `settings`: no row for B, which is not active.
            settings = a.takeOwnSettings(version = 1uL)
            assertTrue(a.outboxIds(b.device).isEmpty)
            assertTrue(runner.leaveDue())
            // The guarantee: the removal B did not read is still in its slot, as it was.
            assertEquals(first, mail.slot(a, b).map { it.entry })
            assertEquals(listOf(removal), mail.statementsIn(a, b))
            assertTrue(settings !in mail.statementsIn(a, b))
            assertTrue(a.outboxIds(b.device).isEmpty)
            // A pending settings row alone cannot trigger a letter, even after the retry delay.
            a.now += 1.days
            a.owe(b, settings)
            assertTrue(runner.leaveDue())
            assertTrue(a.outboxIds(b.device).isEmpty)
            assertEquals(first, mail.slot(a, b).map { it.entry })
            assertEquals(1, queue.count("PUT"))
        }
        queue.assertNothingDeleted()
        // B reads its slot at last: it takes its removal, and stops.
        b.fetchRound(mail)
        assertTrue(b.isStopped())
        assertTrue(removal in b.heldStatements())
    }

    // ------------------------------------------------------------------------ (b)

    /**
     * The host signs a `settings` while B is active, and it is left to B; then the host cuts B
     * before B fetched. The leave to B, now not active, leaves the item that held the `settings`
     * where it is, and adds a letter beside it with just the cut.
     *
     * The fixture uses a version 1 `settings` statement so the host can still sign and deliver the
     * cut. A higher minimum would prevent both operations.
     */
    @Test
    fun `b - the earlier settings item stays beside a letter holding only the cut`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val settings: Id
        val cut: Id
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            settings = a.takeOwnSettings(version = 1uL)
            assertTrue(runner.leaveDue())
            assertEquals(listOf(settings), mail.statementsIn(a, b))
            val first = mail.slot(a, b).map { it.entry }
            // B is away. The host cuts it.
            cut = a.signedOneId { a.hostRemove(RemovalTarget.DeviceCut(b.device)) }
            assertTrue(runner.leaveDue())
            // The earlier item stays: the letter went beside it.
            assertEquals(first, mail.slot(a, b).map { it.entry }.take(first.size))
            assertTrue(mail.opened(a, b).all { it.entries.isEmpty() })
        }
        queue.assertNothingDeleted()
        assertEquals(listOf(listOf(settings), listOf(cut)), mail.opened(a, b).map { it.statementIds(b) })
        b.fetchRound(mail)
        assertTrue(b.isStopped())
        assertTrue(cut in b.heldStatements())
    }

    /**
     * A cut before the first leave makes B inactive. Even a pending row for the host's
     * `settings` cannot put it in the letter. B can read the cut in format 1 and stops.
     */
    @Test
    fun `b - the cut alone goes to a device with a settings row pending`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val settings: Id
        val cut: Id
        NativeLeaveRunner(a, mail).use { runner ->
            settings = a.takeOwnSettings(version = 1uL)
            assertTrue(settings in a.outboxIds(b.device).statements)
            cut = a.signedOneId { a.hostRemove(RemovalTarget.DeviceCut(b.device)) }
            assertTrue(runner.leaveDue())
        }
        assertEquals(listOf(listOf(cut)), mail.opened(a, b).map { it.statementIds(b) })
        b.fetchRound(mail)
        assertTrue(b.isStopped())
        assertTrue(cut in b.heldStatements())
        assertTrue(settings !in b.heldStatements())
    }

    // ------------------------------------------------------------------------ (c)

    /**
     * B is put back from a backup made before its removal: it holds what it held then, and, as
     * if active, leaves A an item of its ends. A takes it (`shown`), finds B lacks its removal,
     * and writes the row again. The letter A left B an hour before held that removal: nothing
     * goes yet, and the row stays, put off until a day after that letter. Meanwhile the leave
     * makes no letter again, nor does a leave that starts over, as after a restart. A day after
     * that letter, with no other item of B, the letter goes again.
     */
    @Test
    fun `c - a device restored from a backup before its removal is left its letter again, a day later`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val removal: Id
        val queue = ScriptedQueue(mail.mailbox)
        val made = AtomicInteger()
        NativeLeaveRunner(a, mail, queue).use { runner ->
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            // The B that took it is gone; the one put back holds what it held before the
            // removal, and its slot is empty, as the B that read it left it.
            mail.slot(a, b).forEach { runBlocking { mail.mailbox.delete(refOf(mail, a, b), it.entry) } }
            assertTrue(a.outboxIds(b.device).isEmpty)
            assertFalse(b.isStopped())
            val ends = b.locked { endsToward(b.store(), a.device) }
            assertFalse(ends.isEmpty)
            // An hour later, B shows its ends as if active: it lacks its removal, a row again.
            a.now += 1.hours
            mail.put(b, a, listOf(makeItem(b, a, Bundle(ends = ends))))
            assertEquals(1, runner.fetchRound().taken)
            assertEquals(NativeOutboxIds(statements = listOf(removal)), a.outboxIds(b.device))
            // The letter of an hour ago held it: nothing goes, and the row stays.
            runner.leave.itemsOf = { items -> items.also { made.incrementAndGet() } }
            val puts = queue.count("PUT")
            assertTrue(runner.leaveDue())
            assertEquals(puts, queue.count("PUT"))
            assertEquals(NativeOutboxIds(statements = listOf(removal)), a.outboxIds(b.device))
            assertTrue(mail.slot(a, b).isEmpty())
            assertEquals(1, made.get())
            // Put off: neither a sync nor the loop makes the letter again before the day is over.
            assertTrue(runner.leaveDue())
            val turns = runner.leave.turns.value
            Thread.sleep(IDLE_MS)
            val idle = runner.leave.turns.value - turns
            assertTrue(idle <= 1, "The loop turned $idle times.")
            assertEquals(1, made.get())
            assertEquals(puts, queue.count("PUT"))
        }
        // A leave that starts over, as after a restart, finds the letter answered as well.
        NativeLeaveRunner(a, mail, queue).use { runner ->
            val puts = queue.count("PUT")
            assertTrue(runner.leaveDue())
            assertEquals(puts, queue.count("PUT"))
            assertEquals(NativeOutboxIds(statements = listOf(removal)), a.outboxIds(b.device))
            // A day after the letter, with no other item of B: the letter goes again.
            a.now += 1.days
            assertTrue(runner.leaveDue())
            assertEquals(listOf(removal), mail.statementsIn(a, b))
            assertTrue(a.outboxIds(b.device).isEmpty)
        }
        queue.assertNothingDeleted()
        b.fetchRound(mail)
        assertTrue(b.isStopped())
    }

    // ------------------------------------------------------------------------ (d)

    /**
     * A build below the account's minimum leaves nothing owed and keeps its rows: of an active
     * device, whose ends alone go, and of one that is not active, whose slot it does not touch.
     */
    @Test
    fun `d - a build below the minimum leaves nothing and keeps its rows`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        a.met(b, c)
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            a.signedOne { runBlocking { a.removeDevice(c.device) } }
            a.saved(NativeChange.NewItem(noteRow("Owed to B")))
            // A later build raises the minimum: this one is below it.
            a.takeOwnSettings(version = 2uL)
            assertTrue(a.locked { a.store().isBelowMinimum() })
            val rowsB = a.outboxIds(b.device)
            val rowsC = a.outboxIds(c.device)
            assertTrue(rowsB.entries.isNotEmpty() && rowsB.statements.isNotEmpty() && rowsC.statements.isNotEmpty())
            runner.leaveDue()
            assertEquals(rowsB, a.outboxIds(b.device))
            assertEquals(rowsC, a.outboxIds(c.device))
            // Nothing of what is owed went: to B its ends alone, to C nothing at all.
            assertTrue(mail.opened(a, b).all { it == Bundle(ends = it.ends) && !it.ends.isEmpty })
            assertEquals(0, queue.requests.count { it.slot == a.slotTo(c.device) })
            assertTrue(mail.slot(a, c).isEmpty())
        }
        queue.assertNothingDeleted()
    }

    // ------------------------------------------------------------------------ (e)

    /**
     * The relay answers `rate_limited` to every request once the first add of a turn went: B and
     * C are active, D was removed. The refusal is the relay's as a whole: the turn stops at it,
     * and no other request goes out in that turn. No row goes that did not go in an item; once
     * the relay takes requests again, each receiver gets what it lacks once.
     */
    @Test
    fun `e - the relay limits the rate in the middle of a turn`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val d = pairDevice(a, "D")
        settle(listOf(a, b, c, d))
        a.met(b, c)
        a.signedOne { runBlocking { a.removeDevice(d.device) } }
        a.saved(NativeChange.NewItem(noteRow("Owed to B and C")))
        val receivers = listOf(b, c, d)
        val rows = receivers.associateWith { a.outboxIds(it.device) }
        assertTrue(rows.values.none { it.isEmpty })
        val slots = receivers.associateBy { a.slotTo(it.device) }
        val queue = ScriptedQueue(mail.mailbox)
        val limited = AtomicBoolean(false)
        val limitedAt = AtomicInteger(-1)
        val rateLimited = RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, retryAfterSeconds = 60L)
        queue.onAdd = { _, _, pass ->
            if (limited.get()) {
                rateLimited
            } else {
                pass().also { answer ->
                    if (answer is RelayQueueResult.Done) {
                        limitedAt.set(queue.requests.size)
                        limited.set(true)
                    }
                }
            }
        }
        queue.onOther = { if (limited.get()) rateLimited else null }
        NativeLeaveRunner(a, mail, queue).use { runner ->
            assertFalse(runner.leaveDue())
        }
        val first = slots.getValue(checkNotNull(queue.requests.first { it.method == "PUT" }.slot))
        val after = queue.requests.drop(limitedAt.get())
        val others = receivers - first
        // The active receivers go first: D, which is not active, was not the first.
        assertTrue(first != d)
        // The first refusal stops the turn: the add it refused is the one request after the limit.
        assertEquals(1, after.size, "The requests after the limit: $after")
        assertEquals("PUT", after.single().method)
        assertTrue(after.none { it.slot == a.slotTo(d.device) }, "$after")
        println("(e) requests in the turn: ${queue.requests.size}, after the limit: ${after.size}")
        // No row went that did not go in an item.
        others.forEach { assertEquals(rows.getValue(it), a.outboxIds(it.device), "$it") }
        assertTrue(a.outboxIds(first.device).isEmpty)
        // The relay takes requests again; a new turn, with no back-off left.
        limited.set(false)
        queue.onAdd = { _, _, pass -> pass() }
        queue.onOther = { null }
        NativeLeaveRunner(a, mail, queue).use { runner -> assertTrue(runner.leaveDue()) }
        receivers.forEach { receiver ->
            assertTrue(a.outboxIds(receiver.device).isEmpty, "$receiver")
            mail.assertEachOnce(a, receiver)
        }
        assertTrue(mail.statementsIn(a, d).isNotEmpty())
        assertTrue(listOf(b, c).all { r -> mail.opened(a, r).any { it.entries.isNotEmpty() } })
        queue.assertNothingDeleted()
    }

    // ------------------------------------------------------------------------ (f)

    /** B's slot is full: B waits, its rows kept; C, in the same turn, is left its items. */
    @Test
    fun `f - a full slot keeps one receiver waiting, and the others are left their items`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        a.met(b, c)
        mail.put(a, b, List(mail.limits.items) { Random.nextBytes(JUNK_BYTES) })
        a.saved(NativeChange.NewItem(noteRow("Owed to both")))
        val rowsB = a.outboxIds(b.device)
        assertFalse(rowsB.isEmpty)
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            assertFalse(runner.leaveDue())
        }
        assertEquals(1, queue.count("PUT", a.slotTo(b.device)))
        assertEquals(rowsB, a.outboxIds(b.device))
        assertEquals(mail.limits.items, mail.slot(a, b).size)
        assertTrue(a.outboxIds(c.device).isEmpty)
        assertTrue(mail.opened(a, c).any { it.entries.isNotEmpty() })
    }

    // ------------------------------------------------------------------------ (g)

    /**
     * The relay took an add toward B, which is not active, and its answer was lost on the way
     * back: the leave finds the item in the slot, counts it left and drops the rows. One item,
     * no second add.
     */
    @Test
    fun `g - an add whose answer was lost is found in the slot`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        queue.onAdd = { _, index, pass ->
            val stored = pass()
            if (index == 0) RelayQueueResult.Failed(RelayMailboxError.NETWORK) else stored
        }
        val removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
        NativeLeaveRunner(a, mail, queue).use { runner ->
            assertTrue(runner.leaveDue())
            assertEquals(1, runner.leave.left.value)
        }
        assertEquals(1, queue.count("PUT"))
        assertEquals(listOf(removal), mail.statementsIn(a, b))
        assertTrue(a.outboxIds(b.device).isEmpty)
        queue.assertNothingDeleted()
    }

    /**
     * The relay took an add toward B and its answer was a timeout, which may have stored it
     * (`RelayQueueResult.Failed`): the leave looks for it in the slot once, finds it, counts it
     * left and drops the rows. One item, no second add.
     */
    @Test
    fun `g - an add that timed out after the relay took it is found in the slot`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        queue.onAdd = { _, index, pass ->
            val stored = pass()
            if (index == 0) RelayQueueResult.Failed(RelayMailboxError.TIMEOUT) else stored
        }
        val item = noteRow("Once")
        a.saved(NativeChange.NewItem(item))
        NativeLeaveRunner(a, mail, queue, retryMs = 1L).use { runner ->
            assertTrue(runner.leaveDue())
            assertEquals(1, runner.leave.left.value)
        }
        assertEquals(1, queue.count("PUT"))
        assertEquals(1, mail.opened(a, b).size)
        assertTrue(a.outboxIds(b.device).isEmpty)
        val round = b.fetchRound(mail)
        assertEquals(1, round.taken)
        assertEquals(0, round.refused)
        assertEquals("Once", b.cipher(item.cipherId)?.data_?.name)
    }

    // ------------------------------------------------------------------------ (h)

    /**
     * A statement arrives, as a session delivers one, between the making of a leave's items and
     * the check before its first add: the state's number moved, so what was made is dropped and
     * made again from the new state. The statement came from B, so it is not left to B.
     */
    @Test
    fun `h - a statement delivered between planning and sending drops what was planned`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.saved(NativeChange.NewItem(noteRow("Planned")))
        val planned = a.outboxIds(b.device)
        val settings = b.laterBuildSettings(1uL)
        val once = AtomicBoolean(true)
        NativeLeaveRunner(a, mail).use { runner ->
            runner.leave.beforeCheck = { _, _ ->
                if (once.getAndSet(false)) takeByHand(a, b, Bundle(statements = listOf(settings)))
            }
            assertTrue(runner.leaveDue())
            assertEquals(1, runner.leave.dropped.value)
            assertEquals(1, runner.leave.left.value)
        }
        val settingsId = statementId(a, settings)
        assertTrue(settingsId in a.heldStatements())
        val items = mail.opened(a, b)
        assertEquals(1, items.size)
        assertEquals(planned.entries.size, items.single().entries.size)
        assertTrue(settingsId !in mail.statementsIn(a, b))
        assertTrue(a.outboxIds(b.device).isEmpty)
    }

    @Test
    fun `h - a stale leave keeps even its unsendable row until the new plan is checked`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.saved(NativeChange.NewItem(noteRow("Send this")))
        val sendable = a.outboxIds(b.device)
        val missing = Id.of(ByteArray(ID_BYTES) { 5 })
        a.locked { database ->
            val rows = NativeOutboxIds(entries = listOf(missing))
            NativeOutbox(database, a.accountId).add(b.device, rows, a.now.toEpochMilliseconds())
        }
        val pending = a.outboxIds(b.device)
        val settings = b.laterBuildSettings(1uL)
        NativeLeaveRunner(a, mail).use { runner ->
            val plans = ConcurrentLinkedQueue<NativeOutboxIds>()
            val adds = ConcurrentLinkedQueue<NativeOutboxIds>()
            runner.leave.beforeCheck = { _, _ ->
                plans += a.outboxIds(b.device)
                if (plans.size == 1) takeByHand(a, b, Bundle(statements = listOf(settings)))
            }
            runner.leave.beforeAddCheck = { _, _ -> adds += a.outboxIds(b.device) }
            assertTrue(runner.leaveDue())
            assertEquals(listOf(pending, pending), plans.toList())
            assertEquals(listOf(sendable), adds.toList())
            assertEquals(1, runner.leave.dropped.value)
        }
        assertEquals(1, mail.opened(a, b).single().entries.size)
        assertTrue(a.outboxIds(b.device).isEmpty)
    }

    /**
     * An entry arrives, as a session delivers one, between the making of a leave's items and the
     * check before its first add: entries do not move the state's number, so what was made is
     * still current and goes as made. The entry came from B, so it is not left to B.
     */
    @Test
    fun `h - an entry delivered between planning and sending leaves what was planned as it is`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.saved(NativeChange.NewItem(noteRow("Planned")))
        val planned = a.outboxIds(b.device)
        val fromB = noteRow("From B")
        b.saved(NativeChange.NewItem(fromB))
        val once = AtomicBoolean(true)
        val stateNumber = AtomicInteger()
        NativeLeaveRunner(a, mail).use { runner ->
            runner.leave.beforeCheck = { _, _ ->
                if (once.getAndSet(false)) {
                    val before = a.stateNumber()
                    handOverByHand(b, a).bundles.forEach { takeByHand(a, b, it) }
                    stateNumber.set((a.stateNumber() - before).toInt())
                }
            }
            assertTrue(runner.leaveDue())
            assertEquals(0, runner.leave.dropped.value)
            assertEquals(1, runner.leave.left.value)
        }
        assertEquals(0, stateNumber.get(), "Taking the entry moved the state's number.")
        assertEquals("From B", a.cipher(fromB.cipherId)?.data_?.name)
        val items = mail.opened(a, b)
        assertEquals(1, items.size)
        assertEquals(planned.entries.size, items.single().entries.size)
        assertTrue(a.outboxIds(b.device).isEmpty)
    }

    // ------------------------------------------------------------------------ (i)

    /**
     * A later `settings` leaves the unread letter alone. A new cut sends both removals
     * immediately. When B shows stale ends after a restore, only the removals go again.
     */
    @Test
    fun `i - a later settings stays out of a new letter and the reply to stale ends`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val removal: Id
        val cut: Id
        val settings: Id
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            val first = mail.slot(a, b).map { it.entry }
            settings = a.takeOwnSettings(version = 1uL)
            assertTrue(a.outboxIds(b.device).isEmpty, "A row for a device that is not active.")
            assertTrue(runner.leaveDue())
            assertEquals(first, mail.slot(a, b).map { it.entry })
            // A new removal sends both at once.
            cut = a.signedOneId { a.hostRemove(RemovalTarget.DeviceCut(b.device)) }
            assertEquals(NativeOutboxIds(statements = listOf(cut)), a.outboxIds(b.device))
            assertTrue(runner.leaveDue())
            assertEquals(first, mail.slot(a, b).map { it.entry }.take(1))
            val letter = mail.opened(a, b).last().statementIds(b)
            assertEquals(setOf(removal, cut), letter.toSet())
            assertTrue(settings !in letter)
            assertTrue(a.outboxIds(b.device).isEmpty)
            // B put back from a backup made before its removal: its slot is empty, as the B that
            // read it left it, and a day later it shows its ends as if active.
            mail.slot(a, b).forEach { runBlocking { mail.mailbox.delete(refOf(mail, a, b), it.entry) } }
            a.now += 1.days
            val ends = b.locked { endsToward(b.store(), a.device) }
            mail.put(b, a, listOf(makeItem(b, a, Bundle(ends = ends))))
            assertEquals(1, runner.fetchRound().taken)
            // B lacks all three statements. Only the removals get rows.
            assertEquals(setOf(removal, cut), a.outboxIds(b.device).statements.toSet())
            assertTrue(runner.leaveDue())
            assertEquals(setOf(removal, cut), mail.statementsIn(a, b).toSet())
            mail.assertEachOnce(a, b)
            assertTrue(a.outboxIds(b.device).isEmpty)
        }
        queue.assertNothingDeleted()
        b.fetchRound(mail)
        assertTrue(b.isStopped())
    }

    // ------------------------------------------------------------------------ (j) letters

    /**
     * B holds an item A left while it was active, unread, when A removes it. The leave to B adds
     * one letter beside it with the removal alone. Nothing is listed or deleted.
     */
    @Test
    fun `j - a removed device is left one letter with just its removal beside what its slot holds`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        val removal: Id
        val settings: Id
        val before: List<String>
        val requests: Int
        NativeLeaveRunner(a, mail, queue).use { runner ->
            a.saved(NativeChange.NewItem(noteRow("Unread")))
            settings = a.takeOwnSettings(version = 1uL)
            assertTrue(runner.leaveDue())
            assertTrue(settings in mail.statementsIn(a, b))
            before = mail.slot(a, b).map { it.entry }
            requests = queue.requests.size
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
        }
        assertEquals(listOf("PUT"), queue.requests.drop(requests).map { it.method })
        assertEquals(before, mail.slot(a, b).map { it.entry }.take(before.size))
        assertEquals(listOf(removal), mail.opened(a, b).last().statementIds(b))
        assertTrue(a.outboxIds(b.device).isEmpty)
        queue.assertNothingDeleted()
        b.fetchRound(mail)
        assertTrue(b.isStopped())
    }

    /**
     * B was left its letter; a row of its removal is written again, as where B shows it lacks
     * it. Within the day, the letter would hold nothing new: nothing goes, and the row stays. A
     * day after the letter, that row sends it again.
     */
    @Test
    fun `j - a letter with nothing new waits a day`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            val removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            assertEquals(1, queue.count("PUT"))
            a.owe(b, removal)
            assertTrue(runner.leaveDue())
            assertEquals(1, queue.count("PUT"))
            assertEquals(NativeOutboxIds(statements = listOf(removal)), a.outboxIds(b.device))
            a.now += 1.days
            assertTrue(runner.leaveDue())
            assertEquals(2, queue.count("PUT"))
            assertTrue(a.outboxIds(b.device).isEmpty)
            assertEquals(listOf(removal, removal), mail.statementsIn(a, b))
        }
        queue.assertNothingDeleted()
    }

    /**
     * B was left its letter of its removal; a minute later the host cuts it too. The cut is new:
     * its letter goes at once, beside the first, with both removals.
     */
    @Test
    fun `j - a letter with a new removal goes at once`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        val removal: Id
        val cut: Id
        NativeLeaveRunner(a, mail, queue).use { runner ->
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            a.now += 1.minutes
            cut = a.signedOneId { a.hostRemove(RemovalTarget.DeviceCut(b.device)) }
            assertTrue(runner.leaveDue())
        }
        val letters = mail.opened(a, b).map { it.statementIds(b) }
        assertEquals(listOf(removal), letters.first())
        assertEquals(setOf(removal, cut), letters.last().toSet())
        assertEquals(2, letters.size)
        assertTrue(a.outboxIds(b.device).isEmpty)
        queue.assertNothingDeleted()
    }

    /**
     * B was left its letter of its removal. The host cuts it, and the relay answers that B's slot
     * is full: the row stays, B waits its back-off, and the letter before still holds the
     * removal. Once there is room, the letter of both goes.
     */
    @Test
    fun `j - a full slot keeps the rows and waits, the letter before holding the removal`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        val full = AtomicBoolean(false)
        queue.onAdd = { _, _, pass -> if (full.get()) RelayQueueResult.SlotFull(retryAfterSeconds = 300L) else pass() }
        val removal: Id
        val cut: Id
        NativeLeaveRunner(a, mail, queue, retryMs = 1L).use { runner ->
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            cut = a.signedOneId { a.hostRemove(RemovalTarget.DeviceCut(b.device)) }
            full.set(true)
            assertFalse(runner.leaveDue())
            assertEquals(NativeOutboxIds(statements = listOf(cut)), a.outboxIds(b.device))
            assertEquals(listOf(listOf(removal)), mail.opened(a, b).map { it.statementIds(b) })
            full.set(false)
            assertTrue(eventuallyTrue { runner.leaveDue() })
        }
        assertEquals(setOf(removal, cut), mail.opened(a, b).last().statementIds(b).toSet())
        assertTrue(a.outboxIds(b.device).isEmpty)
        queue.assertNothingDeleted()
        b.fetchRound(mail)
        assertTrue(b.isStopped())
    }

    /**
     * A guest removes its own device G2, and the host's device H holds the host's `settings`.
     * G2's slot has room for one item. The one letter contains just the guest's removal.
     */
    @Test
    fun `j - only the guest's removal goes in the letter to its device`() {
        val mail = TestMail()
        val host = shareableHost("H")
        val g1 = inviteGuest(host, "G1")
        val g2 = pairDevice(g1, "G2")
        try {
            settle(listOf(host, g1, g2))
            val settings = host.takeOwnSettings(version = 1uL)
            val removal = g1.signedOne { runBlocking { g1.removeDevice(g2.device) } }
            settle(listOf(host, g1))
            assertTrue(removal in host.heldStatements())
            assertTrue(settings in host.heldStatements())
            val toG2 = host.slotTo(g2.device)
            val queue = ScriptedQueue(mail.mailbox)
            // G2's slot has room for one item.
            queue.onAdd = { ref, _, pass ->
                if (ref.slot == toG2 && mail.mailbox.queueItems(ref.slot).isNotEmpty()) {
                    RelayQueueResult.SlotFull(retryAfterSeconds = 300L)
                } else {
                    pass()
                }
            }
            NativeLeaveRunner(host, mail, queue).use { runner -> assertTrue(runner.leaveDue()) }
            assertEquals(1, queue.count("PUT", toG2))
            assertEquals(listOf(removal), mail.opened(host, g2).single().statementIds(g2))
            assertTrue(host.outboxIds(g2.device).isEmpty)
            queue.assertNothingDeleted()
            g2.fetchRound(mail)
            assertTrue(g2.isStopped())
        } finally {
            g1.driver.close()
            g2.driver.close()
        }
    }

    /**
     * A guest's device G1 removes its device G2 while G3, another of its devices, apart, adds a
     * device: the guest's statements fork. Once G1 and G3 met, G1 adds a device, whose
     * `deviceAdd` names both ends in `prev`. G2 holds the guest's later statements, taken by hand
     * (`prev` is not a condition of taking a statement), but not its removal,
     * and shows the host's device H its ends as if active. The guest's row of those ends is the
     * same as H's: equal ends do not prove G2 holds the removal. H's row of
     * the removal stays, and its next leave leaves G2 its letter.
     */
    @Test
    fun `j - equal ends of a guest keep the row of its removal the device does not show`() {
        val mail = TestMail()
        val host = shareableHost("H")
        val g1 = inviteGuest(host, "G1")
        val g2 = pairDevice(g1, "G2")
        val g3 = pairDevice(g1, "G3")
        try {
            settle(listOf(host, g1, g2, g3))
            val removal = g1.signedOne { runBlocking { g1.removeDevice(g2.device) } }
            addDevice(g3)
            settle(listOf(g1, g3))
            val merged = addDevice(g1)
            settle(listOf(host, g1))
            assertEquals(NativeOutboxIds(statements = listOf(removal)), host.outboxIds(g2.device))
            // G2 takes what the guest signed beside and after the removal, but not the removal.
            val later = host.heldStatements() - g2.heldStatements() - removal
            assertTrue(merged in later)
            val bytes = g1.locked {
                val store = g1.store()
                later.map { PublicBytes(checkNotNull(store.statementBytes(it))) }
            }
            takeByHand(g2, g1, Bundle(statements = bytes))
            assertTrue(removal !in g2.heldStatements())
            val guest = checkNotNull(host.locked { host.store().statements().statements[removal]?.by })
            val ends = g2.locked { endsToward(g2.store(), host.device) }
            val hosts = host.locked { endsToward(host.store(), g1.device) }
            // The guest's tips are the same; its count and digest show what G2 lacks behind them.
            assertEquals(hosts.statements[guest]?.tips, ends.statements[guest]?.tips, "The guest's tips differ.")
            assertNotEquals(hosts.statements[guest], ends.statements[guest], "The guest's rows are the same.")
            NativeLeaveRunner(host, mail).use { runner ->
                mail.put(g2, host, listOf(makeItem(g2, host, Bundle(ends = ends))))
                assertEquals(1, runner.fetchRound().taken)
                assertEquals(listOf(removal), host.outboxIds(g2.device).statements)
                assertTrue(runner.leaveDue())
            }
            assertTrue(removal in mail.statementsIn(host, g2))
            assertTrue(host.outboxIds(g2.device).isEmpty)
            g2.fetchRound(mail)
            assertTrue(g2.isStopped())
        } finally {
            g1.driver.close()
            g2.driver.close()
            g3.driver.close()
        }
    }

    /**
     * G1 removes its device G2, then adds a device: that `deviceAdd` names the removal in `prev`,
     * so the removal is no tip of the guest's. G2 takes both by hand and shows the host's device
     * H its ends. They name the removal nowhere, but the guest's row is H's, its count and digest
     * too: G2 holds every statement of the guest H holds, the removal among
     * them. H's row of the removal goes, and its next leave leaves G2 nothing.
     */
    @Test
    fun `j - a removed device whose row of the guest is this device's has the row of its removal go`() {
        val mail = TestMail()
        val host = shareableHost("H")
        val g1 = inviteGuest(host, "G1")
        val g2 = pairDevice(g1, "G2")
        try {
            settle(listOf(host, g1, g2))
            val removal = g1.signedOne { runBlocking { g1.removeDevice(g2.device) } }
            val added = addDevice(g1)
            settle(listOf(host, g1))
            assertEquals(NativeOutboxIds(statements = listOf(removal)), host.outboxIds(g2.device))
            assertEquals(setOf(removal, added), host.heldStatements() - g2.heldStatements())
            // The removal last: a device that takes its own removal takes nothing after it.
            takeByHand(g2, g1, Bundle(statements = g1.bytesOf(listOf(added, removal))))
            val guest = checkNotNull(host.locked { host.store().statements().statements[removal]?.by })
            val ends = g2.locked { endsToward(g2.store(), host.device) }
            val hosts = host.locked { endsToward(host.store(), g1.device) }
            assertEquals(listOf(added), ends.statements[guest]?.tips)
            assertEquals(hosts.statements[guest], ends.statements[guest], "The guest's rows differ.")
            NativeLeaveRunner(host, mail).use { runner ->
                mail.put(g2, host, listOf(makeItem(g2, host, Bundle(ends = ends))))
                assertEquals(1, runner.fetchRound().taken)
                assertTrue(host.outboxIds(g2.device).isEmpty)
                runner.leaveDue()
            }
            assertEquals(emptyList(), mail.opened(host, g2))
        } finally {
            g1.driver.close()
            g2.driver.close()
        }
    }

    /**
     * As the case before, but G3, another of the guest's devices, apart, adds a device beside the
     * removal, and G1's next `deviceAdd` names both. G2 takes the removal and G1's `deviceAdd`,
     * and not G3's. The guest's tips in G2's ends are H's, its count and digest are not: they do
     * not show what G2 holds behind the tips. H keeps the row of the removal, which G2 holds, and
     * its next leave leaves G2 its letter.
     */
    @Test
    fun `j - a removed device whose row of the guest has another count keeps the row of its removal`() {
        val mail = TestMail()
        val host = shareableHost("H")
        val g1 = inviteGuest(host, "G1")
        val g2 = pairDevice(g1, "G2")
        val g3 = pairDevice(g1, "G3")
        try {
            settle(listOf(host, g1, g2, g3))
            val removal = g1.signedOne { runBlocking { g1.removeDevice(g2.device) } }
            val beside = addDevice(g3)
            settle(listOf(g1, g3))
            val merged = addDevice(g1)
            settle(listOf(host, g1))
            takeByHand(g2, g1, Bundle(statements = g1.bytesOf(listOf(merged, removal))))
            val g2Holds = g2.heldStatements()
            assertTrue(removal in g2Holds && merged in g2Holds && beside !in g2Holds)
            val guest = checkNotNull(host.locked { host.store().statements().statements[removal]?.by })
            val ends = g2.locked { endsToward(g2.store(), host.device) }
            val hosts = host.locked { endsToward(host.store(), g1.device) }
            assertEquals(hosts.statements[guest]?.tips, ends.statements[guest]?.tips)
            assertEquals(hosts.statements.getValue(guest).count - 1u, ends.statements.getValue(guest).count)
            NativeLeaveRunner(host, mail).use { runner ->
                mail.put(g2, host, listOf(makeItem(g2, host, Bundle(ends = ends))))
                assertEquals(1, runner.fetchRound().taken)
                assertEquals(listOf(removal), host.outboxIds(g2.device).statements)
                assertTrue(runner.leaveDue())
            }
            assertTrue(removal in mail.statementsIn(host, g2))
            assertTrue(host.outboxIds(g2.device).isEmpty)
        } finally {
            g1.driver.close()
            g2.driver.close()
            g3.driver.close()
        }
    }

    /**
     * A guest's device G1 removes its device G2, and the host's device H cuts G2: H owes G2 both
     * removals. They do not fit one item together (made so here: the letter keeps its first
     * statement, as `give.letterItems` does where each removal is more than half an item). H's
     * letter to G2 is one item of the host's cut, first in a session's order. The rows of both go
     * once the relay took it, and nothing more goes: one add, and the loop rests. G2 takes the cut
     * and stops.
     *
     * A letter fits in one item. Any one applicable removal stops the device.
     */
    @Test
    fun `j - two removals that do not fit one item together leave a letter of the host's alone`() {
        val mail = TestMail()
        val host = shareableHost("H")
        val g1 = inviteGuest(host, "G1")
        val g2 = pairDevice(g1, "G2")
        try {
            settle(listOf(host, g1, g2))
            val removal = g1.signedOne { runBlocking { g1.removeDevice(g2.device) } }
            settle(listOf(host, g1))
            val cut = host.signedOneId { host.hostRemove(RemovalTarget.DeviceCut(g2.device)) }
            assertEquals(setOf(removal, cut), host.outboxIds(g2.device).statements.toSet())
            val toG2 = host.slotTo(g2.device)
            val queue = ScriptedQueue(mail.mailbox)
            NativeLeaveRunner(host, mail, queue).use { runner ->
                runner.leave.itemsOf = { items -> items.map(::firstOnly) }
                assertTrue(runner.leaveDue())
                assertTrue(host.outboxIds(g2.device).isEmpty)
                val turns = runner.leave.turns.value
                Thread.sleep(IDLE_MS)
                val idle = runner.leave.turns.value - turns
                assertTrue(idle <= 1, "The loop turned $idle times.")
                assertTrue(runner.leaveDue())
            }
            assertEquals(1, queue.count("PUT", toG2))
            assertEquals(listOf(listOf(cut)), mail.opened(host, g2).map { it.statementIds(g2) })
            queue.assertNothingDeleted()
            g2.fetchRound(mail)
            assertTrue(g2.isStopped())
            assertTrue(cut in g2.heldStatements())
        } finally {
            g1.driver.close()
            g2.driver.close()
        }
    }

    /**
     * B was left its letter of its removal; B's ends then show it lacks it (a row written again,
     * as `shown` writes it), and the letter, which holds nothing new, is put off a day, its row
     * kept. A minute later the host cuts B. The new cut ends the wait: B's next letter, one item,
     * holds both, the removal put off among them, and every row goes once the relay took it.
     */
    @Test
    fun `j - a removal put off goes in the letter of the next removal`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        val removal: Id
        val cut: Id
        NativeLeaveRunner(a, mail, queue).use { runner ->
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            a.owe(b, removal)
            assertTrue(runner.leaveDue())
            assertEquals(1, queue.count("PUT"))
            assertEquals(NativeOutboxIds(statements = listOf(removal)), a.outboxIds(b.device))
            a.now += 1.minutes
            cut = a.signedOneId { a.hostRemove(RemovalTarget.DeviceCut(b.device)) }
            assertTrue(runner.leaveDue())
            assertTrue(a.outboxIds(b.device).isEmpty)
        }
        assertEquals(2, queue.count("PUT"))
        assertEquals(setOf(removal, cut), mail.opened(a, b).last().statementIds(b).toSet())
        queue.assertNothingDeleted()
        b.fetchRound(mail)
        assertTrue(b.isStopped())
    }

    /**
     * As above, but the removal put off and the cut do not fit one item together (made so here,
     * as in the case of the guest's removal). The letter, of the removal alone, holds nothing the
     * last one did not: it waits out the day of the first letter, the rows of both kept, and then
     * goes, and both rows go. B holds its removal in the first letter all along, and stops on it.
     */
    @Test
    fun `j - a removal put off and a cut that does not fit beside it wait out the day together`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        val removal: Id
        NativeLeaveRunner(a, mail, queue).use { runner ->
            removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            a.owe(b, removal)
            assertTrue(runner.leaveDue())
            runner.leave.itemsOf = { items -> items.map(::firstOnly) }
            a.now += 1.minutes
            val cut = a.signedOneId { a.hostRemove(RemovalTarget.DeviceCut(b.device)) }
            assertTrue(runner.leaveDue())
            assertEquals(1, queue.count("PUT"))
            assertEquals(setOf(removal, cut), a.outboxIds(b.device).statements.toSet())
            a.now += 1.days
            assertTrue(runner.leaveDue())
            assertTrue(a.outboxIds(b.device).isEmpty)
        }
        assertEquals(listOf(listOf(removal), listOf(removal)), mail.opened(a, b).map { it.statementIds(b) })
        queue.assertNothingDeleted()
        b.fetchRound(mail)
        assertTrue(b.isStopped())
    }

    /**
     * B left A an item of its ends before A removed it, and A left B its letter. A's round takes
     * B's item: B lacks its removal, and the row is written again. The delete of the item gives
     * way (made so here, as a delete that waits for the relay's budget once the next round is
     * due): the item stays on the relay. A day later the letter goes again, and its row goes. The
     * next round deletes the item and does not fetch it again: its old ends write no row, and no
     * letter goes a day after.
     */
    @Test
    fun `w - an item whose delete gave way is not taken again, and its old ends write no row`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val ends = b.locked { endsToward(b.store(), a.device) }
        mail.put(b, a, listOf(makeItem(b, a, Bundle(ends = ends))))
        val fromB = slotOf(b, a)
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            val removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
            assertTrue(runner.leaveDue())
            assertTrue(a.outboxIds(b.device).isEmpty)
            // The rounds of one fetch, as a link's: the first delete gives way, as one that waits
            // for the relay's budget once the next round is due.
            val fetch = runner.fetch()
            val gaveWay = AtomicBoolean(true)
            val giving = object : RelayMailboxQueue by queue {
                override suspend fun delete(
                    ref: RelayQueueRef,
                    entry: String,
                ): RelayQueueResult<Unit> {
                    if (gaveWay.getAndSet(false)) throw RelayQueueYielded()
                    return queue.delete(ref, entry)
                }
            }
            assertEquals(1, runBlocking { fetch.round(a.accountId, giving, mail.ticket, mail.limits) }.taken)
            assertEquals(1, mail.mailbox.queueItems(fromB).size)
            assertEquals(NativeOutboxIds(statements = listOf(removal)), a.outboxIds(b.device))
            a.now += 1.days
            assertTrue(runner.leaveDue())
            assertTrue(a.outboxIds(b.device).isEmpty)
            assertEquals(2, queue.count("PUT"))
            // The next round: the item's delete goes, and it is not fetched again.
            a.now += 1.hours
            runBlocking { fetch.round(a.accountId, giving, mail.ticket, mail.limits) }
            assertTrue(a.outboxIds(b.device).isEmpty)
            assertTrue(mail.mailbox.queueItems(fromB).isEmpty())
            assertEquals(1, queue.count("GET", fromB))
            a.now += 1.days
            assertTrue(runner.leaveDue())
            assertEquals(2, queue.count("PUT"))
        }
    }

    // ------------------------------------------------------------------------ (n)

    /**
     * Relay storage is turned off just as a leave's items are made (`NativeRelayStorage`): its
     * rows go, and the leave stops at once. Not one request goes to the relay, and no row is
     * written again: not of an active receiver, nor of one that is not active.
     */
    @Test
    fun `n - relay storage turned off as a leave is made stops it at once`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val d = pairDevice(a, "D")
        settle(listOf(a, b, c, d))
        a.met(b, c)
        a.signedOne { runBlocking { a.removeDevice(d.device) } }
        a.saved(NativeChange.NewItem(noteRow("Never left")))
        val receivers = listOf(b, c, d)
        assertTrue(receivers.none { a.outboxIds(it.device).isEmpty })
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            val once = AtomicBoolean(true)
            runner.leave.beforeCheck = { _, _ ->
                if (once.getAndSet(false)) assertTrue(NativeRelayStorage(a.manager).set(a.accountId, false))
            }
            assertTrue(runner.leaveDue())
            assertEquals(1, runner.leave.dropped.value)
        }
        assertEquals(emptyList(), queue.requests.toList())
        receivers.forEach { assertTrue(a.outboxIds(it.device).isEmpty, "$it") }
    }

    // ------------------------------------------------------------------------ (g), (e)

    /**
     * An add toward B timed out, which may have stored it, and the listing that looks for it in
     * the slot is refused by the relay as a whole (`rate_limited`): the turn stops there, as at an
     * add's refusal. That listing is the last request; C, due in the same turn, waits with its
     * rows, and so does B.
     */
    @Test
    fun `g - a listing refused after an add that timed out stops the turn`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        a.met(b, c)
        a.saved(NativeChange.NewItem(noteRow("Owed to B and C")))
        val rows = listOf(b, c).associateWith { a.outboxIds(it.device) }
        assertTrue(rows.values.none { it.isEmpty })
        val queue = ScriptedQueue(mail.mailbox)
        queue.onAdd = { _, index, pass ->
            val stored = pass()
            if (index == 0) RelayQueueResult.Failed(RelayMailboxError.TIMEOUT) else stored
        }
        val rateLimited = RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, retryAfterSeconds = 60L)
        queue.onOther = { method -> rateLimited.takeIf { method == "LIST" } }
        NativeLeaveRunner(a, mail, queue).use { runner ->
            assertFalse(runner.leaveDue())
        }
        assertEquals(listOf("PUT", "LIST"), queue.requests.map { it.method })
        rows.forEach { (receiver, ids) -> assertEquals(ids, a.outboxIds(receiver.device), "$receiver") }
    }

    // ------------------------------------------------------------------------ (o)

    /**
     * A sync's turn leaves B an item of A's ends alone, and as that add goes, A saves an item:
     * B has a row again. The sync is not done before that row is left too.
     */
    @Test
    fun `o - a row written while a sync's last add goes is left before the sync is done`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        assertTrue(a.outboxIds(b.device).isEmpty)
        val queue = ScriptedQueue(mail.mailbox)
        val once = AtomicBoolean(true)
        queue.onAdd = { _, _, pass ->
            pass().also { if (once.getAndSet(false)) a.saved(NativeChange.NewItem(noteRow("During the add"))) }
        }
        NativeLeaveRunner(a, mail, queue).use { runner ->
            assertTrue(runner.leaveDue())
        }
        val items = mail.opened(a, b)
        assertTrue(items.first().let { it == Bundle(ends = it.ends) }, "The first item is of ends alone.")
        assertTrue(items.any { it.entries.isNotEmpty() })
        assertTrue(a.outboxIds(b.device).isEmpty)
    }

    /**
     * A sync's turn leaves B an item of A's ends alone, and that add waits. Meanwhile A saves an
     * item, a second sync asks for a turn and stops waiting, and then the first stops waiting too.
     * Once the add goes, the loop forces no turn for them: the new row waits out its grace. The
     * test looks once the loop answered both asks, whatever their batches.
     */
    @Test
    fun `o - a sync whose callers all stopped waiting forces no turn`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val queue = ScriptedQueue(mail.mailbox)
        val adding = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        queue.onAdd = { _, index, pass ->
            if (index == 0) {
                adding.complete(Unit)
                gate.await()
            }
            pass()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val answered = AtomicInteger()
        try {
            NativeLeaveRunner(a, mail, queue).use { runner ->
                runner.leave.afterAsks = { _, asks -> answered.addAndGet(asks) }
                val first = scope.launch { runner.leave.leaveDue(a.accountId) }
                runBlocking { withTimeout(SESSION_MS) { adding.await() } }
                a.saved(NativeChange.NewItem(noteRow("While no sync waits")))
                val rows = a.outboxIds(b.device)
                assertFalse(rows.isEmpty)
                assertFailsWith<TimeoutCancellationException> { runner.leaveDue(IDLE_MS.milliseconds) }
                runBlocking { first.cancelAndJoin() }
                gate.complete(Unit)
                runBlocking { withTimeout(SESSION_MS) { while (answered.get() < 2) delay(PAUSE_MS) } }
                assertEquals(1, queue.count("PUT"), "Only the add of the ends went.")
                assertEquals(rows, a.outboxIds(b.device))
            }
        } finally {
            scope.cancel()
        }
    }

    // ------------------------------------------------------------------------ (p)

    /**
     * A's leave seals its ends for B; before that add, a fetch round takes B's new item, so A's
     * ends change and B is due to be told them. The add of the ends sealed before goes, and does
     * not count as telling B the ends after: the next turn tells them.
     */
    @Test
    fun `p - a fetch's notice that comes while ends go is not consumed by them`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val fromB = noteRow("From B")
        b.saved(NativeChange.NewItem(fromB))
        mail.put(b, a, leftItems(b, a))
        NativeLeaveRunner(a, mail).use { runner ->
            val once = AtomicBoolean(true)
            runner.leave.beforeCheck = { _, receiver ->
                if (receiver == b.device && once.getAndSet(false)) assertEquals(1, runner.fetchRound().taken)
            }
            assertTrue(runner.leaveDue())
        }
        assertEquals("From B", a.cipher(fromB.cipherId)?.data_?.name)
        val told = mail.opened(a, b).map { it.ends }
        assertEquals(2, told.size, "The ends before the fetch, then the ends after it.")
        assertTrue(told.none { it.isEmpty })
        assertTrue(told[0] != told[1])
    }

    // ------------------------------------------------------------------------ (q)

    /**
     * A's turn chose B, active, with no session, and made its leave; just then a session of A
     * and B opens. The leave adds nothing: the session hands B its rows, and nothing goes twice.
     */
    @Test
    fun `q - a session that opens after the turn chose a receiver hands its rows, nothing twice`() =
        sessionAfterPlanning(changeState = false)

    @Test
    fun `q - a session wins over replanning when the state also changed after sealing`() =
        sessionAfterPlanning(changeState = true)

    private fun sessionAfterPlanning(changeState: Boolean) {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("By session")
        a.saved(NativeChange.NewItem(item))
        assertFalse(a.outboxIds(b.device).isEmpty)
        val before = a.stateNumber()
        val queue = ScriptedQueue(mail.mailbox)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            NativeLeaveRunner(a, mail, queue).use { runner ->
                val once = AtomicBoolean(true)
                runner.leave.beforeCheck = { _, receiver ->
                    if (receiver == b.device && once.getAndSet(false)) {
                        if (changeState) a.takeOwnSettings(version = 1uL)
                        scope.link(a, b, AtomicLong())
                        withTimeout(SESSION_MS) { while (!a.sessions.isOpen(a.accountId, b.device)) delay(PAUSE_MS) }
                    }
                }
                assertTrue(runner.leaveDue())
                assertFalse(once.get())
                if (changeState) assertTrue(a.stateNumber() > before)
                assertEquals(0, runner.leave.dropped.value)
            }
            assertEquals(0, queue.count("PUT", a.slotTo(b.device)))
            runBlocking {
                withTimeout(SESSION_MS) {
                    while (b.cipher(item.cipherId) == null || !a.outboxIds(b.device).isEmpty) delay(PAUSE_MS)
                }
            }
            assertTrue(mail.slot(a, b).isEmpty())
        } finally {
            scope.cancel()
        }
    }

    // ------------------------------------------------------------------------ (l)

    /**
     * Forty devices are removed, each with a row of its removal, and B, active, is owed a new
     * item. A sync's turns leave to B first, before any device that is not active and in the
     * same turn as the first of them; then at most [NATIVE_LEAVE_NOT_ACTIVE] of those a turn,
     * until every one of them was left its removal.
     */
    @Test
    fun `l - an active receiver is left to first, and the devices that are not active a batch a turn`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.met(b)
        val removed = List(REMOVED) { index -> pairDevice(a, "R$index") }
        try {
            removed.forEach { r -> a.signedOne { runBlocking { a.removeDevice(r.device) } } }
            a.saved(NativeChange.NewItem(noteRow("Owed to B")))
            assertFalse(a.outboxIds(b.device).isEmpty)
            val slots = (removed + b).associateBy { a.slotTo(it.device) }
            val queue = ScriptedQueue(mail.mailbox)
            val adds = ConcurrentLinkedQueue<Pair<Int, SyncDevice>>()
            NativeLeaveRunner(a, mail, queue).use { runner ->
                queue.onAdd = { ref, _, pass ->
                    adds += runner.leave.turns.value to slots.getValue(ref.slot)
                    pass()
                }
                assertTrue(runner.leaveDue())
            }
            val (firstTurn, firstTo) = adds.first()
            assertEquals(b, firstTo)
            val notActive = adds.filter { it.second != b }
            assertEquals(firstTurn, notActive.first().first, "The first turn left to no device that is not active.")
            val byTurn = notActive.groupBy({ it.first }, { it.second })
            assertTrue(byTurn.values.all { it.size <= NATIVE_LEAVE_NOT_ACTIVE }, "$byTurn")
            assertTrue(byTurn.size >= 2, "$byTurn")
            assertEquals(removed.toSet(), notActive.map { it.second }.toSet())
            assertEquals(REMOVED, notActive.size)
            removed.forEach { r ->
                assertEquals(1, mail.statementsIn(a, r).size, "$r")
                assertTrue(a.outboxIds(r.device).isEmpty, "$r")
            }
            println("(l) turns: ${byTurn.mapValues { it.value.size }}")
        } finally {
            removed.forEach { it.driver.close() }
        }
    }

    // ------------------------------------------------------------------------ (m)

    /**
     * The order a turn tries the devices that are not active in: those of a removal first, each
     * group by id from the one after the last of it tried, round to the first. Where none is ever
     * left (each stays due), batches of two from the cursors the last batch left still reach
     * every one of six within three turns.
     */
    @Test
    fun `m - the devices that are not active are tried removals first, from after the last one tried`() {
        val ids = (1..6).map { Id.of(byteArrayOf(it.toByte())) }
        val (one, two, three) = ids
        val (four, five, six) = ids.drop(3)
        val others = ids - two - five
        val after = NotActiveCursor(removals = four, others = four)
        assertEquals(listOf(five, two, six, one, three, four), notActiveBatch(listOf(two, five), others, after, 6, 0))
        assertEquals(
            listOf(two, five, one, three, four, six),
            notActiveBatch(listOf(two, five), others, NotActiveCursor(), 6, 0),
        )
        // Each group from its own cursor.
        assertEquals(
            listOf(two, five, six, one),
            notActiveBatch(listOf(two, five), others, NotActiveCursor(removals = five, others = four), 4, 0),
        )
        var cursor = NotActiveCursor()
        val reached = HashSet<Id>()
        repeat(3) {
            val batch = notActiveBatch(emptyList(), ids, cursor, 2, 1)
            reached += batch
            cursor = cursor.copy(others = batch.last())
        }
        assertEquals(ids.toSet(), reached)
    }

    /**
     * The removals never let up: more devices with a removal are due than a batch holds, every
     * turn, none of them ever left. The devices whose rows hold no removal still have their share
     * of each batch, a quarter: every one of them is tried within as many turns as their share
     * takes to go round them. The removals keep the rest of each batch, and go first. Where fewer
     * others are due, the removals take what they leave.
     */
    @Test
    fun `m - the devices with no removal have a share of each batch while removals never let up`() {
        val removals = (0 until 100).map { Id.of(byteArrayOf(1, it.toByte())) }
        val others = (0 until 20).map { Id.of(byteArrayOf(2, it.toByte())) }
        val share = NATIVE_LEAVE_NOT_ACTIVE_OTHERS
        var cursor = NotActiveCursor()
        val reached = HashSet<Id>()
        val turns = (others.size + share - 1) / share
        repeat(turns) {
            val batch = notActiveBatch(removals, others, cursor)
            assertEquals(NATIVE_LEAVE_NOT_ACTIVE, batch.size)
            val (withRemoval, without) = batch.partition { it in removals }
            assertEquals(NATIVE_LEAVE_NOT_ACTIVE - share, withRemoval.size)
            // The removals go first.
            assertEquals(withRemoval, batch.take(withRemoval.size))
            reached += without
            cursor = NotActiveCursor(removals = withRemoval.last(), others = without.last())
        }
        assertEquals(others.toSet(), reached, "Within $turns turns")
        // Two others due: the removals take the rest of the batch.
        val few = notActiveBatch(removals, others.take(2), NotActiveCursor())
        assertEquals(NATIVE_LEAVE_NOT_ACTIVE - 2, few.count { it in removals })
        // No removal due: the others fill the batch.
        assertEquals(others, notActiveBatch(emptyList(), others, NotActiveCursor()))
    }

    // ------------------------------------------------------------------------ (r), (s), (t), (x), (y), (z), (aa)

    @Test
    fun `a queue too small for ends alone does not mark them told`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val tiny = tinyMail()
        NativeLeaveRunner(a, tiny).use { runner ->
            assertFalse(runner.leaveDue())
            assertTrue(a.accountId in runner.leave.limitedAccounts.value)
            assertTrue(runBlocking { runner.leave.sizeBlocks(a.accountId).first().isEmpty() })
            assertTrue(tiny.slot(a, b).isEmpty())
        }
        val mail = TestMail()
        NativeLeaveRunner(a, mail).use { assertTrue(it.leaveDue()) }
        assertFalse(mail.opened(a, b).single().ends.isEmpty)
    }

    @Test
    fun `three immediate replans then a fourth 413 pauses delivery until the connection changes`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val mail = TestMail()
        val queue = a.queueWithRefusedChanges(mail, b)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            assertFalse(runner.leaveDue())
            assertTrue(a.accountId in runner.leave.limitedAccounts.value)
            assertFalse(runner.leaveDue())
            val sizes = queue.requests.filter { it.method == "PUT" }.map { it.size }
            assertEquals(4, sizes.size)
            assertTrue(sizes.zipWithNext().all { (first, next) -> next < first })
        }
        NativeLeaveRunner(a, mail).use { runner ->
            assertTrue(runner.leaveDue())
            assertFalse(a.accountId in runner.leave.limitedAccounts.value)
        }
        assertEquals(12, mail.opened(a, b).sumOf { it.entries.size })
    }

    @Test
    fun losingQueueSupportRetiresSizeRefusalsForOtherReceivers() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val mail = TestMail()
        val queue = a.queueWithRefusedChanges(mail, b)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            val blocks = runner.leave.sizeBlocks(a.accountId)
            assertFalse(runner.leaveDue())
            assertEquals(setOf(b.device), runBlocking { blocks.first().keys })
            queue.onAdd = { _, _, _ -> RelayQueueResult.Unsupported }
            a.saved(NativeChange.NewItem(noteRow("New for C")))
            assertFalse(runner.leaveDue())
            assertFalse(a.outboxIds(c.device).isEmpty)
            assertTrue(runBlocking { blocks.first().isEmpty() })
            assertFalse(a.accountId in runner.leave.limitedAccounts.value)
        }
    }

    @Test
    fun `persistent 413 with Retry-After backs off twice then replans at a smaller size`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        repeat(4) { a.saved(NativeChange.NewItem(noteRow("Kept $it", notes = "x".repeat(8_000)))) }
        val queue = ScriptedQueue(mail.mailbox)
        queue.onAdd = { _, index, pass ->
            if (index < 3) RelayQueueResult.TooLarge(retryAfterSeconds = 1) else pass()
        }
        NativeLeaveRunner(a, mail, queue, retryMs = 1L).use { runner ->
            assertTrue(eventuallyTrue { runner.leaveDue() })
            assertTrue(runBlocking { runner.leave.sizeBlocks(a.accountId).first().isEmpty() })
        }
        val sizes = queue.requests.filter { it.method == "PUT" }.map { it.size }
        assertEquals(List(3) { sizes.first() }, sizes.take(3))
        assertTrue(sizes[3] < sizes.first())
        val received = mail.opened(a, b)
        assertTrue(received.count { it.entries.isNotEmpty() } >= 2)
        assertEquals(4, received.sumOf { it.entries.size })
        assertTrue(a.outboxIds(b.device).isEmpty)
    }

    /**
     * B is owed its removal, and its letter does not fit an item (made
     * so here). Nothing goes, and its rows go: no row is left with nothing to send.
     */
    @Test
    fun `t - a letter that does not fit an item leaves nothing, and its rows go`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.signedOne { runBlocking { a.removeDevice(b.device) } }
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner ->
            runner.leave.itemsOf = { items -> items.map(::tooLarge) }
            assertTrue(runner.leaveDue())
            assertTrue(runBlocking { runner.leave.sizeBlocks(a.accountId).first().isEmpty() })
        }
        assertEquals(0, queue.count("PUT"))
        assertTrue(a.outboxIds(b.device).isEmpty)
    }

    // ------------------------------------------------------------------------ (v)

    /**
     * B, active, was told A's ends. A fetch's notice of B comes, and B's only row is of an entry
     * A does not hold, which goes. The leave that drops it consumes the notice: D, removed and
     * owed its removal again, is left it in the same turn, not a turn later.
     */
    @Test
    fun `v - a fetch's notice of an active device whose rows all go is consumed by that leave`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val d = pairDevice(a, "D")
        settle(listOf(a, b, d))
        a.met(b)
        val removal = a.signedOne { runBlocking { a.removeDevice(d.device) } }
        NativeLeaveRunner(a, mail).use { runner ->
            assertTrue(runner.leaveDue())
            a.now += 1.days
            a.locked { database ->
                val outbox = NativeOutbox(database, a.accountId)
                val now = a.now.toEpochMilliseconds()
                outbox.add(b.device, NativeOutboxIds(entries = listOf(Id.of(ByteArray(ID_BYTES) { 5 }))), now)
                outbox.add(d.device, NativeOutboxIds(statements = listOf(removal)), now)
                database.transaction {
                    runner.leave.shown(database, a.accountId, b.device, Ends.None, emptyList(), this)
                }
            }
            // The turn each leave was made in: B's of its rows, then D's of its letter.
            val madeIn = ConcurrentLinkedQueue<Int>()
            runner.leave.itemsOf = { items -> items.also { madeIn += runner.leave.turns.value } }
            assertTrue(runner.leaveDue())
            assertEquals(2, madeIn.size, "$madeIn")
            assertEquals(madeIn.first(), madeIn.last(), "D was left to a turn after B's rows went.")
        }
        assertTrue(a.outboxIds(b.device).isEmpty)
        assertTrue(a.outboxIds(d.device).isEmpty)
    }

    // ------------------------------------------------------------------------ (r)

    /**
     * A, B and C, active devices of the host, hold 600 statements of the host besides. A signs X
     * while C signs Y; A takes Y, then signs Z, which names both. B takes X and Z, and not Y: its
     * tips of the host are A's, its count and digest are not. The rows of all three toward B were
     * lost. B shows A its ends: A writes rows of a page of 512 of the host's statements, Y not
     * among them; shown again before they went, nothing more. They go, B takes them, and shows
     * its ends again, the same: the next page holds the rest, Y among them, and none of the first.
     * B takes Y, and its next ends owe it nothing. A page is more than B's slot holds at once:
     * B fetches between A's leaves, and a full slot waits a millisecond here.
     */
    @Test
    fun `r - a statement missing behind equal tips past the first page goes in the second report's`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        try {
            settle(listOf(a, b, c))
            // Seed the shared history explicitly. A quiet session can still be planning this many statements.
            val history = List(REPAIR_STATEMENTS) { addDevice(a) }
            val shared = Bundle(statements = a.bytesOf(history))
            takeByHand(b, a, shared)
            takeByHand(c, a, shared)
            val x = addDevice(a)
            val y = addDevice(c)
            takeByHand(a, c, Bundle(statements = c.bytesOf(listOf(y))))
            val z = addDevice(a)
            takeByHand(b, a, Bundle(statements = a.bytesOf(listOf(x, z))))
            assertEquals(setOf(y), a.heldStatements() - b.heldStatements())
            // What the relay lost: A's rows toward B.
            a.locked { NativeOutbox(it, a.accountId).removeAll(b.device) }
            a.met(b)
            val ends = b.locked { endsToward(b.store(), a.device) }
            val hosts = a.locked { endsToward(a.store(), b.device) }
            val host = checkNotNull(a.locked { a.store().statements().account.host })
            assertEquals(hosts.statements.getValue(host).tips, ends.statements.getValue(host).tips)
            assertNotEquals(hosts.statements.getValue(host), ends.statements.getValue(host))
            NativeLeaveRunner(a, mail, retryMs = 1L).use { runner ->
                val report = {
                    mail.put(b, a, listOf(makeItem(b, a, Bundle(ends = b.locked { endsToward(b.store(), a.device) }))))
                    assertEquals(1, runner.fetchRound().taken)
                }
                // The rows toward B go, B fetching between leaves where its slot is full.
                val deliver = {
                    var leaves = 0
                    while (!a.outboxIds(b.device).isEmpty && leaves++ < DELIVERIES) {
                        runner.leaveDue()
                        b.fetchRound(mail)
                    }
                    assertTrue(a.outboxIds(b.device).isEmpty)
                }
                report()
                val first = a.outboxIds(b.device).statements
                assertEquals(NATIVE_OWED_STATEMENTS, first.size)
                assertTrue(y !in first)
                // Shown again while the page waits: no other page.
                report()
                assertEquals(first, a.outboxIds(b.device).statements)
                deliver()
                assertEquals(setOf(y), a.heldStatements() - b.heldStatements())
                report()
                val second = a.outboxIds(b.device).statements
                assertTrue(y in second, "Y is not in the second page.")
                assertEquals(emptySet(), first.toSet() intersect second.toSet())
                deliver()
                assertEquals(a.heldStatements(), b.heldStatements())
                report()
                assertEquals(emptyList(), a.outboxIds(b.device).statements)
            }
        } finally {
            b.driver.close()
            c.driver.close()
        }
    }

    /**
     * A and B, active devices of the host, hold the same statements. A removed D and signed after
     * it, so the removal is no tip of the host's. B shows A its ends twice, and A leaves between:
     * the rows of the host are A's, so A writes no row of a statement, the removal's neither.
     */
    @Test
    fun `r - two active devices that hold the same statements write no row of one for the other`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val d = pairDevice(a, "D")
        try {
            settle(listOf(a, b, d))
            val removal = a.signedOne { runBlocking { a.removeDevice(d.device) } }
            addDevice(a)
            settle(listOf(a, b))
            assertEquals(a.heldStatements(), b.heldStatements())
            a.met(b)
            val ends = b.locked { endsToward(b.store(), a.device) }
            assertTrue(ends.statements.values.none { removal in it.tips })
            NativeLeaveRunner(a, mail).use { runner ->
                repeat(2) {
                    mail.put(b, a, listOf(makeItem(b, a, Bundle(ends = ends))))
                    assertEquals(1, runner.fetchRound().taken)
                    assertEquals(emptyList(), a.outboxIds(b.device).statements)
                    assertTrue(runner.leaveDue())
                }
            }
        } finally {
            b.driver.close()
            d.driver.close()
        }
    }

    /**
     * A and B, active devices of the host, hold the same statements; A then signs S1, S2 and
     * S3, each naming the one before, and writes rows of them toward B. B takes S1 alone, and
     * shows A its ends: S1 is a tip in them, so its row goes. S2 is behind S3 and the ends show
     * neither: their rows stay, though they wait, and no page of the host's statements is made
     * while they do.
     */
    @Test
    fun `r - a row goes where the ends show its statement held, and a waiting one they do not show stays`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        try {
            settle(listOf(a, b))
            a.met(b)
            val signed = List(3) { addDevice(a) }
            assertEquals(signed.toSet(), a.outboxIds(b.device).statements.toSet())
            takeByHand(b, a, Bundle(statements = a.bytesOf(signed.take(1))))
            val ends = b.locked { endsToward(b.store(), a.device) }
            assertTrue(ends.statements.values.any { signed[0] in it.tips })
            NativeLeaveRunner(a, mail).use { runner ->
                a.locked { db ->
                    db.transaction { runner.leave.shown(db, a.accountId, b.device, ends, emptyList(), this) }
                }
            }
            assertEquals(signed.drop(1).toSet(), a.outboxIds(b.device).statements.toSet())
        } finally {
            b.driver.close()
        }
    }

    /**
     * B shows A ends whose row of the host has another digest than A's, report after report:
     * a difference that never goes. The first page holds the host's statements its ends do not
     * show as tips; once they went, the same ends get no other. A signs S, whose row goes with
     * the next leave; the same ends again get S alone, a tip of A's they do not show. Ends that
     * change start a new cycle.
     */
    @Test
    fun `r - ends whose row never changes get one cycle of the rest, then only the tips they do not show`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        try {
            settle(listOf(a, b))
            a.met(b)
            val host = checkNotNull(a.locked { a.store().statements().account.host })
            val real = b.locked { endsToward(b.store(), a.device) }
            val row = real.statements.getValue(host)
            val shown = { digest: Byte ->
                val other = row.copy(digest = PublicBytes(ByteArray(ID_BYTES) { digest }))
                Ends.of(real.statements + (host to other), real.chains)
            }
            val hosts = a.locked { a.store().statements().statements.values.filter { it.by == host }.map { it.id } }
            NativeLeaveRunner(a, mail).use { runner ->
                val report = { digest: Byte ->
                    a.locked { db ->
                        db.transaction {
                            runner.leave.shown(db, a.accountId, b.device, shown(digest), emptyList(), this)
                        }
                    }
                }
                report(1)
                val first = a.outboxIds(b.device).statements
                assertEquals((hosts - row.tips.toSet()).toSet(), first.toSet())
                assertTrue(runner.leaveDue())
                report(1)
                assertEquals(emptyList(), a.outboxIds(b.device).statements)
                val s = addDevice(a)
                assertTrue(runner.leaveDue())
                assertTrue(a.outboxIds(b.device).isEmpty)
                report(1)
                assertEquals(listOf(s), a.outboxIds(b.device).statements)
                assertTrue(runner.leaveDue())
                // Ends that change: a new cycle, from where the last stopped.
                report(2)
                assertEquals((hosts - row.tips.toSet() + s).toSet(), a.outboxIds(b.device).statements.toSet())
            }
        } finally {
            b.driver.close()
        }
    }

    /**
     * B shows A ends whose row of the host never changes, as above: one cycle of the rest goes,
     * and the same ends then get nothing. A restarts, and B shows the same ends a day later:
     * nothing still. Seven days after the cycle ended they get the rest again: where a page went
     * that the relay let expire unread, behind a tip B cannot read, it goes again.
     */
    @Test
    fun `r - a cycle that ended starts again 7 days later, after a restart too`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        try {
            settle(listOf(a, b))
            a.met(b)
            val host = checkNotNull(a.locked { a.store().statements().account.host })
            val real = b.locked { endsToward(b.store(), a.device) }
            val row = real.statements.getValue(host)
            val other = row.copy(digest = PublicBytes(ByteArray(ID_BYTES) { 1 }))
            val shown = Ends.of(real.statements + (host to other), real.chains)
            val hosts = a.locked { a.store().statements().statements.values.filter { it.by == host }.map { it.id } }
            val rest = (hosts - row.tips.toSet()).toSet()
            NativeLeaveRunner(a, mail).use { runner ->
                a.locked { db ->
                    db.transaction { runner.leave.shown(db, a.accountId, b.device, shown, emptyList(), this) }
                }
                assertEquals(rest, a.outboxIds(b.device).statements.toSet())
                assertTrue(runner.leaveDue())
                a.locked { db ->
                    db.transaction { runner.leave.shown(db, a.accountId, b.device, shown, emptyList(), this) }
                }
                assertEquals(emptyList(), a.outboxIds(b.device).statements)
            }
            // A new process: what the cycle is kept in is its row of B.
            a.restart()
            a.now += 1.days
            NativeLeaveRunner(a, mail).use { runner ->
                a.locked { db ->
                    db.transaction { runner.leave.shown(db, a.accountId, b.device, shown, emptyList(), this) }
                }
                assertEquals(emptyList(), a.outboxIds(b.device).statements)
                a.now += 6.days
                a.locked { db ->
                    db.transaction { runner.leave.shown(db, a.accountId, b.device, shown, emptyList(), this) }
                }
                assertEquals(rest, a.outboxIds(b.device).statements.toSet())
            }
        } finally {
            b.driver.close()
        }
    }

    // ------------------------------------------------------------------------ (w)

    /**
     * B was removed and A left it its removal; B never fetched it, and leaves A an item with no
     * ends: A owes it its removal again.
     */
    @Test
    fun `w - a removed device that leaves an item with no ends is owed its removal again`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
        NativeLeaveRunner(a, mail).use { runner ->
            assertTrue(runner.leaveDue())
            assertTrue(a.outboxIds(b.device).isEmpty)
            mail.put(b, a, listOf(makeItem(b, a, Bundle())))
            assertEquals(1, runner.fetchRound().taken)
            assertEquals(listOf(removal), a.outboxIds(b.device).statements)
        }
    }

    /**
     * As above, but A's build is below the account's minimum: the item with no ends writes no
     * row. Then A's relay storage is off: nothing is written either.
     */
    @Test
    fun `w - an item with no ends writes no row below the minimum, nor with relay storage off`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.signedOne { runBlocking { a.removeDevice(b.device) } }
        NativeLeaveRunner(a, mail).use { runner ->
            assertTrue(runner.leaveDue())
            a.takeOwnSettings(version = 2uL)
            assertTrue(a.locked { a.store().isBelowMinimum() })
            mail.put(b, a, listOf(makeItem(b, a, Bundle())))
            assertEquals(1, runner.fetchRound().taken)
            assertTrue(a.outboxIds(b.device).isEmpty)
            assertTrue(runBlocking { NativeRelayStorage(a.manager).set(a.accountId, false) })
            mail.put(b, a, listOf(makeItem(b, a, Bundle())))
            runner.fetchRound()
            assertTrue(a.outboxIds(b.device).isEmpty)
        }
    }

    /**
     * B was removed and took it: it stopped. Rows toward C are left from before: B's next turn
     * leaves nothing, and drops every row.
     */
    @Test
    fun `w - a device that stopped keeps no rows`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val removal = a.signedOne { runBlocking { a.removeDevice(b.device) } }
        NativeLeaveRunner(a, mail).use { assertTrue(it.leaveDue()) }
        b.fetchRound(mail)
        assertTrue(b.isStopped())
        b.owe(c, removal)
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(b, mail, queue).use { assertTrue(it.leaveDue()) }
        assertTrue(b.locked { NativeOutbox(it, b.accountId).receivers().isEmpty() })
        assertEquals(emptyList(), queue.requests.toList())
    }

    // ------------------------------------------------------------------------ support

    /** [item] made larger than an item may be: its first statement many times over. */
    private fun tooLarge(item: LeftItem): LeftItem {
        val first = item.bundle.statements.first()
        val copies = MAILBOX_SIGNED_LIMIT / first.size + 1
        return item.copy(bundle = item.bundle.copy(statements = List(copies) { first }))
    }

    /** [item] of its first statement alone: a letter where the next does not fit beside it. */
    private fun firstOnly(item: LeftItem): LeftItem =
        LeftItem(Bundle(statements = item.bundle.statements.take(1)), item.statements.take(1), emptyList())

    private fun SyncDevice.heldStatements(): Set<Id> = locked { store().statements().statements.keys }

    private fun SyncDevice.isStopped(): Boolean = locked { store().isStopped() }

    private fun SyncDevice.outboxIds(receiver: Id): NativeOutboxIds =
        locked { NativeOutbox(it, accountId).rows(receiver) }

    /** A row of [statement] toward [receiver], as `shown` writes one where it lacks it. */
    private fun SyncDevice.owe(
        receiver: SyncDevice,
        statement: Id,
    ) = locked { database ->
        val row = NativeOutboxIds(statements = listOf(statement))
        NativeOutbox(database, accountId).add(receiver.device, row, now.toEpochMilliseconds())
    }

    /** The leave asked the relay to delete nothing: a slot is only added to. */
    private fun ScriptedQueue.assertNothingDeleted() {
        assertEquals(0, count("DELETE") + count("DELETE_MANY"), "The leave deleted: ${requests.toList()}")
    }

    /** The one statement [sign] made [this] device take. */
    private fun SyncDevice.signedOne(sign: () -> NativeHostAnswer): Id {
        val before = heldStatements()
        assertIs<NativeHostAnswer.Signed>(sign())
        return (heldStatements() - before).single()
    }

    /** The bytes of the statements [ids] [this] device holds, in their order. */
    private fun SyncDevice.bytesOf(ids: Collection<Id>): List<PublicBytes> = locked {
        val store = store()
        ids.map { PublicBytes(checkNotNull(store.statementBytes(it))) }
    }

    /** The statement [sign] made, by its id; others it made too, `rekey` ones, are not this one. */
    private fun SyncDevice.signedOneId(sign: () -> Id): Id = sign().also { assertTrue(it in heldStatements()) }

    /** [this] device, of the host, takes its own `settings` of [version], as a later build of it signs one. */
    private fun SyncDevice.takeOwnSettings(version: ULong): Id {
        val bytes = laterBuildSettings(version)
        takeByHand(this, this, Bundle(statements = listOf(bytes)))
        return statementId(this, bytes)
    }

    private fun statementId(
        device: SyncDevice,
        bytes: PublicBytes,
    ): Id = assertIs<Read.Ok<StatementObject>>(Statements(device.primitives).read(bytes.toByteArray())).value.id

    /** [this] device met [devices] just now: each is one the mailbox leaves items for. */
    private fun SyncDevice.met(vararg devices: SyncDevice) = locked { database ->
        devices.forEach { NativePeers(database, accountId).recordMet(it.device, now) }
    }

    /** One round of fetching of [this] device on [mail]'s relay, then a check against a rebuild. */
    private fun SyncDevice.fetchRound(mail: TestMail): NativeFetchRound = runBlocking {
        NativeMailboxFetch(manager, primitives, sessions, clock)
            .round(accountId, mail.mailbox, mail.ticket, mail.limits)
    }.also { checkAgainstRebuild() }

    /** The ids of the statements in the items of [giver]'s slot toward [receiver], item by item. */
    private fun TestMail.statementsIn(
        giver: SyncDevice,
        receiver: SyncDevice,
    ): List<Id> = opened(giver, receiver).flatMap { it.statementIds(receiver) }

    /** No statement, and no entry, is in two items of [giver]'s slot toward [receiver]. */
    private fun TestMail.assertEachOnce(
        giver: SyncDevice,
        receiver: SyncDevice,
    ) {
        val bundles = opened(giver, receiver)
        val statements = bundles.flatMap { it.statementIds(receiver) }
        val entries = bundles.flatMap { bundle -> bundle.entries.map { it.header.toByteArray().toHexString() } }
        assertEquals(statements.size, statements.toSet().size, "$receiver: a statement left twice")
        assertEquals(entries.size, entries.toSet().size, "$receiver: an entry left twice")
    }

    private fun refOf(
        mail: TestMail,
        giver: SyncDevice,
        receiver: SyncDevice,
    ) = RelayQueueRef(mail.ticket, slotOf(giver, receiver))

    /** [block] until it answers `true`, a few times, a short pause between: for a back-off of a millisecond. */
    private fun eventuallyTrue(block: () -> Boolean): Boolean {
        repeat(TRIES) {
            if (block()) return true
            Thread.sleep(PAUSE_MS)
        }
        return false
    }

    private companion object {
        const val JUNK_BYTES = 100
        const val ID_BYTES = 32
        const val TRIES = 20
        const val PAUSE_MS = 20L

        /** How long a test watches a loop with nothing due, in milliseconds. */
        const val IDLE_MS = 300L

        const val REMOVED = 40

        /** The host's statements A signs before the fork, more than a page holds ([NATIVE_OWED_STATEMENTS]). */
        const val REPAIR_STATEMENTS = 600

        /** The leaves a test of a page larger than a slot waits for at most. */
        const val DELIVERIES = 8
        const val SESSION_MS = 30_000L
    }
}
