package com.artemchep.keyguard.provider.nativeaccount.store

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The statements of each native account of the vault as a transaction committed them: one
 * [GiverState] per account, published for the account's state number and
 * shared by every store that reads the account at that number, so that the statements are loaded
 * and decoded once per state, not once per transaction.
 *
 * A store takes an entry where the number it reads in its own transaction is the entry's, and the
 * account, person and device are the store's ([NativeAccountStore]). Every transaction that changes
 * a statement row raises the number, so equal numbers hold equal rows. A store that loads registers
 * publication on the commit of its transaction ([publishAfterCommit]): it publishes what it loaded
 * where the committed number is still the one it read just before the load. A rolled back
 * transaction publishes nothing.
 *
 * An entry holds no key, token, payload or decision: typed statements, as every device reads
 * them. One per account; a publication replaces it. It goes when the account is removed
 * ([drop]), after [idle] unused ([sweep]), and with the vault ([close]); a lookup or publication
 * after [close] finds nothing and keeps nothing.
 */
class NativeStatementSnapshots(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    /** How long an entry nobody took stays. */
    private val idle: Duration = IDLE,
    /**
     * TEST ONLY: each hit loads the statements again in a store of its own, in the same
     * transaction, and fails where they differ from the entry ([sameSnapshot]).
     */
    internal val verify: Boolean = false,
) {
    private class Entry(
        val account: Account,
        val person: Id,
        val device: Id?,
        val number: Long,
        val giver: GiverState,
        var used: TimeMark,
    )

    private val lock = SynchronizedObject()
    private val entries = HashMap<String, Entry>()
    private var closed = false

    private var hits = 0L
    private var misses = 0L
    private var published = 0L
    private var declined = 0L
    private var dropped = 0L

    /** What the snapshots did so far. */
    fun counts(): NativeSnapshotCounts = synchronized(lock) {
        NativeSnapshotCounts(
            hits = hits,
            misses = misses,
            published = published,
            declined = declined,
            dropped = dropped,
            held = entries.size,
        )
    }

    /**
     * The entry of [store]'s account where it was published at [number], the number [store] read
     * in its transaction just now, for the store's account, person and device; else null.
     */
    internal fun take(
        store: NativeAccountStore,
        number: Long,
    ): GiverState? = synchronized(lock) {
        val entry = entries[store.accountId]?.takeIf { !closed && it.isOf(store, number) }
        if (entry == null) {
            misses += 1
            return@synchronized null
        }
        hits += 1
        entry.used = timeSource.markNow()
        entry.giver
    }

    private fun Entry.isOf(
        store: NativeAccountStore,
        number: Long,
    ): Boolean = this.number == number && account == store.account && person == store.person && device == store.device

    /**
     * Publishes [candidate], what a store of [accountId] for [account], [person] and [device]
     * loaded just after it read the number [number], once [transaction], the one that store lives
     * in, commits: only where [committedNumber] is still [number] then ([publish]). Registered on
     * that transaction's own callbacks: opening a nested transaction for it could let a parent
     * commit after one of its children failed.
     *
     * The hook holds these values alone, never the store: a nested save of several accounts in one
     * outer transaction keeps no store, and none of its decoded statements, until that commits.
     * Nothing it does reaches the transaction's caller or skips its later hooks, an [Error] neither.
     */
    @Suppress("LongParameterList") // The transaction, the store's identity, the number, the candidate, the check.
    internal fun publishAfterCommit(
        transaction: TransactionCallbacks,
        accountId: String,
        account: Account,
        person: Id,
        device: Id?,
        number: Long,
        candidate: GiverState,
        committedNumber: () -> Long?,
    ) {
        transaction.afterCommit {
            contained { publish(accountId, account, person, device, number, candidate, committedNumber) }
        }
    }

    /**
     * Keeps [candidate] as the entry of [accountId] at [number] where [committedNumber], read now
     * that its transaction committed, is still [number]. Best effort: whatever goes wrong
     * declines it, and nothing it throws, an [Error] included, reaches the transaction's caller
     * or its other hooks; where counting the decline fails too, it is not counted.
     */
    @Suppress("LongParameterList")
    internal fun publish(
        accountId: String,
        account: Account,
        person: Id,
        device: Id?,
        number: Long,
        candidate: GiverState,
        committedNumber: () -> Long?,
    ) {
        val kept = contained {
            val accepted = !isClosed() && committedNumber() == number
            synchronized(lock) {
                if (!accepted || closed) {
                    declined += 1
                } else {
                    entries[accountId] = Entry(account, person, device, number, candidate, timeSource.markNow())
                    published += 1
                }
            }
        }
        if (!kept) contained { synchronized(lock) { declined += 1 } }
    }

    private fun isClosed(): Boolean = synchronized(lock) { closed }

    /** The account [accountId] is removed: its entry goes at once, also where the removal is undone after. */
    fun drop(accountId: String) {
        synchronized(lock) {
            if (entries.remove(accountId) != null) dropped += 1
        }
    }

    /** Drops each entry nobody took or published for [idle]. */
    fun sweep() {
        synchronized(lock) {
            val iterator = entries.values.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().used.elapsedNow() >= idle) {
                    iterator.remove()
                    dropped += 1
                }
            }
        }
    }

    /** Sweeps every [every] in [scope], the vault's, while it lives: also where no session runs. */
    fun expireIn(
        scope: CoroutineScope,
        every: Duration = SWEEP_EVERY,
    ): Job = scope.launch {
        while (isActive) {
            delay(every)
            sweep()
        }
    }

    /** The vault is locked: every entry goes, and no lookup or publication finds or keeps one after. */
    fun close() {
        synchronized(lock) {
            closed = true
            dropped += entries.size
            entries.clear()
        }
    }

    companion object {
        /** An entry nobody took for this long goes ([sweep]). */
        val IDLE: Duration = 20.minutes

        /** How often the vault's task sweeps ([expireIn]). */
        val SWEEP_EVERY: Duration = 1.minutes
    }
}

