package com.artemchep.keyguard.provider.keyguard.transport

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The client's budget of a relay's mailbox request units ([RelayQueueBudget]) and the queue it
 * paces ([PacedRelayMailboxQueue]), on a clock of the test's that moves only when a take waits.
 */
@Suppress("TooManyFunctions") // One test for each rule of the budget, and the clocks they share.
class RelayQueueBudgetTest {
    /** A clock that a wait moves on to its end: a waiting take goes at once, as late as it asked. */
    private class Jumps {
        val now = AtomicLong(0L)

        suspend fun sleep(ms: Long) {
            val until = now.get() + ms
            now.accumulateAndGet(until, ::maxOf)
        }
    }

    private class Take(
        val at: Long,
        val units: Int,
        val priority: RelayQueuePriority,
        val waitedMs: Long,
    )

    private fun budget(
        time: Jumps,
        takes: MutableCollection<Take>,
        units: Int = 10,
        reserve: Int = 2,
    ) = RelayQueueBudget(units, reserve, WINDOW_MS, nowMs = time.now::get, sleep = time::sleep).also { budget ->
        budget.onTaken = { at, cost, priority, waited -> takes += Take(at, cost, priority, waited) }
    }

    /** The most units of [takes] in any window of [WINDOW_MS]. */
    private fun mostInAWindow(takes: Collection<Take>): Int = takes.maxOf { first ->
        takes.filter { it.at >= first.at && it.at < first.at + WINDOW_MS }.sumOf { it.units }
    }

    @Test
    fun `a burst waits for the window and never spends more than the budget in one`() = runBlocking {
        val time = Jumps()
        val takes = ConcurrentLinkedQueue<Take>()
        val budget = budget(time, takes)
        repeat(35) { budget.take(1, RelayQueuePriority.Active) }

        assertEquals(35, takes.size)
        assertEquals(10, mostInAWindow(takes))
        // Ten at once, then ten a window.
        assertEquals(listOf(0L, WINDOW_MS, 2 * WINDOW_MS, 3 * WINDOW_MS), takes.map { it.at }.distinct())
    }

    @Test
    fun `work for devices that are not active leaves the reserve to active work`() = runBlocking {
        val time = Jumps()
        val takes = ConcurrentLinkedQueue<Take>()
        val budget = budget(time, takes)
        repeat(8) { budget.take(1, RelayQueuePriority.Background) }
        // The budget is short for background work, not for active work: it goes at once, from the reserve.
        budget.take(1, RelayQueuePriority.Active)
        budget.take(1, RelayQueuePriority.Active)
        // The next background work waits a window.
        budget.take(1, RelayQueuePriority.Background)

        val active = takes.filter { it.priority == RelayQueuePriority.Active }
        assertEquals(listOf(0L, 0L), active.map { it.at })
        assertEquals(listOf(0L, 0L), active.map { it.waitedMs })
        assertEquals(WINDOW_MS, takes.last().at)
        assertEquals(10, mostInAWindow(takes))
    }

    @Test
    fun `background work waits while active work waits`() = runBlocking {
        val time = Jumps()
        val takes = ConcurrentLinkedQueue<Take>()
        // A clock that moves only when the test says.
        val held = CompletableDeferred<Unit>()
        val waiting = AtomicLong(0L)
        val budget = RelayQueueBudget(
            units = 4,
            reserve = 1,
            windowMs = WINDOW_MS,
            nowMs = time.now::get,
            sleep = { ms ->
                val until = time.now.get() + ms
                waiting.incrementAndGet()
                held.await()
                time.now.accumulateAndGet(until, ::maxOf)
            },
        ).also { it.onTaken = { at, cost, priority, waited -> takes += Take(at, cost, priority, waited) } }
        repeat(4) { budget.take(1, RelayQueuePriority.Active) }
        withContext(Dispatchers.Default) {
            val active = async { budget.take(2, RelayQueuePriority.Active) }
            withTimeout(5_000L) { while (waiting.get() < 1L) delay(1L) }
            val background = async { budget.take(1, RelayQueuePriority.Background) }
            withTimeout(5_000L) { while (waiting.get() < 2L) delay(1L) }
            held.complete(Unit)
            active.await()
            background.await()
        }

        val after = takes.drop(4)
        assertEquals(listOf(RelayQueuePriority.Active, RelayQueuePriority.Background), after.map { it.priority })
        assertTrue(mostInAWindow(takes) <= 4)
    }

