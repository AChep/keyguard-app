package com.artemchep.keyguard.provider.keyguard.transport

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The mailbox request units a client spends on one relay in a minute at most (the app's choice):
 * under the relay's `RELAY_MAILBOX_REQUESTS_PER_MINUTE`, 120 by default, whose one-minute burst it
 * then never empties (`server/relay/README.md`, "Limits").
 */
const val RELAY_QUEUE_BUDGET_UNITS: Int = 100

/** Of [RELAY_QUEUE_BUDGET_UNITS], the units only [RelayQueuePriority.Active] work may spend (the app's choice). */
const val RELAY_QUEUE_BUDGET_RESERVE: Int = 20

/** The span the budget counts its units over, in milliseconds: the relay's minute. */
const val RELAY_QUEUE_BUDGET_WINDOW_MS: Long = 60_000L

/** The longest the budget pauses for a relay's `Retry-After`, in milliseconds (the app's choice): an hour. */
const val RELAY_QUEUE_BUDGET_PAUSE_MAX_MS: Long = 3_600_000L

/** The slots a batch list names for one request unit (`server/relay`, `MAILBOX_BATCH_SLOTS_PER_UNIT`). */
const val RELAY_QUEUE_LIST_SLOTS_PER_UNIT: Int = 32

/** The items a batch delete names for one request unit (`server/relay`, `MAILBOX_BATCH_ITEMS_PER_UNIT`). */
const val RELAY_QUEUE_DELETE_ITEMS_PER_UNIT: Int = 64

private const val MILLIS_PER_SECOND = 1_000L

/** The request units a batch list of [slots] slots costs: one for each 32, at least one. */
fun relayQueueListUnits(slots: Int): Int = unitsOf(slots, RELAY_QUEUE_LIST_SLOTS_PER_UNIT)

/** The request units a batch delete of [items] items costs: one for each 64, at least one. */
fun relayQueueDeleteUnits(items: Int): Int = unitsOf(items, RELAY_QUEUE_DELETE_ITEMS_PER_UNIT)

private fun unitsOf(
    count: Int,
    perUnit: Int,
): Int = (count.coerceAtLeast(1) + perUnit - 1) / perUnit

/**
 * How urgent the requests to a relay's queue slots are while its [RelayQueueBudget] is short: a
 * coroutine context element, read by [PacedRelayMailboxQueue] for each request made under it.
 * Work with none is [Active].
 */
enum class RelayQueuePriority : CoroutineContext.Element {
    /** Work for an active device: it may spend the whole budget, and goes before [Background]. */
    Active,

    /**
     * Work for a device that is not active: it leaves [RELAY_QUEUE_BUDGET_RESERVE] units to
     * [Active] work, and waits while active work waits.
     */
    Background,
    ;

    override val key: CoroutineContext.Key<*> get() = Key

    companion object Key : CoroutineContext.Key<RelayQueuePriority>
}

/**
 * Background work that gives way to active work (a coroutine context element beside
 * [RelayQueuePriority.Background]): once [due] holds, a take of it that waits for the budget
 * ends at once with [RelayQueueYielded], nothing spent and no request made, so that its caller
 * serves the active work that became due first. A take that does not wait goes as it would.
 */
class RelayQueueYield(val due: StateFlow<Boolean>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RelayQueueYield>

    override fun toString(): String = "RelayQueueYield"
}

/** A take of background work gave way to active work ([RelayQueueYield]): no request went. */
class RelayQueueYielded : IllegalStateException("The background work gave way.")

/**
 * The check a request makes right before it goes, where it waited for the budget first (a
 * coroutine context element, read by [PacedRelayMailboxQueue]): what the request was made for
 * may no longer hold once the wait is over. [pass] throws to stop the request: nothing goes, and
 * the units are spent. A request that did not wait goes at once, as its caller checked it just
 * before.
 */
class RelayQueueGate(val pass: suspend () -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RelayQueueGate>

    override fun toString(): String = "RelayQueueGate"
}

/**
 * A client's budget of the mailbox request units of one relay (`server/relay/README.md`,
 * "Limits"): at most [units] in any [windowMs], counted when a request is about to go, so that
 * every client of it together stays under the relay's allowance of an address instead of
 * bursting into its `429`. [RelayQueuePriority.Background] work spends at most [units] less
 * [reserve], and never while [RelayQueuePriority.Active] work waits. The takes of one priority
 * go in the order they came: a later one never goes before one that waits, whatever their
 * costs, and the next one is woken as the one before it goes. A relay's `Retry-After` pauses it
 * ([pause]): nothing is spent before it ends.
 *
 * [nowMs] and [sleep] are the time it counts by and how it waits: a monotonic clock and
 * [delay] by default.
 */
class RelayQueueBudget(
    private val units: Int = RELAY_QUEUE_BUDGET_UNITS,
    private val reserve: Int = RELAY_QUEUE_BUDGET_RESERVE,
    private val windowMs: Long = RELAY_QUEUE_BUDGET_WINDOW_MS,
    private val nowMs: () -> Long = monotonicMs(),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    init {
        require(units > 0 && reserve in 0 until units && windowMs > 0) { "Not a budget" }
    }

    private class Spent(
        val at: Long,
        val units: Int,
    )

    /** A take in the line of its priority: [wakes] grows where it may go now, as the take before it went. */
    private class Waiter {
        val wakes = MutableStateFlow(0L)
    }

    private val lock = SynchronizedObject()

    /** What was spent in the last [windowMs], oldest first. Under [lock]. */
    private val spent = ArrayDeque<Spent>()

    /** The sum of [spent]. Under [lock]. */
    private var used = 0

    /** The active takes under way, in the order they came: only the first may go. Under [lock]. */
    private val activeLine = ArrayDeque<Waiter>()

    /** The background takes under way, in the order they came: only the first may go. Under [lock]. */
    private val backgroundLine = ArrayDeque<Waiter>()

    /** Nothing is spent before it, by [nowMs]. Under [lock]. */
    private var pausedUntil = Long.MIN_VALUE

    /** TEST ONLY: told each take, by [nowMs]: when, how many units, at what priority, after how long a wait. */
    internal var onTaken: ((at: Long, units: Int, priority: RelayQueuePriority, waitedMs: Long) -> Unit)? = null

    /**
     * Suspends until [cost] units fit the budget at [priority], and every take of [priority]
     * that came before went, then spends them; `true` where it waited. A cost over what
     * [priority] may spend in a window is held to it. Background work whose coroutine gives way
     * ([RelayQueueYield]) throws [RelayQueueYielded] instead of waiting, or as it waits, once
     * active work is due.
     */
    suspend fun take(
        cost: Int,
        priority: RelayQueuePriority,
    ): Boolean {
        val limit = if (priority == RelayQueuePriority.Active) units else units - reserve
        val need = cost.coerceIn(1, limit)
        val line = lineOf(priority)
        val waiter = Waiter()
        synchronized(lock) { line.addLast(waiter) }
        var since: Long? = null
        var waited = false
        try {
            while (true) {
                val (waitMs, seen) = synchronized(lock) {
                    val now = nowMs()
                    val from = since ?: now.also { since = it }
                    expire(now)
                    val wait = waitOf(now, waiter, need, limit, priority)
                    if (wait == 0L) {
                        spent.addLast(Spent(now, need))
                        used += need
                        line.remove(waiter)
                        wakeFirst()
                        onTaken?.invoke(now, need, priority, now - from)
                    }
                    wait to waiter.wakes.value
                }
                if (waitMs == 0L) return waited
                waited = true
                val due = currentCoroutineContext()[RelayQueueYield]
                    ?.takeIf { priority == RelayQueuePriority.Background }
                    ?.due
                if (due?.value == true || !sleptOrWoken(waitMs, waiter, seen, due)) throw RelayQueueYielded()
            }
        } finally {
            // One that gave up, cancelled or yielding, lets the next go.
            synchronized(lock) { if (line.remove(waiter)) wakeFirst() }
        }
    }

    /**
     * [sleep]s [waitMs], or less where [waiter] is woken first, past [seen]: `true`. `false` where
     * [due] held first, and the take gives way.
     */
    private suspend fun sleptOrWoken(
        waitMs: Long,
        waiter: Waiter,
        seen: Long,
        due: StateFlow<Boolean>?,
    ): Boolean = coroutineScope {
        val sleeping = async { sleep(waitMs) }
        val woken = launch {
            waiter.wakes.first { it != seen }
            sleeping.cancel()
        }
        val yielding = due?.let { flow ->
            launch {
                flow.first { it }
                sleeping.cancel()
            }
        }
        try {
            sleeping.await()
        } catch (e: CancellationException) {
            // The sleep was cut short, unless this coroutine itself was cancelled.
            currentCoroutineContext().ensureActive()
            if (!sleeping.isCancelled) throw e
        } finally {
            woken.cancel()
            yielding?.cancel()
        }
        due?.value != true
    }

    /** The line of the takes of [priority]. */
    private fun lineOf(priority: RelayQueuePriority): ArrayDeque<Waiter> = when (priority) {
        RelayQueuePriority.Active -> activeLine
        RelayQueuePriority.Background -> backgroundLine
    }

    /** Under [lock]: the first take of each line looks again whether it may go. */
    private fun wakeFirst() {
        activeLine.firstOrNull()?.wakes?.update { it + 1 }
        backgroundLine.firstOrNull()?.wakes?.update { it + 1 }
    }

    /**
     * The relay answered that this address is over its allowance, to try again in
     * [retryAfterSeconds]: nothing is spent before then, at most [RELAY_QUEUE_BUDGET_PAUSE_MAX_MS]
     * from now. Null names no time, and pauses nothing: the caller backs off.
     */
    fun pause(retryAfterSeconds: Long?) {
        val seconds = retryAfterSeconds?.takeIf { it > 0L } ?: return
        val ms = if (seconds > RELAY_QUEUE_BUDGET_PAUSE_MAX_MS / MILLIS_PER_SECOND) {
            RELAY_QUEUE_BUDGET_PAUSE_MAX_MS
        } else {
            seconds * MILLIS_PER_SECOND
        }
        synchronized(lock) { pausedUntil = maxOf(pausedUntil, nowMs() + ms) }
    }

    /**
     * Under [lock]: how long [waiter], a take of [need] within [limit] at [priority], waits now,
     * 0 where it goes. One that is not the first of its line, or background work while active
     * work waits, is woken once the take before it goes ([wakeFirst]); it looks again by then at
     * the latest, as units free.
     */
    private fun waitOf(
        now: Long,
        waiter: Waiter,
        need: Int,
        limit: Int,
        priority: RelayQueuePriority,
    ): Long {
        val short = used + need - limit
        val behind = lineOf(priority).firstOrNull() !== waiter ||
            (priority == RelayQueuePriority.Background && activeLine.isNotEmpty())
        return when {
            now < pausedUntil -> pausedUntil - now
            behind -> if (short > 0) untilFree(now, short) else nextExpiry(now)
            short > 0 -> untilFree(now, short)
            else -> 0L
        }
    }

    /** Under [lock]: how long until [count] of the units spent leave the window; at least a millisecond. */
    private fun untilFree(
        now: Long,
        count: Int,
    ): Long {
        var freed = 0
        for (spend in spent) {
            freed += spend.units
            if (freed >= count) return (spend.at + windowMs - now).coerceAtLeast(1L)
        }
        return 1L
    }

    /** Under [lock]: how long until the oldest units spent leave the window; at least a millisecond. */
    private fun nextExpiry(now: Long): Long = spent.firstOrNull()
        ?.let { (it.at + windowMs - now).coerceAtLeast(1L) }
        ?: 1L

    /** Under [lock]: what was spent a window ago or more is let go. */
    private fun expire(now: Long) {
        while (true) {
            val oldest = spent.firstOrNull() ?: return
            if (now - oldest.at < windowMs) return
            spent.removeFirst()
            used -= oldest.units
        }
    }

    override fun toString(): String = "RelayQueueBudget"
}

/**
 * The queue slots of [inner], each request paced by [budget] at the priority of the coroutine
 * that makes it ([RelayQueuePriority]): a single request costs one unit, a batch list one for
 * each 32 slots and a batch delete one for each 64 items (`server/relay/README.md`,
 * "Batches"). A request that waited for the budget passes its coroutine's [RelayQueueGate]
 * first. An answer that the address is over the relay's allowance, with a time to try again,
 * pauses the budget until then ([RelayQueueBudget.pause]).
 */
class PacedRelayMailboxQueue(
    private val inner: RelayMailboxQueue,
    private val budget: RelayQueueBudget,
) : RelayMailboxQueue {
    override suspend fun add(
        ref: RelayQueueRef,
        body: ByteArray,
        ttlSeconds: Long?,
    ): RelayQueueResult<RelayQueueAdded> = paced(1) { inner.add(ref, body, ttlSeconds) }

    override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> =
        paced(1) { inner.list(ref) }

    override suspend fun fetch(
        ref: RelayQueueRef,
        entry: String,
        maxBytes: Int,
    ): RelayQueueResult<RelayQueueItem> = paced(1) { inner.fetch(ref, entry, maxBytes) }

    override suspend fun delete(
        ref: RelayQueueRef,
        entry: String,
    ): RelayQueueResult<Unit> = paced(1) { inner.delete(ref, entry) }

    override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
        // An empty batch goes nowhere.
        if (refs.isEmpty()) return inner.listMany(refs)
        return paced(relayQueueListUnits(refs.size)) { inner.listMany(refs) }
    }

    override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
        if (items.isEmpty()) return inner.deleteMany(items)
        return paced(relayQueueDeleteUnits(items.size)) { inner.deleteMany(items) }
    }

    private suspend fun <T> paced(
        cost: Int,
        request: suspend () -> RelayQueueResult<T>,
    ): RelayQueueResult<T> {
        val context = currentCoroutineContext()
        val priority = context[RelayQueuePriority] ?: RelayQueuePriority.Active
        // What the request was made for is checked again once a wait is over.
        if (budget.take(cost, priority)) context[RelayQueueGate]?.pass?.invoke()
        return request().also { answer ->
            if (answer is RelayQueueResult.RetryLater && answer.error == RelayMailboxError.RATE_LIMITED) {
                budget.pause(answer.retryAfterSeconds)
            }
        }
    }

    override fun toString(): String = "PacedRelayMailboxQueue"
}

/**
 * The [RelayQueueBudget] of each relay, by the address of its queue slots: one for every client
 * of a relay in the app, whichever account and connection it is of, as the relay counts the
 * requests of a client address together. [budget] makes one where there is none.
 */
class RelayQueueBudgets(private val budget: () -> RelayQueueBudget = { RelayQueueBudget() }) {
    private val lock = SynchronizedObject()

    private val budgets = HashMap<String, RelayQueueBudget>()

    /** The budget of the relay at [endpoint]. */
    fun of(endpoint: RelayEndpoint): RelayQueueBudget = synchronized(lock) {
        budgets.getOrPut(endpoint.mailboxQueueUrl()) { budget() }
    }

    /** The queue slots [queue] of the relay at [endpoint], paced by its budget. */
    fun paced(
        endpoint: RelayEndpoint,
        queue: RelayMailboxQueue,
    ): RelayMailboxQueue = PacedRelayMailboxQueue(queue, of(endpoint))

    override fun toString(): String = "RelayQueueBudgets"
}