/**
 * Runs [block] and tells whether it ended normally: whatever it throws, an [Error] included,
 * stops here. For what runs after a commit: a cache that is not filled costs a load, while a
 * throwable that escaped would reach the caller of a committed transaction and skip its later hooks.
 */
@Suppress("TooGenericExceptionCaught")
private inline fun contained(block: () -> Unit): Boolean = try {
    block()
    true
} catch (_: Throwable) {
    false
}

/**
 * What [NativeStatementSnapshots] did: lookups that found an entry ([hits]) and those that did not
 * ([misses]), publications kept ([published]) and declined ([declined]), entries dropped
 * ([dropped]), and the entries [held] now.
 */
data class NativeSnapshotCounts(
    val hits: Long,
    val misses: Long,
    val published: Long,
    val declined: Long,
    val dropped: Long,
    val held: Int,
)

/**
 * The snapshots a store of one transaction takes its statements from, and [transaction], the
 * callbacks of the transaction the store lives in: what it loads is published once that commits.
 * Made for one store and dropped with it.
 */
class NativeSnapshotUse internal constructor(
    internal val snapshots: NativeStatementSnapshots,
    internal val transaction: TransactionCallbacks,
)

/** [this] for a store that lives in [transaction] ([NativeSnapshotUse]). */
fun NativeStatementSnapshots.within(transaction: TransactionCallbacks): NativeSnapshotUse =
    NativeSnapshotUse(this, transaction)

/**
 * `true` where [taken] and [fresh] are the same statements by every field, in the same order, and
 * by what the rules and the consumers work out of them: the rows of the ends, the account's state,
 * its keys, the ids it lacks, the active and the stopped devices, and the removals by signer, by
 * device and by person. Compares values in order, not references and not only as maps: a map
 * compared as a map would take the same statements in another order, which a consumer that reads
 * them in turn sees (`AccountState` has no `equals` of its own).
 */
internal fun sameSnapshot(
    taken: GiverState,
    fresh: GiverState,
): Boolean = answersOf(taken) == answersOf(fresh)

/**
 * What [sameSnapshot] compares of [giver], each map as its entries in order: every lazy a store's
 * consumers read is worked out.
 */
private fun answersOf(giver: GiverState): List<Any?> {
    val statements = giver.statements
    val state = giver.state
    val keys = giver.keys
    val persons = (statements.statements.values.map { it.by } + state.people.keys).distinct().sorted()
    val devices = state.devices.keys.sorted()
    return listOf(
        statements.account,
        statements.person,
        statements.device,
        statements.statements.entries.map { it.key to it.value },
        statements.keptBeside.entries.map { it.key to it.value },
        statements.foundVoid.toList(),
        giver.statementRows.entries.map { it.key to it.value },
        state.counting,
        state.people,
        state.devices,
        state.access,
        state.created,
        state.deleted,
        state.collections,
        state.revoked,
        state.purged,
        state.minimumVersion,
        state.belowMinimum,
        keys.after,
        keys.sealedTo,
        keys.closed,
        keys.held,
        keys.privatePart,
        giver.namedNotHeld.entries.map { it.key to it.value },
        giver.activeByPerson.entries.map { it.key to it.value },
        giver.notActive,
        giver.notActiveByPerson.entries.map { it.key to it.value },
        giver.removalsOf(persons.toSet()).entries.map { it.key to it.value },
        devices.map { giver.removalsNaming(it) },
        persons.map { giver.personRemovesOf(it) },
    )
}