    /**
     * A clock of the test's: each take that waits sleeps until the test wakes it, in the order
     * the test chooses; a sleep cut short leaves no sleeper behind.
     */
    private class Held {
        val now = AtomicLong(0L)

        private val lock = Any()

        private val sleepers = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()

        suspend fun sleep(ms: Long) {
            val sleeper = (now.get() + ms) to CompletableDeferred<Unit>()
            synchronized(lock) { sleepers += sleeper }
            try {
                sleeper.second.await()
            } finally {
                synchronized(lock) { sleepers -= sleeper }
            }
            now.accumulateAndGet(sleeper.first, ::maxOf)
        }

        fun sleeping(): List<Long> = synchronized(lock) { sleepers.map { it.first } }

        /** Wakes the sleeper that waits for [until], the first of them, or with [last] the last. */
        fun wake(
            until: Long,
            last: Boolean = false,
        ) {
            val sleeper = synchronized(lock) {
                if (last) sleepers.last { it.first == until } else sleepers.first { it.first == until }
            }
            sleeper.second.complete(Unit)
        }

        /** Wakes every sleeper. */
        fun wakeAll() {
            synchronized(lock) { sleepers.toList() }.forEach { it.second.complete(Unit) }
        }
    }

    private suspend fun awaitSleepers(
        time: Held,
        count: Int,
    ) = withTimeout(5_000L) { while (time.sleeping().size < count) delay(1L) }

    /**
     * Requests at the same priority run in arrival order. Letting a one-unit request
     * bypass a waiting two-unit request could starve the larger request indefinitely.
     */
    @Test
    fun `a later take of fewer units does not pass one that waits`() = runBlocking {
        val time = Held()
        val takes = ConcurrentLinkedQueue<Take>()
        val budget = RelayQueueBudget(4, 1, WINDOW_MS, nowMs = time.now::get, sleep = time::sleep)
            .also { it.onTaken = { at, cost, priority, waited -> takes += Take(at, cost, priority, waited) } }
        repeat(3) { budget.take(1, RelayQueuePriority.Active) }
        withContext(Dispatchers.Default) {
            val large = async { budget.take(2, RelayQueuePriority.Active) }
            awaitSleepers(time, 1)
            val small = async { budget.take(1, RelayQueuePriority.Active) }
            // The small one waits behind the large one: it never takes the free unit.
            withTimeout(5_000L) { while (time.sleeping().size < 2 && !small.isCompleted) delay(1L) }
            assertEquals(3, takes.size, "A later take went before the one that waits.")
            time.wake(WINDOW_MS)
            large.await()
            withTimeout(5_000L) { while (!small.isCompleted) time.wakeAll().also { delay(1L) } }
        }
        assertEquals(listOf(1, 1, 1, 2, 1), takes.map { it.units })
        assertTrue(mostInAWindow(takes) <= 4)
    }

    /**
     * After a 30-second relay pause, the background request wakes first and yields to
     * active work. As soon as that work finishes, the remaining budget is available
     * to the background request without waiting for the full minute to expire.
     */
    @Test
    fun `background work goes as soon as the active work it waited for went`() = runBlocking {
        val time = Held()
        val takes = ConcurrentLinkedQueue<Take>()
        val budget = RelayQueueBudget(10, 2, WINDOW_MS, nowMs = time.now::get, sleep = time::sleep)
            .also { it.onTaken = { at, cost, priority, waited -> takes += Take(at, cost, priority, waited) } }
        budget.take(1, RelayQueuePriority.Active)
        budget.pause(30L)
        withContext(Dispatchers.Default) {
            val active = async { budget.take(1, RelayQueuePriority.Active) }
            awaitSleepers(time, 1)
            val background = async { budget.take(1, RelayQueuePriority.Background) }
            awaitSleepers(time, 2)
            // The background take wakes first: the active one still waits.
            time.wake(30_000L, last = true)
            withTimeout(5_000L) {
                while (time.sleeping().size < 2 && !background.isCompleted) delay(1L)
            }
            time.wake(30_000L)
            active.await()
            withTimeout(5_000L) { while (!background.isCompleted) time.wakeAll().also { delay(1L) } }
        }
        assertEquals(
            listOf(
                RelayQueuePriority.Active to 0L,
                RelayQueuePriority.Active to 30_000L,
                RelayQueuePriority.Background to 30_000L,
            ),
            takes.map { it.priority to it.at },
        )
    }

