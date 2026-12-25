package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.PacedRelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RELAY_QUEUE_BUDGET_UNITS
import com.artemchep.keyguard.provider.keyguard.transport.RELAY_QUEUE_BUDGET_WINDOW_MS
import com.artemchep.keyguard.provider.keyguard.transport.RelayLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueBatchLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudget
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueuePriority
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.TestRelayMailbox
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Sending and fetching share one relay budget. Active work has priority. Delivery to inactive
 * devices only appends items, even when the relay supports batch operations.
 */
@Suppress("TooManyFunctions") // One test for each case of the budget, and what they share.
class NativeMailboxBudgetTest {
    /** A clock that moves only when the test moves it, to the earliest time a take waits for. */
    private class ManualTime {
        private val lock = Any()

        private var nowMs = 0L

        private val sleepers = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()

        fun now(): Long = synchronized(lock) { nowMs }

        suspend fun sleep(ms: Long) {
            val sleeper = synchronized(lock) { ((nowMs + ms) to CompletableDeferred<Unit>()).also { sleepers += it } }
            try {
                sleeper.second.await()
            } finally {
                // A sleep cut short leaves no sleeper behind.
                synchronized(lock) { sleepers.remove(sleeper) }
            }
        }

        fun sleeping(): Int = synchronized(lock) { sleepers.size }

        /** Moves to the earliest time a take waits for, and wakes every take due by then. */
        fun advance() {
            val due = synchronized(lock) {
                val at = sleepers.minOfOrNull { it.first } ?: return
                nowMs = maxOf(nowMs, at)
                sleepers.filter { it.first <= nowMs }.also { sleepers.removeAll(it) }
            }
            due.forEach { it.second.complete(Unit) }
        }
    }

    private class Take(
        val at: Long,
        val units: Int,
        val priority: RelayQueuePriority,
        val waitedMs: Long,
    )

    /** TEST ONLY: the queue slots of [inner], with when each slot was first listed, by [time]. */
    private class FirstListed(
        private val inner: RelayMailboxQueue,
        private val time: ManualTime,
    ) : RelayMailboxQueue by inner {
        val at = ConcurrentHashMap<String, Long>()

        override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
            at.putIfAbsent(ref.slot, time.now())
            return inner.list(ref)
        }
    }

    /**
     * A owes each of 60 devices it removed its removal, and B, active, an item. A's leave spends
     * what work for devices that are not active may of the budget, and waits; then a round of
     * A's fetching starts, which lists B's slot, active, at once, and the 60 others behind the
     * leave. On a clock that moves only to what the takes wait for: no minute holds more than
     * the budget, every request was paced, and no active request waited.
     */
    @Test
    fun `a burst of leave and fetch work stays under the relay's budget, active work first`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.met(b)
        val removed = List(REMOVED) { index -> pairDevice(a, "R$index") }
        try {
            removed.forEach { r -> assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(r.device) }) }
            a.saved(NativeChange.NewItem(noteRow("Owed to B")))
            val time = ManualTime()
            val takes = ConcurrentLinkedQueue<Take>()
            val budget = RelayQueueBudget(units = UNITS, nowMs = time::now, sleep = time::sleep)
            budget.onTaken = { at, units, priority, waited -> takes += Take(at, units, priority, waited) }
            val scripted = ScriptedQueue(mail.mailbox)
            val listed = FirstListed(scripted, time)
            val paced = PacedRelayMailboxQueue(listed, budget)
            val fromB = slotFrom(a, b.device)
            NativeLeaveRunner(a, mail, paced).use { runner ->
                runBlocking(Dispatchers.Default) {
                    val leaving = async { runner.leave.leaveDue(a.accountId) }
                    withTimeout(TIMEOUT_MS) { while (time.sleeping() == 0) delay(1L) }
                    val round = async { runner.fetch().round(a.accountId, paced, mail.ticket, mail.limits) }
                    // B is active: its slot is listed while the leave waits, the clock where it was.
                    withTimeout(TIMEOUT_MS) { while (!listed.at.containsKey(fromB)) delay(1L) }
                    assertEquals(0L, listed.at[fromB])
                    withTimeout(TIMEOUT_MS) {
                        while (!leaving.isCompleted || !round.isCompleted) {
                            if (time.sleeping() > 0) time.advance() else delay(1L)
                        }
                    }
                    assertTrue(leaving.await())
                    assertEquals(NativeFetchEnd.Done, round.await().end)
                }
            }
            // Every request was paced.
            assertEquals(scripted.units(), takes.sumOf { it.units })
            // No minute held more than the budget.
            val most = takes.maxOf { first ->
                takes.filter { it.at >= first.at && it.at < first.at + RELAY_QUEUE_BUDGET_WINDOW_MS }.sumOf { it.units }
            }
            assertTrue(most <= UNITS, "$most units in a minute")
            // The active work never waited; the rest did.
            val (active, background) = takes.partition { it.priority == RelayQueuePriority.Active }
            assertTrue(active.isNotEmpty() && active.all { it.waitedMs == 0L })
            assertTrue(background.any { it.waitedMs > 0L })
            // The round listed the slot of each removed device.
            removed.forEach { r -> assertTrue(listed.at.containsKey(slotFrom(a, r.device)), "$r") }
            println(
                "budget: ${takes.sumOf { it.units }} units in ${time.now() / 1_000} simulated seconds, " +
                    "at most $most in a minute",
            )
        } finally {
            removed.forEach { it.driver.close() }
        }
    }

    /**
     * A owes each of 60 devices it removed its removal; its forced leave spends what work for
     * devices that are not active may of the budget, and waits for more. Just then A saves an
     * item, owed to B, active: B is served at once, the clock where it was, and the leave of
     * the others goes on after. The clock moves only to what the takes wait for.
     */
    @Test
    fun `an active device made due while the leave waits for the budget is served at once`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.met(b)
        val removed = List(REMOVED) { index -> pairDevice(a, "R$index") }
        try {
            removed.forEach { r -> assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(r.device) }) }
            val time = ManualTime()
            val budget = RelayQueueBudget(units = UNITS, nowMs = time::now, sleep = time::sleep)
            val scripted = ScriptedQueue(mail.mailbox)
            val toB = a.slotTo(b.device)
            val dueAt = AtomicLong(-1L)
            val servedAt = AtomicLong(-1L)
            scripted.onAdd = { ref, _, pass ->
                pass().also { if (ref.slot == toB && dueAt.get() >= 0L) servedAt.compareAndSet(-1L, time.now()) }
            }
            val paced = PacedRelayMailboxQueue(scripted, budget)
            NativeLeaveRunner(a, mail, paced).use { runner ->
                runBlocking(Dispatchers.Default) {
                    val leaving = async { runner.leave.leaveDue(a.accountId) }
                    // The leave waits for the budget.
                    withTimeout(TIMEOUT_MS) { while (time.sleeping() == 0) delay(1L) }
                    dueAt.set(time.now())
                    a.saved(NativeChange.NewItem(noteRow("Owed to B now")))
                    // B goes while the clock stands still.
                    withTimeoutOrNull(STILL_MS) { while (servedAt.get() < 0L) delay(1L) }
                    withTimeout(TIMEOUT_MS) {
                        while (!leaving.isCompleted) {
                            if (time.sleeping() > 0) time.advance() else delay(1L)
                        }
                    }
                    assertTrue(leaving.await())
                }
            }
            val waited = servedAt.get() - dueAt.get()
            assertTrue(servedAt.get() >= 0L && waited < SERVED_WITHIN_MS, "B waited $waited ms, simulated")
            assertTrue(a.locked { NativeOutbox(it, a.accountId).receivers().isEmpty() })
            println("active device made due mid-turn: served $waited ms after, simulated")
        } finally {
            removed.forEach { it.driver.close() }
        }
    }

    // ------------------------------------------------------------------------ the check after the wait

    /**
     * A's leave to B, active, waits for the budget, which the test spent to its last unit. A
     * session of A and B opens meanwhile: once the budget lets the add go, the leave checks again,
     * and leaves nothing. The session hands B its rows.
     */
    @Test
    fun `a session that opens while a leave waits for the budget stops the add`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.met(b)
        a.saved(NativeChange.NewItem(noteRow("Owed to B")))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val scripted = waitingLeave(mail, a) { scope.link(a, b, AtomicLong()) }
            assertEquals(0, scripted.count("PUT", a.slotTo(b.device)))
        } finally {
            scope.cancel()
        }
    }

    /**
     * As above, but A's relay storage is turned off while the leave waits: no add goes, and no
     * row is written again.
     */
    @Test
    fun `relay storage turned off while a leave waits for the budget stops the add`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.met(b)
        a.saved(NativeChange.NewItem(noteRow("Owed to B")))
        val scripted = waitingLeave(mail, a) { assertTrue(NativeRelayStorage(a.manager).set(a.accountId, false)) }
        assertEquals(0, scripted.count("PUT"))
        assertTrue(a.locked { NativeOutbox(it, a.accountId).receivers().isEmpty() })
    }

    @Test
    fun `off while the follow-up list of an ambiguous add waits for budget`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.met(b)
        a.saved(NativeChange.NewItem(noteRow("In flight")))
        val time = ManualTime()
        val budget = RelayQueueBudget(units = 1, reserve = 0, nowMs = time::now, sleep = time::sleep)
        val scripted = ScriptedQueue(mail.mailbox)
        scripted.onAdd = { _, _, _ -> RelayQueueResult.Failed(RelayMailboxError.TIMEOUT) }
        NativeLeaveRunner(a, mail, PacedRelayMailboxQueue(scripted, budget)).use { runner ->
            runBlocking(Dispatchers.Default) {
                withTimeout(TIMEOUT_MS) {
                    val leaving = async { runner.leave.leaveDue(a.accountId) }
                    while (time.sleeping() == 0) delay(1L)
                    assertEquals(1, scripted.count("PUT"))
                    assertTrue(NativeRelayStorage(a.manager).set(a.accountId, false))
                    time.advance()
                    leaving.await()
                }
            }
            assertEquals(0, scripted.count("LIST"))
        }
    }

    @Test
    fun `a fetch waiting for budget rechecks storage before it goes`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.saved(NativeChange.NewItem(noteRow("Waiting")))
        mail.put(a, b, leftItems(a, b))
        val time = ManualTime()
        val budget = RelayQueueBudget(units = 1, reserve = 0, nowMs = time::now, sleep = time::sleep)
        val queue = PacedRelayMailboxQueue(mail.mailbox, budget)
        NativeLeaveRunner(b, mail, queue).use { runner ->
            runBlocking(Dispatchers.Default) {
                withTimeout(TIMEOUT_MS) {
                    val fetch = async { runner.fetch().round(b.accountId, queue, mail.ticket, mail.limits) }
                    while (time.sleeping() == 0) delay(1L)
                    assertTrue(NativeRelayStorage(b.manager).set(b.accountId, false))
                    time.advance()
                    assertEquals(NativeFetchEnd.NoAccount, fetch.await().end)
                }
            }
        }
        assertEquals(1, mail.requests("LIST"))
        assertEquals(0, mail.requests("GET"))
    }

    /**
     * A forced leave of [a] on [mail], paced by a budget the test spent to its last unit: once
     * the leave waits for it, [meanwhile] runs, and then the clock moves on until the leave ends.
     * The requests that went.
     */
    private fun waitingLeave(
        mail: TestMail,
        a: SyncDevice,
        meanwhile: suspend () -> Unit,
    ): ScriptedQueue {
        val time = ManualTime()
        val budget = RelayQueueBudget(nowMs = time::now, sleep = time::sleep)
        runBlocking { budget.take(RELAY_QUEUE_BUDGET_UNITS, RelayQueuePriority.Active) }
        val scripted = ScriptedQueue(mail.mailbox)
        val paced = PacedRelayMailboxQueue(scripted, budget)
        NativeLeaveRunner(a, mail, paced).use { runner ->
            runBlocking(Dispatchers.Default) {
                val leaving = async { runner.leave.leaveDue(a.accountId) }
                withTimeout(TIMEOUT_MS) { while (time.sleeping() == 0) delay(1L) }
                assertEquals(0, scripted.requests.size)
                meanwhile()
                withTimeout(TIMEOUT_MS) {
                    while (!leaving.isCompleted) {
                        if (time.sleeping() > 0) time.advance() else delay(1L)
                    }
                }
                leaving.await()
            }
        }
        return scripted
    }

    // ------------------------------------------------------------------------ add only

    /**
     * B holds three items A left it before, unread, when A removes it; the relay takes batches.
     * The leave adds B's letter beside them, and lists and deletes nothing, one item or many.
     */
    @Test
    fun `the slot of a device that is not active is only added to`() {
        val mail = batchMail()
        val (a, b, removal) = removedWithItems(mail)
        val before = mail.slot(a, b).map { it.entry }
        val queue = ScriptedQueue(mail.mailbox)
        NativeLeaveRunner(a, mail, queue).use { runner -> assertTrue(runner.leaveDue()) }

        assertEquals(listOf("PUT"), queue.requests.map { it.method })
        val after = mail.slot(a, b).map { it.entry }
        assertEquals(before, after.take(before.size))
        assertEquals(before.size + 1, after.size)
        assertEquals(listOf(removal), mail.opened(a, b).last().statementIds(b))
        assertTrue(a.locked { NativeOutbox(it, a.accountId).receivers().isEmpty() })
    }

    /** A relay that keeps queue slots, and takes batches. */
    private fun batchMail() = TestMail(
        TestRelay(
            mailbox = TestRelayMailbox(),
            limits = RelayLimits(mailboxQueue = RelayMailboxQueueLimits(batch = RelayMailboxQueueBatchLimits())),
        ),
    )

    /**
     * A and B, which A met; three items A left B before, its own (B can open them); then A
     * removes B: B is owed its removal.
     */
    private fun removedWithItems(mail: TestMail): Triple<SyncDevice, SyncDevice, Id> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.met(b)
        repeat(3) { index -> a.saved(NativeChange.NewItem(noteRow("Unread $index"))) }
        mail.put(a, b, leftItems(a, b))
        val held = a.locked { a.store().statements().statements.keys }
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device) })
        val removal = a.locked { a.store().statements().statements.keys - held }.single()
        return Triple(a, b, removal)
    }

    /** [this] device met [devices] just now: each is one the mailbox leaves items for. */
    private fun SyncDevice.met(vararg devices: SyncDevice) = locked { database ->
        devices.forEach { NativePeers(database, accountId).recordMet(it.device, now) }
    }

    private companion object {
        const val REMOVED = 60

        /**
         * Each of the 60 letters costs one add. Set the budget below that burst and reserve 20
         * units for active work so the test exercises a wait.
         */
        const val UNITS = 50
        const val TIMEOUT_MS = 120_000L

        /** How long, in real time, the clock stands still once B is due. */
        const val STILL_MS = 5_000L

        /** A few seconds of the budget's clock: no wait for the budget's minute. */
        const val SERVED_WITHIN_MS = 5_000L
    }
}