    @Test
    fun `the relay's Retry-After pauses every take until it ends`() = runBlocking {
        val time = Jumps()
        val takes = ConcurrentLinkedQueue<Take>()
        val budget = budget(time, takes)
        budget.take(1, RelayQueuePriority.Active)
        budget.pause(30L)
        budget.take(1, RelayQueuePriority.Active)
        budget.take(1, RelayQueuePriority.Background)
        // A pause with no time pauses nothing.
        budget.pause(null)
        budget.take(1, RelayQueuePriority.Active)

        assertEquals(listOf(0L, 30_000L, 30_000L, 30_000L), takes.map { it.at })
    }

    @Test
    fun `the paced queue costs a request a unit, a batch list one a 32 slots and a batch delete one a 64 items`() =
        runBlocking {
            val time = Jumps()
            val takes = ConcurrentLinkedQueue<Take>()
            val budget = budget(time, takes, units = 100, reserve = 20)
            val relay = TestRelay(mailbox = TestRelayMailbox())
            val ticket = checkNotNull(relay.openTicket())
            val queue = PacedRelayMailboxQueue(checkNotNull(relay.mailbox), budget)
            val refs = List(65) { RelayQueueRef(ticket, it.toString(16).padStart(RelayQueueRef.SLOT_LENGTH, '0')) }
            val entry = "0".repeat(RelayQueueRef.ENTRY_LENGTH)

            queue.list(refs.first())
            queue.listMany(refs.take(32))
            queue.listMany(refs)
            queue.deleteMany(refs.take(64).map { it to entry })
            queue.deleteMany(refs.map { it to entry })
            withContext(RelayQueuePriority.Background) { queue.delete(refs.first(), entry) }

            assertEquals(listOf(1, 1, 3, 1, 2, 1), takes.map { it.units })
            assertEquals(RelayQueuePriority.Background, takes.last().priority)
            assertTrue(takes.toList().dropLast(1).all { it.priority == RelayQueuePriority.Active })
        }

    @Test
    fun `an answer over the allowance pauses the budget for the relay's time`() = runBlocking {
        val time = Jumps()
        val takes = ConcurrentLinkedQueue<Take>()
        val budget = budget(time, takes)
        val relay = TestRelay(mailbox = TestRelayMailbox())
        val ticket = checkNotNull(relay.openTicket())
        val limited = object : RelayMailboxQueue by checkNotNull(relay.mailbox) {
            override suspend fun list(ref: RelayQueueRef) =
                RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, 42L)
        }
        val queue = PacedRelayMailboxQueue(limited, budget)
        val ref = RelayQueueRef(ticket, "a".repeat(RelayQueueRef.SLOT_LENGTH))

        queue.list(ref)
        queue.list(ref)

        assertEquals(listOf(0L, 42_000L), takes.map { it.at })
    }

    @Test
    fun `each relay has a budget of its own, shared by every queue of it`() {
        val budgets = RelayQueueBudgets()
        val one = RelayEndpoint("https://relay.example.com")
        assertTrue(budgets.of(one) === budgets.of(RelayEndpoint("wss://relay.example.com/v1/ws")))
        assertTrue(budgets.of(one) !== budgets.of(RelayEndpoint("https://other.example.com")))
    }

    private companion object {
        const val WINDOW_MS = 60_000L
    }
}
