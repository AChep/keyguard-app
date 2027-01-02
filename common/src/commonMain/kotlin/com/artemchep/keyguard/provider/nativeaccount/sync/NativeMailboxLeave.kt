package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemMade
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RelayNames
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.give.LeftItem
import com.artemchep.keyguard.feature.nativeaccount.give.MailboxBudget
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectBytes
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.WaitingStatement
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.give.isMailboxActiveReceiver
import com.artemchep.keyguard.feature.nativeaccount.give.leaveItems
import com.artemchep.keyguard.feature.nativeaccount.give.letterItems
import com.artemchep.keyguard.feature.nativeaccount.give.owedByEnds
import com.artemchep.keyguard.feature.nativeaccount.give.owedNotActive
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueAdded
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueGate
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueuePriority
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueYield
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueYielded
import com.artemchep.keyguard.provider.keyguard.transport.relayQueueEntryOf
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.link.linkableToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.store.leaveActiveReceivers
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The rows of one active receiver one leave reads at most (the app's choice): the rest wait for the next. */
const val NATIVE_LEAVE_ROWS: Int = 512

/**
 * The devices that are not active one turn leaves to at most (the app's choice): the rest wait
 * for the next turns, which start where this one stopped ([notActiveBatch]).
 */
const val NATIVE_LEAVE_NOT_ACTIVE: Int = 32

/**
 * Of the [NATIVE_LEAVE_NOT_ACTIVE] devices that are not active one turn leaves to, how many at
 * least are of those whose rows hold no removal, where so many are due (the app's choice): a
 * quarter. The removals go first, but cannot hold the others back for good.
 */
const val NATIVE_LEAVE_NOT_ACTIVE_OTHERS: Int = NATIVE_LEAVE_NOT_ACTIVE / 4

/** The rows kept for one receiver at most (the app's choice): past it, the oldest go. */
const val NATIVE_OUTBOX_ROWS_LIMIT: Int = 4_096

/** How long a row is kept, in milliseconds (the app's choice): 30 days. */
const val NATIVE_OUTBOX_MAX_AGE_MS: Long = 30L * 24 * 60 * 60 * 1_000

/** The entries a device that showed its ends in an item gets rows for at most, at once (the app's choice). */
const val NATIVE_OWED_ENTRIES: Int = 512

/** The statements a device that showed its ends in an item gets rows for at most, at once (the app's choice). */
const val NATIVE_OWED_STATEMENTS: Int = 512

/**
 * How long a letter left to a device that is not active answers what it held, in milliseconds
 * (the app's choice): a day. A letter that holds nothing more does not go before it ends.
 */
const val NATIVE_LETTER_AGAIN_MS: Long = 24L * 60 * 60 * 1_000

/**
 * How often a device this one leaves things for is told its ends, changed or not, in
 * milliseconds: a day, after a fetch round, while no session with it is open (the app's choice).
 */
const val NATIVE_ENDS_TOLD_EVERY_MS: Long = 24L * 60 * 60 * 1_000

/** The shortest pause a relay's `Retry-After` gives a receiver, in milliseconds (the app's choice): a minute. */
const val NATIVE_RETRY_AFTER_FLOOR_MS: Long = 60_000L

private const val MILLIS_PER_SECOND = 1_000L

/**
 * The back-off of a receiver after a leave failed: [delayMs], the pause that doubles, and how
 * long it [waitMs] this time.
 */
internal class LeaveBackOff(
    val delayMs: Long,
    val waitMs: Long,
)

/**
 * The back-off after a leave failed: [retryMs] first, then the [previousMs] pause doubled up to
 * [retryMaxMs]. Where the relay said when ([retryAfterSeconds]), it waits that long instead,
 * held to at least [NATIVE_RETRY_AFTER_FLOOR_MS] and at most [retryMaxMs]: never sooner than
 * the relay asked, up to the ceiling. A relay's `0` does not turn the back-off off, and a large
 * value does not overflow.
 */
internal fun leaveBackOff(
    previousMs: Long?,
    retryAfterSeconds: Long?,
    retryMs: Long,
    retryMaxMs: Long,
): LeaveBackOff {
    val delay = previousMs?.let { minOf(it.coerceAtMost(retryMaxMs) * 2, retryMaxMs) } ?: retryMs
    val said = retryAfterSeconds?.let { seconds ->
        val ms = if (seconds > Long.MAX_VALUE / MILLIS_PER_SECOND) {
            Long.MAX_VALUE
        } else {
            seconds.coerceAtLeast(0L) * MILLIS_PER_SECOND
        }
        ms.coerceAtLeast(NATIVE_RETRY_AFTER_FLOOR_MS).coerceAtMost(retryMaxMs)
    }
    return LeaveBackOff(delay, said ?: delay)
}

/**
 * Where the last turns of an account stopped among the devices that are not active: the last one
 * tried of those whose rows hold a removal, [removals], and of the others, [others].
 */
internal data class NotActiveCursor(
    val removals: Id? = null,
    val others: Id? = null,
) {
    override fun toString(): String = "NotActiveCursor"
}

/**
 * The devices that are not active one turn leaves to, in that order, of those due that wait for
 * nothing: of [withRemovals], whose rows hold a removal, at most [size] less what [share] keeps
 * for [others], the rest; then of [others], to fill the batch. So the removals go first, and
 * however many of them are due each turn, at least [share] of the others go too where so many are
 * due. Each group is sorted by id, and goes from the first after its own [cursor], the last one a
 * turn tried of it, round to the first: each one due is tried within as many turns as it takes its
 * group's batches to reach it, whatever happened to those before it. No group is sorted here.
 */
internal fun notActiveBatch(
    withRemovals: List<Id>,
    others: List<Id>,
    cursor: NotActiveCursor,
    size: Int = NATIVE_LEAVE_NOT_ACTIVE,
    share: Int = NATIVE_LEAVE_NOT_ACTIVE_OTHERS,
): List<Id> {
    val removals = rotated(withRemovals, cursor.removals, size - minOf(share, others.size))
    return removals + rotated(others, cursor.others, size - removals.size)
}

/** At most [count] of [sorted], a list by id, from the first after [cursor], round to the first. */
private fun rotated(
    sorted: List<Id>,
    cursor: Id?,
    count: Int,
): List<Id> {
    if (count <= 0 || sorted.isEmpty()) return emptyList()
    val from = cursor
        ?.let { sorted.binarySearch(it) }
        ?.let { found -> if (found >= 0) found + 1 else -found - 1 }
        ?: 0
    return List(minOf(count, sorted.size)) { sorted[(from + it) % sorted.size] }
}

/**
 * The giving side of the mailbox: what this device leaves on the relay for the devices of an
 * account that are not online, made from `nativeOutbox` when it is left.
 *
 * [run] is one loop for each account, alive with its link; every leave of the account runs in
 * it, also one a sync of one account asks for ([leaveDue]). A turn reads the account once, in
 * one transaction: the statements' state with its number, the devices left to, and the
 * receivers with rows ([Snapshot]). It is never a store, which lives for one transaction; each
 * later transaction of the turn checks that the account's token is there, with its relay storage
 * on, and its state's number is the same, and where it is not, the turn stops and the next reads
 * it again. Consecutive turns keep the statements' state while the number stays the same.
 *
 * A turn tries the active receivers with rows, then the active ones due to be told ends alone,
 * then at most [NATIVE_LEAVE_NOT_ACTIVE] of the devices that are not active, those whose rows
 * hold a removal first but at least [NATIVE_LEAVE_NOT_ACTIVE_OTHERS] of the others where so many
 * are due, each group starting after the last one a turn tried of it ([notActiveBatch]). Where a
 * session with a receiver is open, the session hands its rows; otherwise, once it waited
 * [graceMs] without one, a leave of up to [NATIVE_LEAVE_ROWS] of its rows:
 *
 * 1. under the lock, the module makes the items (`give.leaveItems`, or `give.letterItems` for a
 *    device that is not active) from the turn's state, and what sealing needs is read;
 * 2. outside it, each is signed and sealed (`codec.MailboxItems.make`), and the slot worked out;
 * 3. under the lock again, before each add, and again right before it goes where it waited for
 *    the relay's budget (`transport.RelayQueueGate`): the state's number is the same, so this
 *    device is active and a device that is not active is still one; relay storage is still on;
 *    an active receiver is still one of those of its person left to, by when each was met as
 *    recorded now, and no session with it opened since; else what was made is dropped, or left
 *    to the session, and the next turn starts over;
 * 4. outside it, the item is added to the slot, and the rows of its ids go.
 *
 * - **Active work first.** Work for the devices that are not active waits for the relay's
 *   budget behind active work (`transport.RelayQueuePriority.Background`). An active device that
 *   becomes due meanwhile, with rows or a fetch's notice, does not wait behind it: the turn ends
 *   before its next device that is not active, and a leave that waits for the budget then gives
 *   way (`transport.RelayQueueYield`); the next turn serves the active one first.
 * - **A removal stops a leave** as it stops a session's writer: the adds go in a job of their
 *   own, which the transaction that takes a removal of the receiver, or of this device, cancels
 *   ([NativeKeptPeersListener]); the operation that took it waits for it to end
 *   ([NativeSessions.takingRemovals]). In a shareable account the transaction that takes any
 *   statement cancels it, whoever it is for ([NativeKeptPeersListener.statementTaken]). The
 *   loop's listener goes only once every job it started ended.
 * - **A device that is not active** is left a letter once its rows hold anything it may be
 *   handed: one item of what it may still be given (`give.letterItems`, from the giver state's
 *   indexes), only its removals, the host's first, each that fits.
 *   Its slot is only added to: nothing of it is listed or deleted, so a removal the device did
 *   not read stays there. A letter whose statements were all in the last one it was left, within
 *   [NATIVE_LETTER_AGAIN_MS], waits, its rows kept, until that time is over ([Outcome.Later]);
 *   one with anything new goes at once. Its rows go, and its statements are recorded
 *   (`nativePeer.letter`), once it is in the slot.
 * - **A failure keeps the rows**: a full slot, a relay's "too large", any error. The receiver is
 *   tried again after [retryMs], doubling to [retryMaxMs], sooner where the relay says when
 *   ([leaveBackOff]). A relay that refuses as a whole, full, busy or over this address's
 *   allowance, stops the turn: nothing more goes to it before its own back-off, which doubles as
 *   a receiver's. An add that failed after its bytes may have gone, its answer lost or late, is
 *   looked for in the slot once: where its entry is there, it was left; where the relay refuses
 *   that listing as a whole, the turn stops as at an add's refusal. A relay without queue slots
 *   is left nothing on that connection; rows still age.
 * - **Ends.** The first item of a leave carries this device's ends toward the receiver, and the
 *   digest told is recorded. An item of ends alone goes to an active device with no session:
 *   where the digest differs from the one last told and its last fetch took something out of
 *   this device's slot, or a day after it was last told, once a fetch round ended
 *   ([roundEnded]), changed or not. A leave whose items turn out to hold nothing but ends goes
 *   by the same rule. A fetch's notice is consumed only by a leave made after it.
 * - **What a device showed in an item** ([shown]): the rows of what it holds go, and rows are
 *   written for what it lacks and may be left (`give.owedByEnds`); a statement's row goes only
 *   where its ends show it held. Toward an active device the statements go a page at a time,
 *   from where the last page stopped (`give.RepairPlace`, kept in `nativePeer`), the next once
 *   the last one's rows are gone; a cycle holds each place once, and starts again where the
 *   ends change or [NATIVE_REPAIR_AGAIN_MS] after it ended; of a device that is not active, only
 *   what its ends name counts as held ([owedAgain]).
 * - **Asks for statements**: an active device an
 *   id is due to be asked of ([NativeStatementAsks]) is due an item by that alone, which may hold
 *   asks and ends only. A leave's first item holds at most `give.STATEMENT_ASKS_LIMIT` of them;
 *   they are recorded as asked of that device once the relay took the item. The asks in an item
 *   an active device left are answered with rows of the statements asked for ([shown]); those of
 *   a device that is not active are not.
 * - **Rows go** after [NATIVE_OUTBOX_MAX_AGE_MS], and past [NATIVE_OUTBOX_ROWS_LIMIT] for one
 *   receiver, the oldest first.
 * - **A sync** ([leaveDue]) is done only once a turn after its last request found nothing more.
 *
 * Nothing of a slot, a ticket, a key, an item or an id is logged or put in a message. The
 * secrets are read under the lock as the token keeps them, made into bytes outside it, and
 * wiped on every way out.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass") // What leaving needs, and each step of a leave.
class NativeMailboxLeave(
    private val db: VaultDatabaseManager,
    private val primitives: Primitives,
    private val sessions: NativeSessions,
    private val clock: Clock,
    /** Names an item's entry on the relay, as the relay does: SHA-256. */
    private val sha256: (ByteArray) -> ByteArray,
    private val graceMs: Long = NATIVE_LEAVE_GRACE_MS,
    private val retryMs: Long = NATIVE_LEAVE_RETRY_MS,
    private val retryMaxMs: Long = NATIVE_LEAVE_RETRY_MAX_MS,
) : NativeItemEndsListener {
    companion object {
        private const val TAG = "NativeLeave"

        /** How long a receiver waits with no session before it is left anything, by default. */
        const val NATIVE_LEAVE_GRACE_MS: Long = 5_000L

        /** The first pause after a leave failed, by default: 5 minutes. */
        const val NATIVE_LEAVE_RETRY_MS: Long = 300_000L

        /** The longest pause after leaves that failed, by default: an hour. */
        const val NATIVE_LEAVE_RETRY_MAX_MS: Long = 3_600_000L

        /** A loop with nothing due looks at its rows' age this often at least. */
        private const val AGE_LOOK_MS: Long = 3_600_000L
    }

    private val mailboxItems = MailboxItems(primitives)

    private val statementCodec = Statements(primitives)

    private val lock = SynchronizedObject()

    /**
     * The givers whose items a fetch took, by account, each with the number of the notice: each
     * is told this device's ends. A leave consumes only the notice it was made after. Under [lock].
     */
    private val took = HashMap<Pair<String, Id>, Long>()

    /** The number of the last notice of [took]. Under [lock]. */
    private var tookCount = 0L

    /** When the last fetch round of each account ended, in milliseconds. Under [lock]. */
    private val roundsAt = HashMap<String, Long>()

    /**
     * Where each account's last turns stopped among the devices that are not active: the next
     * turn starts after it ([notActiveBatch]). Kept past a loop, for as long as this object.
     * Under [lock].
     */
    private val cursors = HashMap<String, NotActiveCursor>()

    /** Each loop registers before its first turn, which reads even notices recorded before registration. */
    private val loops = MutableStateFlow<Map<String, Loop>>(emptyMap())
    private val limited = MutableStateFlow<Set<String>>(emptySet())

    internal val limitedAccounts: StateFlow<Set<String>> get() = limited

    /** Observe an existing loop only. A new relay or a released link retires its refusals. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun sizeBlocks(accountId: String): Flow<Map<Id, NativeMailboxBlock>> = loops
        .map { it[accountId] }
        .distinctUntilChanged()
        .flatMapLatest { it?.sizeBlocks() ?: flowOf(emptyMap()) }
        .buffer(0)
        .distinctUntilChanged()

    /** TEST ONLY: called between the making of a leave's items and the check of its state. */
    internal var beforeCheck: (suspend (accountId: String, receiver: Id) -> Unit)? = null

    /** TEST ONLY: called in the job of a leave's adds, before the check of each. */
    internal var beforeAddCheck: (suspend (accountId: String, receiver: Id) -> Unit)? = null

    /**
     * TEST ONLY: what the items the module made for a leave, or a letter, become before they
     * are sealed: a test changes them.
     */
    internal var itemsOf: ((List<LeftItem>) -> List<LeftItem>)? = null

    /**
     * TEST ONLY: called in an account's loop once it answered a batch of [asks] ([leaveDue]),
     * after its forced turns and their adds.
     */
    internal var afterAsks: ((accountId: String, asks: Int) -> Unit)? = null

    private val droppedSink = MutableStateFlow(0)

    /** The leaves whose items were made and dropped, because the state moved on meanwhile. */
    val dropped: StateFlow<Int> get() = droppedSink

    private val leftSink = MutableStateFlow(0)

    /** The items added to a slot so far. */
    val left: StateFlow<Int> get() = leftSink

    private val turnsSink = MutableStateFlow(0)

    /** The turns begun so far, of every account. */
    val turns: StateFlow<Int> get() = turnsSink

    // ------------------------------------------------------------------------ what a device showed

    /**
     * What [giver] showed it holds in the newest item this device took of it in a round, once
     * that round read the giver's slot, inside a transaction: the rows of what it holds go, and
     * rows are written for what it lacks and may be left, at most [NATIVE_OWED_ENTRIES] entries
     * and [NATIVE_OWED_STATEMENTS] statements (`give.owedByEnds`). That is how what the relay
     * lost is left again: to a device that is not active, in its next letter, by what its ends
     * name and the rows of them that are this device's ([owedAgain]). The next turn tells it this
     * device's ends, where they changed. Of the receivers, only the giver is looked at: as one
     * that is not active, or one of the active devices of its person left items
     * (`give.isMailboxActiveReceiver`).
     *
     * Toward an active giver, a statement's row goes only where its ends show it holds the
     * statement ([Shows]), never because it is not owed now. Its statements owed go a page at a
     * time (`give.RepairPlace`), from where the last page stopped, kept in `nativePeer`: a new
     * page only once no row of a statement toward it is left, so pages do not pile up. A cycle
     * starts where the statement rows of its ends change, and again [NATIVE_REPAIR_AGAIN_MS]
     * after it held every place of the rest ([NativePeers.page]).
     *
     * The statements an active giver's items asked for, [asks], are answered first, before the
     * page: a row of each this device holds and may hand it, where its answers today allow
     * ([NativeSessions.answerStatements]); a row there already stays. While those rows wait no
     * page is made. A device that is not active is answered nothing. The rows of the statements
     * of an active giver's ends are kept as its latest ([NativeStatementAsks.shown]): whom this
     * device asks for what by mailbox.
     */
    // No account, this device not active, no receiver, or no ends; and the asks and the page.
    @Suppress("ReturnCount", "LongMethod", "CyclomaticComplexMethod")
    override fun shown(
        database: Database,
        accountId: String,
        giver: Id,
        ends: Ends,
        asks: List<Id>,
        transaction: TransactionCallbacks,
    ) {
        synchronized(lock) {
            tookCount += 1
            took[accountId to giver] = tookCount
        }
        loops.value[accountId]?.wake()
        val token = linkableToken(database, accountId)?.takeIf { it.relayStorage } ?: return
        val store = NativeAccountStore(database, token, primitives, shared = sessions.snapshots?.within(transaction))
        val giverState = store.giverState()
        // What an active giver shows decides whom this device asks for what, also below the minimum.
        if (!ends.isEmpty && giverState.state.isActive(giver)) {
            sessions.statementAsks.shown(accountId, giver, ends.statements, giverState.statementRows)
        }
        // A device that stopped leaves nothing. A build below the account's minimum version is
        // owed nothing to leave (`give.owedByEnds`), and answers no ask: its rows stay as they
        // are, for the build it is updated to.
        if (!giverState.state.isActive(store.device) || giverState.state.belowMinimum) return
        val peers = NativePeers(database, accountId)
        val now = clock.now().toEpochMilliseconds()
        val notActive = giverState.isNotActive(giver)
        if (!notActive && !isMailboxActiveReceiver(giverState, giver, { peers.mailboxRank(it, now) }, now)) return
        val outbox = NativeOutbox(database, accountId)
        val person = peers.person(giver)
        if (notActive) {
            // Its asks are not answered: it is left its letter, by what it showed.
            owedAgain(outbox, giverState, giver, person, ends, now)
            return
        }
        answered(database, store, giverState, outbox, giver, asks, now)
        if (ends.isEmpty) return
        val rows = outbox.rows(giver)
        val shows = Shows(giverState, ends)
        val held = rows.statements.filter(shows::statement)
        // A page of statements goes only once the last one's rows are all gone.
        val waits = rows.statements.size > held.size
        val cycle = Ends.of(ends.statements, emptyMap()).digest(primitives)
        val repair = if (waits) null else peers.page(giver, cycle, now)
        val owed = owedByEnds(
            store,
            giver,
            ends,
            NATIVE_OWED_ENTRIES,
            if (waits) 0 else NATIVE_OWED_STATEMENTS,
            person,
            giverState = giverState,
            place = repair?.place,
        )
        val entries = owed.entries.toHashSet()
        val gone = NativeOutboxIds(
            statements = held,
            // Past a limit, what it lacks is not all known: no row of an entry goes.
            entries = if (owed.more) emptyList() else rows.entries.filter { it !in entries },
        )
        outbox.remove(giver, gone)
        outbox.add(giver, NativeOutboxIds(owed.statements, owed.entries), now)
        if (repair != null) owed.place?.let { peers.recordPage(giver, repair, it, cycle, now) }
    }

    /**
     * [giver], an active device, asked for [asks]: a row toward it, at [now], of each statement this
     * device holds and may hand it, after the grants that go before that statement
     * (`give.PeerView.answerOf`), where its answers today allow ([NativeSessions.answerStatements]).
     * A row already waiting covers the ask at no extra cost.
     */
    @Suppress("LongParameterList") // The transaction, the store, its state, the rows, the asker, its asks, when.
    private fun answered(
        database: Database,
        store: NativeAccountStore,
        giverState: GiverState,
        outbox: NativeOutbox,
        giver: Id,
        asks: List<Id>,
        now: Long,
    ) {
        if (asks.isEmpty()) return
        val view = PeerView(giverState, giver)
        val answer = asks.flatMap(view::answerOf).distinct()
        if (answer.isEmpty()) return
        val waiting = outbox.rows(giver).statements.toHashSet()
        val given = sessions.answerStatements(database, store, giver, answer, waiting, clock.now())
        outbox.add(giver, NativeOutboxIds(statements = given), now)
    }

    /**
     * What [ends], which a device showed, show it holds: every statement and
     * entry they name, and every statement of a person whose row in them is this device's, its
     * count and digest too. Nothing else: equal tips alone do not show what lies behind them, and
     * a statement not owed now may still be lacking.
     */
    private class Shows(
        giverState: GiverState,
        ends: Ends,
    ) {
        /** The ids [ends] name: their statements' tips and their chains' ends. */
        val named: Set<Id> = HashSet<Id>().apply {
            ends.statements.values.forEach { addAll(it.tips) }
            ends.chains.values.forEach { addAll(it) }
        }

        private val mine = giverState.statementRows

        /** The persons whose row in [ends] is this device's. */
        private val same: Set<Id> = ends.statements.filter { (by, row) -> mine[by] == row }.keys

        private val statements = giverState.statements.statements

        /** The statement [id] is shown held. */
        fun statement(id: Id): Boolean = id in named || statements[id]?.by in same
    }

    /**
     * [giver], a device that is not active, showed [ends]: it holds what they name, and every
     * statement of a person whose row of them is this device's, its count and digest with it; it
     * may lack all else it may be given (`give.owedNotActive`). Its rows of those ids go, and rows
     * are written at [now] for the rest, at most [NATIVE_OWED_STATEMENTS]: the next leave leaves
     * it a letter of them. Ends with nothing, as an item without them, show nothing. Equal tips of
     * a person alone do not show it holds that person's removal of it: a device may hold a later
     * statement without an earlier one. `give.owedByEnds`, which owes a person's whole list where
     * the rows differ, is not asked: such a device is owed only its removals.
     */
    @Suppress("LongParameterList") // The rows, the state, the giver, its person, its ends and the time.
    private fun owedAgain(
        outbox: NativeOutbox,
        giverState: GiverState,
        giver: Id,
        person: Id?,
        ends: Ends,
        now: Long,
    ) {
        // Of a person whose row is this device's, count and digest too, it holds what this device holds.
        val shows = Shows(giverState, ends)
        if (!ends.isEmpty) {
            val rows = outbox.rows(giver)
            val held = NativeOutboxIds(
                statements = rows.statements.filter(shows::statement),
                entries = rows.entries.filter { it in shows.named },
            )
            outbox.remove(giver, held)
        }
        val owed = owedNotActive(giverState, giver, person).filterNot(shows::statement)
        outbox.add(giver, NativeOutboxIds(statements = owed.take(NATIVE_OWED_STATEMENTS)), now)
    }

    /**
     * A round of fetching of the account [accountId] ended: a device told its ends a day ago or
     * more is due to be told them again, changed or not.
     */
    fun roundEnded(accountId: String) {
        synchronized(lock) { roundsAt[accountId] = clock.now().toEpochMilliseconds() }
        loops.value[accountId]?.wake()
    }

    // ------------------------------------------------------------------------ the loop

    /**
     * Leaves what is due of the account [accountId] on [queue], by the connection in [state]
     * (its ticket and the relay's limits), until cancelled. Turns run one at a time, at once
     * where the state of the account changed, an item was taken, a round ended, a session started
     * or ended, the connection changed, or a sync of one account asked ([leaveDue]). Its listener
     * of removals goes only once every write it started has ended.
     */
    suspend fun run(
        accountId: String,
        state: StateFlow<RelayHoldState>,
        queue: RelayMailboxQueue,
    ): Nothing {
        val loop = Loop(accountId, state, queue)
        val stopListening = sessions.addKeptListener(loop)
        try {
            coroutineScope {
                loops.update { it + (accountId to loop) }
                try {
                    launch { sessions.stateChanges(accountId).collect { loop.wake() } }
                    // A session that ends leaves the rest to the mailbox.
                    launch { sessions.runningPeers(accountId).collect { loop.wake() } }
                    launch { state.collect { loop.wake() } }
                    turns(loop)
                } finally {
                    loops.update { if (it[accountId] === loop) it - accountId else it }
                    loop.end()
                    if (accountId !in loops.value) limited.update { it - accountId }
                }
            }
        } finally {
            // Only here: the scope above returned once every job of it, each add among them, ended.
            stopListening()
        }
    }

    /** The turns of [loop], one at a time, each once something woke it or its wait is over. */
    private suspend fun turns(loop: Loop): Nothing {
        while (true) {
            val seen = loop.wakes.value
            val asked = loop.asks.getAndUpdate { emptyList() }
            if (asked.isNotEmpty()) {
                val done = forcedTurns(loop, asked)
                asked.forEach { it.complete(done) }
                afterAsks?.invoke(loop.accountId, asked.size)
                continue
            }
            val next = turnOrRetry(loop, force = false).nextMs
            withTimeoutOrNull(next) { loop.wakes.first { it != seen } }
        }
    }

    /**
     * Leaves what is due of the account [accountId] now, without the grace, turn after turn
     * until nothing more is due now: a sync of one account, before it lets its link go. The turns
     * run in the account's loop, which holds the listener of removals, once its connection is open
     * or failed. Returns `true` where nothing that was due was left undone: `false` where a leave
     * failed, a receiver or the relay waits out a back-off, the relay keeps no queue slots, there
     * is no connection, or the loop ended first. The caller bounds it; once it stops waiting, the
     * loop stops forcing turns.
     */
    suspend fun leaveDue(accountId: String): Boolean {
        val loop = loops.map { it[accountId] }.filterNotNull().first()
        loop.state.first { state ->
            state is RelayHoldState.Open || (state as? RelayHoldState.Disconnected)?.error != null
        }
        val ask = CompletableDeferred<Boolean>()
        loop.asks.update { it + ask }
        loop.wake()
        // A loop that ended meanwhile answers no more.
        if (loop.ended) ask.complete(false)
        return try {
            ask.await()
        } finally {
            ask.cancel()
        }
    }

    /**
     * Forced turns of [loop] while one of [asked] waits, until a turn leaves nothing more now;
     * `true` where all was left. A turn that sent anything is followed by one more, which finds
     * what became due meanwhile, as a row written while its last add went: only a turn that sent
     * nothing, or found something it could not leave, ends them. No turn runs once none of
     * [asked] waits, the first one included: its callers may have stopped before the loop took them.
     */
    private suspend fun forcedTurns(
        loop: Loop,
        asked: List<CompletableDeferred<Boolean>>,
    ): Boolean {
        while (asked.any { it.isActive }) {
            val turned = turnOrRetry(loop, force = true)
            if (!turned.again && (turned.undone || !turned.sent)) return !turned.undone
        }
        return false
    }

    /**
     * A turn; where it failed as a whole, the next one after [retryMs]. The turn's state is kept
     * for the next only where that one follows at once ([Turned.again]).
     */
    private suspend fun turnOrRetry(
        loop: Loop,
        force: Boolean,
    ): Turned {
        val turned = try {
            turn(loop, force)
        } catch (e: CancellationException) {
            loop.snapshot = null
            throw e
        } catch (_: Exception) {
            // Nothing of the failure is logged: it may name a slot.
            Turned(retryMs, again = false, undone = true)
        }
        if (!turned.again) loop.snapshot = null
        return turned
    }

    /**
     * One loop's state: its connection, its back-offs and the leave under way. All but
     * [Loop.kept] of its loop; the waits of its receivers also of a turn's watch of the active
     * devices ([watchActive]), under [waits].
     */
    private inner class Loop(
        val accountId: String,
        val state: StateFlow<RelayHoldState>,
        val queue: RelayMailboxQueue,
    ) : NativeKeptPeersListener {
        val wakes = MutableStateFlow(0L)

        /** The forced turns asked for ([leaveDue]) and not answered yet. */
        val asks = MutableStateFlow<List<CompletableDeferred<Boolean>>>(emptyList())

        /** The loop ended: it answers no more asks. */
        @Volatile
        var ended = false

        /** Guards [since], [retries] and [putOff]. */
        private val waits = SynchronizedObject()

        /** Since when each receiver was due with no session. Under [waits]. */
        private val since = HashMap<Id, TimeMark>()

        /** The back-off of each receiver a leave failed for. Under [waits]. */
        private val retries = HashMap<Id, Retry>()

        /** Of each receiver whose letter its last one answers ([Outcome.Later]), until when. Under [waits]. */
        private val putOff = HashMap<Id, PutOff>()

        /** The back-off of the relay as a whole, after it refused as a whole: no request goes before it ends. */
        var relayRetry: Retry? = null

        /** The last turn's state of the account, while the next follows at once: it reuses it where it is current. */
        var snapshot: Snapshot? = null

        /**
         * The connection on which the relay answered that it keeps no queue slots: nothing more is
         * left on it. A new connection, whose welcome offers the kind, is tried again.
         */
        var unsupportedOn: RelayHoldState.Open? = null
        var connection: On? = null
        private val blocked = MutableStateFlow<Map<Id, SizeRefusal>>(emptyMap())

        // A control message (ends or asks alone) may hit the very same limit. It
        // says nothing about this receiver's queued changes, even if some arrive later.
        fun sizeBlocks(): Flow<Map<Id, NativeMailboxBlock>> =
            combine(blocked, state, sessions.runningPeers(accountId)) { refusals, current, live ->
                buildMap {
                    refusals.forEach { (receiver, refusal) ->
                        if (refusal.open === current && receiver !in live && !refusal.work.rows.isEmpty) {
                            put(receiver, refusal.work)
                        }
                    }
                }
            }

        fun block(
            receiver: Id,
            open: RelayHoldState.Open,
            work: NativeMailboxBlock,
        ) {
            blocked.update { it + (receiver to SizeRefusal(open, work)) }
            limited.update { it + accountId }
        }

        fun connected(
            on: On,
            snapshot: Snapshot,
        ) {
            blocked.update { blocks ->
                blocks.filterValues {
                    it.open === on.open && it.work.local == snapshot.me && it.work.stateNumber == snapshot.stateNumber
                }
            }
            connection = on
            if (blocked.value.isEmpty()) limited.update { it - accountId }
        }

        fun clearBlocks() {
            blocked.value = emptyMap()
            limited.update { it - accountId }
        }

        /** The writes of the leave under way. */
        @Volatile
        var writing: Writing? = null

        fun wake() {
            wakes.update { it + 1 }
        }

        /** The loop ended: every ask not answered yet is answered `false`. */
        fun end() {
            ended = true
            asks.getAndUpdate { emptyList() }.forEach { it.complete(false) }
        }

        /**
         * Inside the transaction that took a removal: the writes of the leave under way toward a
         * device that is not active by the state now, or of this device where it is itself not
         * active now, are cancelled, and returned to be waited for.
         */
        override fun kept(
            accountId: String,
            kept: Set<Id>,
            active: Set<Id>,
        ): Job? {
            if (accountId != this.accountId) return null
            return writing?.takeIf { it.receiver !in active || it.me !in active }?.stop()
        }

        /**
         * Inside the transaction that stored a statement of a shareable account: the writes of
         * the leave under way are cancelled, whoever they are for, and returned to be waited for.
         * What was made before the statement may no longer be the receiver's; the next turn makes
         * it again from the state as it is.
         */
        override fun statementTaken(accountId: String): Job? =
            if (accountId == this.accountId) writing?.stop() else null

        /** The pause of [receiver] after a leave failed, see [leaveBackOff]. */
        fun backOff(
            receiver: Id,
            retryAfterSeconds: Long?,
        ) {
            synchronized(waits) {
                val backOff = leaveBackOff(retries[receiver]?.delayMs, retryAfterSeconds, retryMs, retryMaxMs)
                retries[receiver] = Retry(backOff.delayMs, TimeSource.Monotonic.markNow() + backOff.waitMs.milliseconds)
            }
        }

        /** The pause of the relay as a whole after it refused as a whole, see [leaveBackOff]. */
        fun backOffRelay(retryAfterSeconds: Long?) {
            val backOff = leaveBackOff(relayRetry?.delayMs, retryAfterSeconds, retryMs, retryMaxMs)
            relayRetry = Retry(backOff.delayMs, TimeSource.Monotonic.markNow() + backOff.waitMs.milliseconds)
        }

        /** How long the relay as a whole still waits, see [backOffRelay]. */
        fun relayWait(): Long = relayRetry?.let { -it.at.elapsedNow().inWholeMilliseconds }?.coerceAtLeast(0L) ?: 0L

        /** How long [receiver] still waits: its back-off, then, unless [force], its grace. */
        fun waitOf(
            receiver: Id,
            force: Boolean,
        ): Long = synchronized(waits) {
            val backOff = retries[receiver]?.let { -it.at.elapsedNow().inWholeMilliseconds } ?: 0L
            when {
                receiver in blocked.value -> AGE_LOOK_MS

                backOff > 0 -> backOff

                force -> 0L

                else -> {
                    val since = since.getOrPut(receiver) { TimeSource.Monotonic.markNow() }
                    (graceMs - since.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L)
                }
            }
        }

        /** [receiver] was left to: it waits for nothing, and its grace starts again once it is due again. */
        fun left(receiver: Id) {
            synchronized(waits) {
                since.remove(receiver)
                retries.remove(receiver)
                putOff.remove(receiver)
            }
        }

        /**
         * The letter of [receiver] is answered by its last one until [untilMs], by the clock,
         * while the account's state is the one numbered [stateNumber]: it waits for nothing else.
         * How long it waits, in milliseconds ([putOffOf]).
         */
        fun putOff(
            receiver: Id,
            untilMs: Long,
            stateNumber: Long,
        ): Long {
            synchronized(waits) {
                since.remove(receiver)
                retries.remove(receiver)
                putOff[receiver] = PutOff(untilMs, stateNumber)
            }
            return putOffOf(receiver, stateNumber)
        }

        /**
         * How long the letter of [receiver] still waits for the day its last one answers, by the
         * clock, at the account's state numbered [stateNumber]: 0 where that day is over or the
         * state moved on, as a new statement may make the letter new.
         */
        fun putOffOf(
            receiver: Id,
            stateNumber: Long,
        ): Long = synchronized(waits) {
            val at = putOff[receiver] ?: return@synchronized 0L
            val wait = at.untilMs - clock.now().toEpochMilliseconds()
            if (at.stateNumber == stateNumber && wait > 0) {
                wait
            } else {
                putOff.remove(receiver)
                0L
            }
        }

        /** A session hands [receiver] its rows: its grace starts again once none does. */
        fun bySession(receiver: Id) {
            synchronized(waits) { since.remove(receiver) }
        }

        /** Of the receivers that were due, only [due] are: the grace of the others starts again once they are. */
        fun dueAre(due: Set<Id>) {
            synchronized(waits) { since.keys.retainAll(due) }
            blocked.update { it.filterKeys(due::contains) }
            if (blocked.value.isEmpty()) limited.update { it - accountId }
        }

        override fun toString(): String = "Loop"
    }

    private class SizeRefusal(
        val open: RelayHoldState.Open,
        val work: NativeMailboxBlock,
    )

    private class Retry(
        val delayMs: Long,
        val at: TimeMark,
    )

    /** A letter put off until [untilMs], by the clock, while the account's state is numbered [stateNumber]. */
    private class PutOff(
        val untilMs: Long,
        val stateNumber: Long,
    )

    /**
     * The writes of one leave toward [receiver] by this device, [me]: a removal of either, or in
     * a shareable account any statement taken, sets [removed] and cancels [job].
     */
    private class Writing(
        val receiver: Id,
        val me: Id,
    ) {
        @Volatile
        var removed = false

        @Volatile
        var job: Job? = null

        /** Return even a job already cancelling so each removal waits for it. */
        fun stop(): Job? {
            // Set before reading the job so a writer registered later cannot start an add.
            removed = true
            return job?.also { if (!it.isCancelled) it.cancel() }
        }
    }

    // ------------------------------------------------------------------------ a turn

    /**
     * What one turn read of the account in one transaction ([readDue]), which each later
     * transaction of the turn reuses while the account's state is still the one numbered
     * [stateNumber] ([current]): never a store. It holds the giver's state of the statements
     * ([giverState]), this device ([me]), whether its build is below the account's minimum, and
     * the active devices it leaves to, [active], of each person the ones chosen by when they were
     * met then, in that order. Whether a device is one that is not active the giver's state tells
     * of that device alone (`give.GiverState.isNotActive`), and stays so while the number is the
     * same; the active ones are checked again by when each was met, which changes without the
     * number.
     */
    private class Snapshot(
        val stateNumber: Long,
        val giverState: GiverState,
        val me: Id,
        val belowMinimum: Boolean,
        val active: Set<Id>,
        val waiting: Map<Id, WaitingStatement>,
    ) {
        override fun toString(): String = "Snapshot($stateNumber)"
    }

    /**
     * What a turn may leave, by its [snapshot] (null where this device leaves nothing): the
     * active receivers with rows, [withRows], in the order chosen; the active devices due to be
     * told ends alone, [endsAlone]; and the devices that are not active with rows, by id, those
     * whose rows hold a removal, [notActiveRemovals], and the others, [notActiveOthers].
     */
    private class Due(
        val snapshot: Snapshot?,
        val withRows: List<Id> = emptyList(),
        val endsAlone: List<Id> = emptyList(),
        val notActiveRemovals: List<Id> = emptyList(),
        val notActiveOthers: List<Id> = emptyList(),
    )

    /**
     * How a turn went: wait [nextMs] at most before the next; [again] where a receiver has more
     * to leave at once; [undone] where something due was not left; [sent] where a request went to
     * the relay, or a session took over.
     */
    private class Turned(
        val nextMs: Long,
        val again: Boolean = false,
        val undone: Boolean = false,
        val sent: Boolean = false,
    )

    /** What a turn learned so far of how it goes: see [Turned]. */
    private class Tally(
        var nextMs: Long = AGE_LOOK_MS,
        var again: Boolean = false,
        var undone: Boolean = false,
        var sent: Boolean = false,
    ) {
        /** The receiver waits [waitMs] more: it was not left to. */
        fun waits(waitMs: Long) {
            nextMs = minOf(nextMs, waitMs)
            undone = true
        }

        /** The receiver has nothing due before [waitMs]: its last letter answers it ([Outcome.Later]). */
        fun later(waitMs: Long) {
            nextMs = minOf(nextMs, waitMs)
        }

        /** Something more is due at once. */
        fun more() {
            nextMs = 0L
            again = true
        }

        fun turned(): Turned = Turned(nextMs, again = again, undone = undone, sent = sent)
    }

    /** The connection a turn leaves on: its [ticket], and the connection itself, [open]. */
    private class On(
        val ticket: String,
        val open: RelayHoldState.Open,
    ) {
        private val limits = checkNotNull(open.limits.mailboxQueue)
        var budget = MailboxBudget(limits.itemBytes, limits.slotBytes)
            private set
        private var replans = 0

        private val temporary = mutableMapOf<String, Refusal>()

        private class Refusal(
            val bytes: Int,
            val count: Int,
        )

        fun validate(
            state: RelayHoldState,
            items: List<Sealed>,
            snapshot: Snapshot,
        ): Outcome? {
            if (state !== open) return Outcome.Again
            return items.firstOrNull { it.bytes.size > budget.wireLimit }
                ?.let { Outcome.Blocked(snapshot, it.ids) }
        }

        fun accepted(slot: String) {
            temporary.remove(slot)
        }

        // A proxy may attach Retry-After to a permanent limit. Still respect its delay after
        // learning the ceiling. Only immediate retries consume the replan allowance.
        fun rejected(
            slot: String,
            item: Sealed,
            delay: Long?,
            snapshot: Snapshot,
        ): Outcome {
            val bytes = item.bytes.size
            if (delay != null) {
                val previous = temporary[slot]?.takeIf { it.bytes == bytes }
                val count = (previous?.count ?: 0) + 1
                if (count <= MAX_TEMPORARY) {
                    temporary[slot] = Refusal(bytes, count)
                    return Outcome.Failed(delay)
                }
            }
            temporary.remove(slot)
            budget = MailboxBudget(limits.itemBytes, limits.slotBytes, minOf(budget.wireLimit, bytes - 1))
            return when {
                delay != null -> Outcome.Failed(delay)
                replans++ < MAX_REPLANS -> Outcome.Again
                else -> Outcome.Blocked(snapshot, item.ids)
            }
        }

        override fun toString(): String = "On"

        companion object {
            private const val MAX_REPLANS = 3
            private const val MAX_TEMPORARY = 2
        }
    }

    /**
     * One turn of [loop]: the active receivers with rows, then the active ones due to be told
     * ends alone, then at most [NATIVE_LEAVE_NOT_ACTIVE] of the devices that are not active
     * ([leaveNotActive]). The turn stops at the first leave that found the state moved on, and at
     * a relay that refused as a whole.
     */
    // No account, no connection, the relay waits; and each way a leave ends the turn.
    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    private suspend fun turn(
        loop: Loop,
        force: Boolean,
    ): Turned {
        turnsSink.update { it + 1 }
        val now = clock.now().toEpochMilliseconds()
        val previous = loop.snapshot
        val due = db.mutate(TAG) { database ->
            database.transactionWithResult { readDue(database, loop.accountId, now, previous, this) }
        }.bind()
        val snapshot = due?.snapshot ?: run {
            loop.clearBlocks()
            return Turned(AGE_LOOK_MS)
        }
        loop.snapshot = snapshot
        val notActive = due.notActiveRemovals + due.notActiveOthers
        loop.dueAre((due.withRows + due.endsAlone + notActive).toHashSet())
        // The session hands it; its end wakes the loop. A device that is not active has none.
        val active = (due.withRows.map { it to false } + due.endsAlone.map { it to true }).filter { (receiver, _) ->
            !sessions.isOpen(loop.accountId, receiver).also { open -> if (open) loop.bySession(receiver) }
        }
        val anyDue = active.isNotEmpty() || notActive.isNotEmpty()
        val open = loop.state.value as? RelayHoldState.Open
        val ticket = open?.ticket
        val limits = open?.limits?.mailboxQueue
        // A relay without queue slots, on this connection, or no connection: nothing is left; rows still age.
        if (ticket == null || limits == null || open == loop.unsupportedOn) {
            loop.clearBlocks()
            return Turned(AGE_LOOK_MS, undone = anyDue)
        }
        loop.unsupportedOn = null
        // The relay refused as a whole: no request goes to it before its back-off ends.
        val relayWait = loop.relayWait()
        if (relayWait > 0 && anyDue) return Turned(relayWait, undone = true)
        val on = loop.connection?.takeIf { it.open === open } ?: On(ticket, open)
        loop.connected(on, snapshot)
        val tally = Tally()
        for ((receiver, endsAlone) in active) {
            val wait = loop.waitOf(receiver, force)
            if (wait > 0) {
                tally.waits(wait)
                continue
            }
            val outcome = withContext(RelayQueuePriority.Active) {
                leave(loop, receiver, endsAlone, on, snapshot)
            }
            ended(loop, receiver, endsAlone, outcome, on.open, tally)?.let { return it }
        }
        return leaveNotActive(loop, due, snapshot, on, force, tally)
    }

    /**
     * The part of a turn of [loop] for the devices that are not active, due by [due]: of those
     * that wait for nothing, at most [NATIVE_LEAVE_NOT_ACTIVE] ([notActiveBatch]), each at the
     * relay budget's background priority. It ends early where an active device becomes due
     * meanwhile ([activeDueIn]): before the next of them, or as the one under way waits for the
     * budget ([watchActive]); the next turn serves the active device first, and goes on from where
     * this one stopped.
     */
    // The loop, what is due, the turn's state, the connection, the force and the turn; nothing due,
    // or active work first; a yield, or a leave that ends the turn.
    @Suppress("LongParameterList", "ReturnCount", "LoopWithTooManyJumpStatements")
    private suspend fun leaveNotActive(
        loop: Loop,
        due: Due,
        snapshot: Snapshot,
        on: On,
        force: Boolean,
        tally: Tally,
    ): Turned {
        val removals = readyOf(loop, due.notActiveRemovals, snapshot, force, tally)
        val others = readyOf(loop, due.notActiveOthers, snapshot, force, tally)
        if (removals.isEmpty() && others.isEmpty()) return tally.turned()
        val cursor = synchronized(lock) { cursors[loop.accountId] } ?: NotActiveCursor()
        val batch = notActiveBatch(removals, others, cursor)
        // The rest wait for the next turns, which start after the last one tried of each group.
        if (removals.size + others.size > batch.size) tally.more()
        val seen = loop.wakes.value
        val activeIn = activeDueIn(loop, snapshot, force)
        if (activeIn == 0L) {
            tally.more()
            return tally.turned()
        }
        val removalsDue = removals.toHashSet()
        val yielding = MutableStateFlow(false)
        return coroutineScope {
            val watching = launch { watchActive(loop, snapshot, force, seen, activeIn, yielding) }
            try {
                var turned: Turned? = null
                for (receiver in batch) {
                    if (yielding.value) {
                        tally.more()
                        break
                    }
                    val gives = RelayQueuePriority.Background + RelayQueueYield(yielding)
                    val outcome = withContext(gives) { leave(loop, receiver, false, on, snapshot) }
                    // One that gave way is tried first again.
                    if (outcome != Outcome.Yielded) {
                        tried(loop.accountId, receiver, withRemoval = receiver in removalsDue)
                    }
                    turned = ended(loop, receiver, false, outcome, on.open, tally)
                    if (turned != null) break
                }
                turned ?: tally.turned()
            } finally {
                watching.cancel()
            }
        }
    }

    /**
     * Of [group], devices that are not active, those that wait for nothing; the wait of each
     * other goes in [tally]: its back-off, or unless [force] its grace, or the day of its last
     * letter at the state of [snapshot] ([Loop.putOffOf]), which leaves nothing undone.
     */
    private fun readyOf(
        loop: Loop,
        group: List<Id>,
        snapshot: Snapshot,
        force: Boolean,
        tally: Tally,
    ): List<Id> = group.filter { receiver ->
        val later = loop.putOffOf(receiver, snapshot.stateNumber)
        val wait = if (later > 0) 0L else loop.waitOf(receiver, force)
        if (later > 0) tally.later(later)
        if (wait > 0) tally.waits(wait)
        later == 0L && wait == 0L
    }

    /** [receiver] is the last one a turn tried of its group: those whose rows hold a removal, [withRemoval]. */
    private fun tried(
        accountId: String,
        receiver: Id,
        withRemoval: Boolean,
    ) {
        synchronized(lock) {
            val at = cursors[accountId] ?: NotActiveCursor()
            cursors[accountId] = if (withRemoval) at.copy(removals = receiver) else at.copy(others = receiver)
        }
    }

    /**
     * While a turn leaves to the devices that are not active: at each wake of [loop] after
     * [seen], and once the wait of an active device with something due ends ([dueIn], as
     * [activeDueIn] gives it), whether an active device is due now; once one is, [yielding] holds,
     * and the work for the devices that are not active gives way at its next wait for the budget.
     */
    @Suppress("LongParameterList") // The loop, the turn's state and force, and where the watch starts.
    private suspend fun watchActive(
        loop: Loop,
        snapshot: Snapshot,
        force: Boolean,
        seen: Long,
        dueIn: Long?,
        yielding: MutableStateFlow<Boolean>,
    ) {
        var wake = seen
        var wait = dueIn
        while (true) {
            val last = wake
            if (wait == null) {
                loop.wakes.first { it != last }
            } else {
                withTimeoutOrNull(wait) { loop.wakes.first { it != last } }
            }
            wake = loop.wakes.value
            wait = activeDueIn(loop, snapshot, force)
            if (wait == 0L) {
                yielding.value = true
                return
            }
        }
    }

    /**
     * How long until an active device of [snapshot] is due something, in milliseconds: rows, or
     * a fetch's notice that took an item of it ([shown]). 0 where one is due now, null where none
     * has anything. A device a session hands its rows to has nothing; one that waits its back-off,
     * or unless [force] its grace, is due once that ends. One query of the rows.
     */
    private suspend fun activeDueIn(
        loop: Loop,
        snapshot: Snapshot,
        force: Boolean,
    ): Long? {
        val candidates = snapshot.active.filter { !sessions.isOpen(loop.accountId, it) }
        if (candidates.isEmpty()) return null
        val tookFrom = synchronized(lock) {
            took.keys.filter { it.first == loop.accountId }.mapTo(HashSet()) { it.second }
        }
        val withRows = db.mutate(TAG) { database ->
            database.transactionWithResult { NativeOutbox(database, loop.accountId).withRows(candidates) }
        }.bind()
        return candidates
            .filter { it in withRows || it in tookFrom }
            .minOfOrNull { loop.waitOf(it, force) }
    }

    /**
     * What the leave toward [receiver] that ended with [outcome] tells the turn: in [tally], or a
     * [Turned] where the turn stops there.
     */
    @Suppress("LongParameterList") // The loop, the receiver, its leave, how it went, the connection and the turn.
    private fun ended(
        loop: Loop,
        receiver: Id,
        endsAlone: Boolean,
        outcome: Outcome,
        open: RelayHoldState.Open,
        tally: Tally,
    ): Turned? = when (outcome) {
        Outcome.Done, Outcome.Empty -> {
            loop.left(receiver)
            loop.relayRetry = null
            if (outcome == Outcome.Done) tally.sent = true
            // Rows a leave did not read wait for the next turn, at once.
            if (!endsAlone) tally.more()
            null
        }

        is Outcome.Blocked -> {
            loop.block(receiver, open, outcome.work)
            tally.waits(AGE_LOOK_MS)
            null
        }

        // A session opened meanwhile: it hands the rest.
        Outcome.BySession -> {
            loop.bySession(receiver)
            tally.sent = true
            null
        }

        // Its last letter answers it: no turn makes it again before that letter's day is over.
        is Outcome.Later -> {
            tally.later(loop.putOff(receiver, outcome.untilMs, outcome.stateNumber))
            null
        }

        // The state moved on: the next turn reads it again, at once. Or active work became due:
        // the next turn serves it first.
        Outcome.Again, Outcome.Yielded -> Turned(0L, again = true, undone = tally.undone, sent = true)

        is Outcome.Failed -> {
            loop.backOff(receiver, outcome.retryAfterSeconds)
            tally.waits(loop.waitOf(receiver, force = true))
            tally.sent = true
            null
        }

        is Outcome.RelayRefused -> {
            loop.backOff(receiver, outcome.retryAfterSeconds)
            loop.backOffRelay(outcome.retryAfterSeconds)
            Turned(loop.relayWait(), undone = true, sent = true)
        }

        Outcome.TicketRequired -> Turned(AGE_LOOK_MS, undone = true)

        Outcome.Unsupported -> {
            loop.unsupportedOn = open
            loop.clearBlocks()
            Turned(AGE_LOOK_MS, undone = true)
        }
    }

    /**
     * Inside the caller's transaction: the rows age and are trimmed, those of a device the module
     * leaves nothing to go, and what may be left is read, with the turn's [Snapshot]: its
     * statements' state is [previous]'s where the account's state is still that one, else loaded
     * once. Null where the account has no link, or its relay storage is off. One grouping of the
     * rows, by receiver. No list of every device that is not active is made.
     */
    // No account, or this device stopped; and each receiver's rows.
    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod")
    private fun readDue(
        database: Database,
        accountId: String,
        now: Long,
        previous: Snapshot?,
        transaction: TransactionCallbacks,
    ): Due? {
        val token = liveToken(database, accountId) ?: return null
        val store = NativeAccountStore(database, token, primitives, shared = sessions.snapshots?.within(transaction))
        val outbox = NativeOutbox(database, accountId)
        val rows = outbox.receivers()
        val stateNumber = store.stateNumber()
        val same = previous?.takeIf { it.stateNumber == stateNumber && it.me == store.device }
        val giverState = same?.giverState ?: store.giverState()
        // A build below the account's minimum version leaves no row: they
        // stay for the build it is updated to, none dropped by age, by count or for its receiver,
        // and its ends go alone, as to a device with none. Asked first: no row goes before it.
        val belowMinimum = giverState.state.belowMinimum
        val me = giverState.statements.device
        val active = leaveActiveReceivers(database, accountId, giverState, now)
        val peers = NativePeers(database, accountId)
        if (active == null || me == null) {
            // A device that stopped leaves nothing: every row goes.
            if (!belowMinimum) outbox.clear()
            return Due(snapshot = null)
        }
        val snapshot = Snapshot(
            stateNumber = stateNumber,
            giverState = giverState,
            me = me,
            belowMinimum = belowMinimum,
            active = active.toCollection(LinkedHashSet()),
            waiting = mailboxStatements(database, accountId, statementCodec, same?.waiting),
        )
        // By receiver, as the grouping gives them.
        val withRows = LinkedHashSet<Id>()
        val removals = HashSet<Id>()
        val oldest = now - NATIVE_OUTBOX_MAX_AGE_MS
        rows.forEach { row ->
            val receiver = row.receiver
            when {
                belowMinimum -> withRows += receiver

                // One that is no receiver: it is left nothing.
                receiver !in snapshot.active && !giverState.isNotActive(receiver) -> outbox.removeAll(receiver)

                row.oldest < oldest || row.rows > NATIVE_OUTBOX_ROWS_LIMIT -> {
                    outbox.trim(receiver, oldest, NATIVE_OUTBOX_ROWS_LIMIT)
                    // Trimmed by age to nothing: such a receiver has no rows after all.
                    if (row.newest >= oldest) withRows += receiver
                }

                else -> withRows += receiver
            }
            if (row.removals && receiver in withRows) removals += receiver
        }
        val (tookFrom, roundAt) = synchronized(lock) {
            took.keys.filter { it.first == accountId }.mapTo(HashSet()) { it.second } to roundsAt[accountId]
        }
        // An id due to be asked of a device makes an item due toward it by that alone.
        val asks = sessions.statementAsks.prepare(accountId, giverState, snapshot.waiting.values)
        val endsAlone = snapshot.active.filter { device ->
            (belowMinimum || device !in withRows) &&
                (
                    device in tookFrom || asks?.isDue(device, now) == true ||
                        peers.told(device)?.second.let { at -> at == null || isDayDue(at, roundAt) }
                    )
        }
        if (belowMinimum) return Due(snapshot, endsAlone = endsAlone)
        val notActive = withRows.filter { it !in snapshot.active }
        return Due(
            snapshot = snapshot,
            withRows = snapshot.active.filter { it in withRows },
            endsAlone = endsAlone,
            notActiveRemovals = notActive.filter { it in removals },
            notActiveOthers = notActive.filter { it !in removals },
        )
    }

    /**
     * Inside the caller's transaction: the account's token, and a store of this transaction,
     * where the account is still linkable with its relay storage on, of this device, at the state
     * [snapshot] was read at; else null, and what the turn made of it is not used.
     */
    private fun current(
        database: Database,
        accountId: String,
        snapshot: Snapshot,
    ): Pair<NativeAccountToken, NativeAccountStore>? {
        val token = liveToken(database, accountId) ?: return null
        val store = NativeAccountStore(database, token, primitives)
        return (token to store).takeIf { isAt(store, snapshot) }
    }

    /** Inside the caller's transaction: the account's token, where it is linkable with its relay storage on. */
    private fun liveToken(
        database: Database,
        accountId: String,
    ): NativeAccountToken? = linkableToken(database, accountId)?.takeIf { it.relayStorage }

    /** The store of this device, at the state [snapshot] was read at. */
    private fun isAt(
        store: NativeAccountStore,
        snapshot: Snapshot,
    ): Boolean = store.device == snapshot.me && store.stateNumber() == snapshot.stateNumber

    /** [current], in a transaction of its own: before a request to the relay that no add's check precedes. */
    private suspend fun isLive(
        accountId: String,
        snapshot: Snapshot,
    ): Boolean = db.mutate(TAG) { database ->
        database.transactionWithResult { current(database, accountId, snapshot) != null }
    }.bind()

    /** A day passed since a device was told its ends at [toldAt], and a fetch round ended since, at [roundAt]. */
    private fun isDayDue(
        toldAt: Long?,
        roundAt: Long?,
    ): Boolean = toldAt != null && roundAt != null && roundAt - toldAt >= NATIVE_ENDS_TOLD_EVERY_MS

    /**
     * An item of ends alone of [digest] is due for [receiver], by what it was [told] last: never
     * told, told other ends, or told a day before the last fetch round ended.
     */
    private fun isEndsAloneDue(
        accountId: String,
        told: Pair<PublicBytes?, Long?>?,
        digest: PublicBytes,
    ): Boolean {
        val roundAt = synchronized(lock) { roundsAt[accountId] }
        return told?.first != digest || isDayDue(told?.second, roundAt)
    }

    /** The fetch's notice of [receiver] that [tookAt] numbers is consumed; a later one stays ([shown]). */
    private fun consumed(
        accountId: String,
        receiver: Id,
        tookAt: Long?,
    ) {
        synchronized(lock) {
            val key = accountId to receiver
            if (took[key] == tookAt) took.remove(key)
        }
    }

    /** How a leave ended. */
    private sealed interface Outcome {
        /** Left. */
        data object Done : Outcome

        /** Nothing to leave: no request went. */
        data object Empty : Outcome

        class Blocked(
            snapshot: Snapshot,
            rows: NativeOutboxIds,
        ) : Outcome {
            val work = NativeMailboxBlock(snapshot.me, snapshot.stateNumber, rows)
        }

        /** The state moved on, or a removal stopped it: the next turn starts over. */
        data object Again : Outcome

        /** A session with the receiver opened since the turn chose it: it hands the rows left. */
        data object BySession : Outcome

        /**
         * The letter of a device that is not active is all in its last one, left within
         * [NATIVE_LETTER_AGAIN_MS]: nothing went, the rows stay, and it is not made again before
         * [untilMs], by the clock, while the account's state is the one numbered [stateNumber].
         */
        class Later(
            val untilMs: Long,
            val stateNumber: Long,
        ) : Outcome

        /** Active work became due while it waited for the relay's budget: the next turn serves it first. */
        data object Yielded : Outcome

        /** A request failed: the rows stay, and the receiver waits. */
        class Failed(val retryAfterSeconds: Long? = null) : Outcome

        /**
         * The relay refused as a whole: it is full, keeps no items for now, or this address went
         * over its allowance ([RelayQueueResult.RetryLater]). The rows stay, and the turn stops.
         */
        class RelayRefused(val retryAfterSeconds: Long?) : Outcome

        /** The relay took the connection's ticket no more. */
        data object TicketRequired : Outcome

        /** The relay keeps no queue slots after all. */
        data object Unsupported : Outcome
    }

    /** What step 1 of a leave made under the lock. */
    private sealed interface Made {
        /** Nothing to leave now. */
        data object None : Made

        class Blocked(val rows: NativeOutboxIds = NativeOutboxIds()) : Made

        /** The state moved on since the turn read it: the next turn starts over. */
        data object Stale : Made

        /** A letter its last one answers until [untilMs], by the clock: see [Outcome.Later]. */
        class Later(val untilMs: Long) : Made

        /** The items to leave. */
        class Items(val making: Making) : Made
    }

    /** What the letter to a device that is not active comes to ([letterOf]). */
    private sealed interface Letter {
        /** None goes, and its rows go. */
        data object None : Letter

        data object Blocked : Letter

        /** All of it is in its last letter: none goes before [untilMs], and its rows stay. */
        class Later(val untilMs: Long) : Letter

        /** Its [items]: it goes. */
        class Items(val items: List<LeftItem>) : Letter
    }

    /** What step 1 of a leave read and made under the lock. */
    private class Making(
        val wasActive: Boolean,
        val items: List<LeftItem>,
        /** The rows that go once the state is checked again: by session, or not to be left. */
        val drop: NativeOutboxIds,
        /**
         * Of a letter to a device that is not active, the rows it answers: they go once it is in
         * the slot. Null for an active receiver.
         */
        val letter: NativeOutboxIds?,
        /** The number of the fetch's notice of the receiver this leave was made after; null where there was none. */
        val took: Long?,
        /** The digest of the ends the first item carries; null where it carries none. */
        val endsDigest: PublicBytes?,
        /** The signer each statement its items ask for is asked under (`NativeAsking.signers`). */
        val signers: Map<Id, Id>,
        val acct: Id,
        val me: Id,
        val receiverKey: PublicBytes,
        private val signingSeed: String,
        private val sessionSecret: String,
    ) {
        /** The signing seed, for the caller to wipe. */
        fun seed(): ByteArray = Base64.decode(signingSeed)

        /** The session secret, for the caller to wipe. */
        fun secret(): ByteArray = Base64.decode(sessionSecret)

        override fun toString(): String = "Making(${items.size} items)"
    }

    /** An item signed and sealed, with what it holds, and the statements it asks for. */
    private class Sealed(
        val bytes: ByteArray,
        val ids: NativeOutboxIds,
        val ends: PublicBytes?,
        val asks: List<Id>,
    ) {
        override fun toString(): String = "Sealed(${bytes.size} bytes)"
    }

    /**
     * One leave toward [receiver]: its rows, or with [endsAlone] an item of ends alone, by the
     * turn's [snapshot]. Any failure keeps the rows, and is the receiver's to wait for: nothing of
     * it is logged.
     */
    private suspend fun leave(
        loop: Loop,
        receiver: Id,
        endsAlone: Boolean,
        on: On,
        snapshot: Snapshot,
    ): Outcome = try {
        leaveOnce(loop, receiver, endsAlone, on, snapshot)
    } catch (e: CancellationException) {
        throw e
    } catch (_: RelayQueueYielded) {
        Outcome.Yielded
    } catch (_: Exception) {
        Outcome.Failed()
    }

    @Suppress("ReturnCount") // Each step of a leave may end it.
    private suspend fun leaveOnce(
        loop: Loop,
        receiver: Id,
        endsAlone: Boolean,
        on: On,
        snapshot: Snapshot,
    ): Outcome {
        // 1. Under the lock: the items, from the turn's state, where it is still the account's.
        val made = db.mutate(TAG) { database ->
            database.transactionWithResult { make(database, loop.accountId, receiver, endsAlone, snapshot, on.budget) }
        }.bind()
        val making = when (made) {
            Made.None -> return Outcome.Empty
            is Made.Blocked -> return Outcome.Blocked(snapshot, made.rows)
            Made.Stale -> return Outcome.Again
            is Made.Later -> return Outcome.Later(made.untilMs, snapshot.stateNumber)
            is Made.Items -> made.making
        }
        // 2. Outside it: signed and sealed, and the slot.
        val (slot, sealed, tooLarge) = seal(making, receiver) ?: return Outcome.Failed()
        beforeCheck?.invoke(loop.accountId, receiver)
        on.validate(loop.state.value, sealed, snapshot)?.let { return it }
        // 3. Check here only to authorize dropping rows or when there is no first add to check the state.
        val drop = NativeOutboxIds(
            statements = making.drop.statements + tooLarge.statements,
            entries = making.drop.entries + tooLarge.entries,
        )
        if (sealed.isEmpty() || !drop.isEmpty) {
            val current = db.mutate(TAG) { database ->
                database.transactionWithResult {
                    val ok = isCurrent(database, loop.accountId, receiver, making, snapshot)
                    if (ok) NativeOutbox(database, loop.accountId).remove(receiver, drop)
                    ok
                }
            }.bind()
            if (!current) {
                droppedSink.update { it + 1 }
                return Outcome.Again
            }
        }
        // 4. Each item to the slot, in a job a removal of the receiver, or of this device, cancels.
        // Found from now on by a removal; one taken before moved the state, which each add checks.
        val writing = Writing(receiver, making.me)
        loop.writing = writing
        val ref = RelayQueueRef(on.ticket, slot)
        return try {
            guarded(writing) { write(loop, receiver, ref, making, sealed, writing, snapshot) } ?: Outcome.Again
        } finally {
            if (loop.writing === writing) loop.writing = null
        }
    }

    /**
     * Runs [block] in a job of its own that a removal of the receiver, or of this device, cancels
     * ([Loop.kept]), and waits for it. Null where a removal cancelled it, or came before it started.
     */
    private suspend fun <T> guarded(
        writing: Writing,
        block: suspend () -> T,
    ): T? = coroutineScope {
        // Started only once a removal can find it: one taken before is seen in [Writing.removed].
        val job = async(start = CoroutineStart.LAZY) { if (writing.removed) null else block() }
        writing.job = job
        job.start()
        job.join()
        if (job.isCancelled) null else job.await()
    }

    /**
     * Step 4: each of [items] added after the checks before an add ([checked]), made again right
     * before it goes where it waited for the relay's budget ([addItem]). Toward an active
     * receiver the rows of each go at once; those of a letter go, and the letter is recorded,
     * once it is in the slot.
     */
    // One leave's parts; each answer of the relay.
    @Suppress("LongParameterList", "ReturnCount")
    private suspend fun write(
        loop: Loop,
        receiver: Id,
        ref: RelayQueueRef,
        making: Making,
        items: List<Sealed>,
        writing: Writing,
        snapshot: Snapshot,
    ): Outcome {
        val check: suspend () -> Outcome? = { checked(loop, receiver, making, writing, snapshot) }
        val letter = making.letter
        for ((index, item) in items.withIndex()) {
            addItem(loop, ref, item, snapshot, check)?.let { return it }
            leftSink.update { it + 1 }
            // The relay took it: what it asks for is asked of the receiver, and waits its time.
            val at = clock.now().toEpochMilliseconds()
            sessions.statementAsks.asked(loop.accountId, receiver, item.asks, making.signers, at)
            if (letter != null) continue
            if (!gone(loop.accountId, receiver, item.ids, item.ends, making.took, snapshot)) {
                // Left, its rows gone; what is left of the leave was made of a state that moved on.
                if (index < items.lastIndex) droppedSink.update { it + 1 }
                return Outcome.Again
            }
        }
        // A protocol-oversized letter was discarded at sealing. Clear its rows too, but
        // record a delivery only for the removals actually accepted by the queue.
        if (letter != null) {
            val held = items.flatMap { it.ids.statements }
            if (!gone(loop.accountId, receiver, letter, null, null, snapshot, held)) return Outcome.Again
        }
        return Outcome.Done
    }

    /**
     * Before each add of a leave toward [receiver]: a removal, a session that opened with an
     * active receiver since the turn chose it, or the state moved on, ends the leave; else null.
     * Under the lock: the state the items were made of, this device active, and the receiver as
     * it was. A removal taken after this check cancels the add and waits for it; what the add
     * gave the transport before is the transport's, as a session's frames are. A payload erased
     * after it may still go in this add.
     */
    @Suppress("LongParameterList", "ReturnCount") // The leave's parts; and each check.
    private suspend fun checked(
        loop: Loop,
        receiver: Id,
        making: Making,
        writing: Writing,
        snapshot: Snapshot,
    ): Outcome? {
        beforeAddCheck?.invoke(loop.accountId, receiver)
        if (writing.removed || loop.state.value !== loop.connection?.open) return Outcome.Again
        // The session hands it the rest: nothing goes twice.
        if (making.wasActive && sessions.isOpen(loop.accountId, receiver)) return Outcome.BySession
        val current = db.mutate(TAG) { database ->
            database.transactionWithResult { isCurrent(database, loop.accountId, receiver, making, snapshot) }
        }.bind()
        if (!current || writing.removed || loop.state.value !== loop.connection?.open) {
            droppedSink.update { it + 1 }
            return Outcome.Again
        }
        return null
    }

    /** The checks of a leave failed once its add waited for the relay's budget: the add does not go. */
    private class LeaveStopped(val outcome: Outcome) : IllegalStateException("The leave stopped.")

    /**
     * Adds [item] to the slot of [ref] where [check] lets it, which answers how the leave ends
     * where it does not: before the add, and again right before it goes where it waited for the
     * relay's budget (`transport.RelayQueueGate`), as the state, a session or the relay storage
     * may have changed meanwhile. Null where the item is in the slot, as [answered] reads the
     * relay's answer; else how the leave ends. A removal cancels the add as it waits, as it
     * cancels any write of the leave.
     */
    private suspend fun addItem(
        loop: Loop,
        ref: RelayQueueRef,
        item: Sealed,
        snapshot: Snapshot,
        check: suspend () -> Outcome?,
    ): Outcome? {
        check()?.let { return it }
        val gate = RelayQueueGate { check()?.let { throw LeaveStopped(it) } }
        return try {
            answered(loop, ref, item, withContext(gate) { add(loop, ref, item) }, snapshot)
        } catch (e: LeaveStopped) {
            e.outcome
        }
    }

    /**
     * What the relay's [answer] to the add of [item] means for the leave: null where the item is
     * in the slot, else how the leave ends. An add that may have gone is looked for in the slot
     * ([isInSlot]).
     */
    private suspend fun answered(
        loop: Loop,
        ref: RelayQueueRef,
        item: Sealed,
        answer: RelayQueueResult<RelayQueueAdded>,
        snapshot: Snapshot,
    ): Outcome? = when (answer) {
        is RelayQueueResult.Done -> null.also { loop.connection?.accepted(ref.slot) }

        is RelayQueueResult.SlotFull -> Outcome.Failed(answer.retryAfterSeconds)

        is RelayQueueResult.RetryLater -> Outcome.RelayRefused(answer.retryAfterSeconds)

        RelayQueueResult.TicketRequired -> Outcome.TicketRequired

        RelayQueueResult.Unsupported -> Outcome.Unsupported

        is RelayQueueResult.TooLarge -> loop.connection?.takeIf { loop.state.value === it.open }
            ?.rejected(ref.slot, item, answer.retryAfterSeconds, snapshot) ?: Outcome.Again

        is RelayQueueResult.Failed -> if (mayHaveGone(answer.error)) {
            isInSlot(loop, ref, item, snapshot)
        } else {
            Outcome.Failed()
        }

        RelayQueueResult.NotFound, RelayQueueResult.Mismatch -> Outcome.Failed()
    }

    /** Adds [item] to the slot of [ref]; a request that threw failed as the network would. */
    private suspend fun add(
        loop: Loop,
        ref: RelayQueueRef,
        item: Sealed,
    ): RelayQueueResult<RelayQueueAdded> = try {
        loop.queue.add(ref, item.bytes)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RelayQueueYielded) {
        throw e
    } catch (e: LeaveStopped) {
        throw e
    } catch (_: Exception) {
        RelayQueueResult.Failed(RelayMailboxError.NETWORK)
    }

    private fun listingGate(
        loop: Loop,
        snapshot: Snapshot,
    ) = RelayQueueGate {
        if (!isLive(loop.accountId, snapshot)) throw LeaveStopped(Outcome.Again)
    }

    /**
     * An add that failed with [error] may have stored its bytes: its answer was lost, unread, or
     * late (`RelayQueueResult.Failed`: the outcome of a write that failed so may be unknown).
     */
    private fun mayHaveGone(error: RelayMailboxError): Boolean = error == RelayMailboxError.NETWORK ||
        error == RelayMailboxError.TIMEOUT ||
        error == RelayMailboxError.BAD_RESPONSE

    /**
     * Whether the slot of [ref] holds [item], an add that may have gone, by its entry: one
     * listing, where the account is still as [snapshot] read it. Null where it does: it was left.
     * [Outcome.Failed] where it does not, or the listing failed: it was not left, as far as is
     * known. A relay that refuses the listing as a whole, or no longer takes the ticket, ends the
     * leave and the turn as at an add.
     */
    @Suppress("ReturnCount") // The account moved on, or the listing failed.
    private suspend fun isInSlot(
        loop: Loop,
        ref: RelayQueueRef,
        item: Sealed,
        snapshot: Snapshot,
    ): Outcome? {
        val gate = listingGate(loop, snapshot)
        val listed = try {
            gate.pass()
            withContext(gate) { loop.queue.list(ref) }
        } catch (e: LeaveStopped) {
            return e.outcome
        } catch (e: CancellationException) {
            throw e
        } catch (e: RelayQueueYielded) {
            throw e
        } catch (_: Exception) {
            return Outcome.Failed()
        }
        return when (listed) {
            is RelayQueueResult.Done -> {
                val entry = relayQueueEntryOf(item.bytes, sha256)
                if (listed.value.any { it.entry == entry }) null else Outcome.Failed()
            }

            is RelayQueueResult.RetryLater -> Outcome.RelayRefused(listed.retryAfterSeconds)

            RelayQueueResult.TicketRequired -> Outcome.TicketRequired

            RelayQueueResult.Unsupported -> Outcome.Unsupported

            else -> Outcome.Failed()
        }
    }

    /**
     * The rows of [ids] toward [receiver] go, and the [ends] an item of them carried are recorded
     * as told, which consumes the fetch's notice [took] numbers: they were left. Of a letter, the
     * statements it held, [letter], are recorded as the last letter the receiver was left. `true`
     * where the account's state is still the one [snapshot] was read at; nothing is written where
     * the account has no link.
     */
    // The account, the receiver, what was left, the notice, the turn's state and the letter.
    @Suppress("LongParameterList")
    private suspend fun gone(
        accountId: String,
        receiver: Id,
        ids: NativeOutboxIds,
        ends: PublicBytes?,
        took: Long?,
        snapshot: Snapshot,
        letter: List<Id> = emptyList(),
    ): Boolean = db.mutate(TAG) { database ->
        database.transactionWithResult {
            val token = liveToken(database, accountId) ?: return@transactionWithResult false
            NativeOutbox(database, accountId).remove(receiver, ids)
            val peers = NativePeers(database, accountId)
            val now = clock.now().toEpochMilliseconds()
            if (ends != null) {
                peers.recordTold(receiver, ends, now)
                consumed(accountId, receiver, took)
            }
            if (letter.isNotEmpty()) peers.recordLetter(receiver, letter, now)
            isAt(NativeAccountStore(database, token, primitives), snapshot)
        }
    }.bind()

    /**
     * Step 1, inside the caller's transaction: what [receiver] is left of the account
     * [accountId] by the turn's [snapshot], and the rows that cannot be left went; [Made.Stale]
     * where the account's state is no longer the snapshot's. [readDue] selects [receiver]
     * from this same snapshot. Only active receivers get ends alone, the only selection
     * below the account's minimum.
     */
    @Suppress(
        "ReturnCount",
        "LongMethod",
        "CyclomaticComplexMethod",
    ) // Each way nothing is left; the rows, or ends alone; an active receiver or not.
    private fun make(
        database: Database,
        accountId: String,
        receiver: Id,
        endsAlone: Boolean,
        snapshot: Snapshot,
        budget: MailboxBudget,
    ): Made {
        val (token, store) = current(database, accountId, snapshot) ?: return Made.Stale
        val keys = token.deviceKeys as? NativeAccountToken.DeviceKeys.InVault ?: return Made.None
        val outbox = NativeOutbox(database, accountId)
        val wasActive = receiver in snapshot.active
        val receiverKey = store.statementBytes(receiver)
            ?.let { (statementCodec.read(it) as? Read.Ok)?.value?.fields?.kind as? DeviceAddFields }
            ?.sessionKey
        if (receiverKey == null) {
            if (!snapshot.belowMinimum) outbox.removeAll(receiver)
            return Made.None
        }
        val peers = NativePeers(database, accountId)
        val person = peers.person(receiver)
        val giverState = snapshot.giverState
        val bytes = storeBytes(store, giverState)
        // The fetch's notice this leave is made after: only that one is consumed by its ends.
        val tookAt = synchronized(lock) { took[accountId to receiver] }
        // What it asks an active receiver for, by what that one last showed.
        val prepared = if (wasActive) {
            val inbox = mailboxStatements(database, accountId, statementCodec, snapshot.waiting)
            sessions.statementAsks.prepare(accountId, giverState, inbox.values)
        } else {
            null
        }
        val asking = prepared?.toward(receiver, clock.now().toEpochMilliseconds()) ?: NativeAsking.None
        val asks = asking.asks.due
        val making = { items: List<LeftItem>, drop: NativeOutboxIds, letter: NativeOutboxIds?, ends: PublicBytes? ->
            Made.Items(
                Making(
                    wasActive = wasActive,
                    items = items,
                    drop = drop,
                    letter = letter,
                    took = tookAt,
                    endsDigest = ends,
                    signers = asking.signers,
                    acct = Id.parseHex(token.account),
                    me = snapshot.me,
                    receiverKey = receiverKey,
                    signingSeed = keys.signingSeed,
                    sessionSecret = keys.sessionSecret,
                ),
            )
        }
        if (endsAlone) {
            // Asks due make an item due by themselves: of asks, and its ends where they fit.
            if (asks.isNotEmpty()) {
                val none = emptyList<Id>()
                val leaving = leaveItems(store, bytes, receiver, none, none, true, person, giverState, asks, budget)
                if (leaving.asksLeft.isEmpty()) return Made.Blocked()
                val digest = leaving.items.firstOrNull()?.bundle?.ends?.takeIf { leaving.endsLeft }?.digest(primitives)
                return making(leaving.items, NativeOutboxIds(), null, digest)
            }
            val ends = endsToward(store, receiver, giverState)
            val digest = ends.digest(primitives)
            if (ends.isEmpty) {
                // Nothing to tell: not looked at again for a day.
                peers.recordTold(receiver, digest, clock.now().toEpochMilliseconds())
            }
            if (ends.isEmpty || !isEndsAloneDue(accountId, peers.told(receiver), digest)) {
                consumed(accountId, receiver, tookAt)
                return Made.None
            }
            val alone = LeftItem(Bundle(ends = ends), emptyList(), emptyList())
            val size = MailboxItems.signedSize(giverState.statements.account.host, snapshot.me, receiver, alone.bundle)
            if (size > budget.signedLimit) return Made.Blocked()
            return making(listOf(alone), NativeOutboxIds(), null, digest)
        }
        // A device that is not active keeps few rows: all of them, which its letter answers whole.
        val rows = if (wasActive) outbox.rows(receiver, NATIVE_LEAVE_ROWS.toLong()) else outbox.rows(receiver)
        if (rows.isEmpty) return Made.None
        if (!wasActive) {
            val letter = letterOf(outbox, peers, store, bytes, receiver, person, rows, giverState, budget)
            return when (letter) {
                Letter.None -> Made.None
                Letter.Blocked -> Made.Blocked()
                is Letter.Later -> Made.Later(letter.untilMs)
                is Letter.Items -> making(letter.items, NativeOutboxIds(), rows, null)
            }
        }
        val leaving = leaveItems(
            store,
            bytes,
            receiver,
            rows.statements,
            rows.entries,
            receiverPerson = person,
            giverState = giverState,
            asks = asks,
            budget = budget,
        )
        val items = itemsOf?.invoke(leaving.items) ?: leaving.items
        val notLeft = (leaving.bySession + leaving.notLeft).toHashSet()
        val blocked = leaving.blockedBySize.toHashSet()
        val inItems = items.flatMapTo(HashSet()) { it.statements + it.entries }
        // A row that no item holds goes too: the module left it out.
        val drop = NativeOutboxIds(
            statements = rows.statements.filter { it !in blocked && (it in notLeft || it !in inItems) },
            entries = rows.entries.filter { it in notLeft || it !in inItems },
        )
        val ends = items.firstOrNull { !it.bundle.ends.isEmpty }?.bundle?.ends?.takeIf { leaving.endsLeft }
        val digest = ends?.digest(primitives)
        // Items that turn out to hold nothing but ends go by the rule of an item of ends alone; asks go.
        val endsOnly = inItems.isEmpty() && leaving.asksLeft.isEmpty()
        val endsDue = endsOnly && digest != null && isEndsAloneDue(accountId, peers.told(receiver), digest)
        if (items.isEmpty() || (endsOnly && !endsDue)) {
            outbox.remove(receiver, drop)
            if (blocked.isNotEmpty()) return Made.Blocked(NativeOutboxIds(statements = leaving.blockedBySize))
            // Nothing goes, ends neither: a fetch's notice it was made after is answered.
            consumed(accountId, receiver, tookAt)
            return Made.None
        }
        return making(items, drop, null, digest)
    }

    /**
     * The letter to [receiver], a device that is not active, its [rows] read
     * (`give.letterItems`): one item with the removals that fit. [Letter.None] where its rows
     * hold nothing it may be given. Those rows go. If the last letter already held all these
     * removals, the rows stay until [NATIVE_LETTER_AGAIN_MS] has passed ([Letter.Later]).
     */
    @Suppress("LongParameterList") // The rows, the peers, the store, its bytes, the receiver, its rows and the state.
    private fun letterOf(
        outbox: NativeOutbox,
        peers: NativePeers,
        store: NativeAccountStore,
        bytes: ObjectBytes,
        receiver: Id,
        person: Id?,
        rows: NativeOutboxIds,
        giverState: GiverState,
        budget: MailboxBudget,
    ): Letter {
        val letter = letterItems(store, bytes, receiver, person, giverState, budget)
        val items = itemsOf?.invoke(letter.items) ?: letter.items
        val holds = items.flatMap { it.statements }
        val owed = (holds + letter.notLeft).toHashSet()
        if (holds.isEmpty() || rows.statements.none { it in owed }) {
            val blocked = rows.statements.any { it in letter.blockedBySize }
            if (!blocked) outbox.remove(receiver, rows)
            return if (blocked) Letter.Blocked else Letter.None
        }
        val now = clock.now().toEpochMilliseconds()
        val last = peers.letter(receiver)?.takeIf { now - it.second < NATIVE_LETTER_AGAIN_MS }
        return if (last != null && last.first.containsAll(holds)) {
            Letter.Later(last.second + NATIVE_LETTER_AGAIN_MS)
        } else {
            Letter.Items(items)
        }
    }

    /**
     * Inside the caller's transaction: the state is the one [making] was made from, the turn's
     * [snapshot], so this device is active and a device that is not active is still one; an
     * active [receiver] is still one of those its person is left items on, by when each of its
     * person's devices was met as recorded now. A few indexed reads; no statement is loaded.
     */
    private fun isCurrent(
        database: Database,
        accountId: String,
        receiver: Id,
        making: Making,
        snapshot: Snapshot,
    ): Boolean = current(database, accountId, snapshot) != null &&
        (!making.wasActive || isChosenNow(database, accountId, receiver, snapshot))

    /**
     * Inside the caller's transaction: [receiver], an active device, is one of those of its
     * person that are left items, by when each of its person's devices was met as recorded now
     * (`give.isMailboxActiveReceiver`): one indexed read for each active device of its person,
     * and none for any other.
     */
    private fun isChosenNow(
        database: Database,
        accountId: String,
        receiver: Id,
        snapshot: Snapshot,
    ): Boolean {
        val peers = NativePeers(database, accountId)
        val met = HashMap<Id, Long?>()
        val now = clock.now().toEpochMilliseconds()
        val lastMet = { device: Id ->
            if (device in met) met[device] else peers.mailboxRank(device, now).also { met[device] = it }
        }
        return isMailboxActiveReceiver(snapshot.giverState, receiver, lastMet, now)
    }

    /**
     * Step 2, outside the lock: the items of [making] signed by this device and sealed to
     * [receiver], and the name of its slot; the ids of an item too large go with the third. The
     * secrets are wiped on every way out. Null where the receiver's key gives no slot.
     */
    private fun seal(
        making: Making,
        receiver: Id,
    ): Triple<String, List<Sealed>, NativeOutboxIds>? {
        val seed = making.seed()
        val secret = making.secret()
        var keys: SealingKeys? = null
        try {
            val mine = SealingKeys.of(primitives, secret).also { keys = it }
            val names = RelayNames.of(primitives, mine, making.receiverKey, making.acct, making.me, receiver)
                ?: return null
            names.signalKey.fill(0)
            val slot = names.toPeer.toByteArray().toHexString()
            val signer = nativeDeviceSigningKey(primitives, seed)
            val tooLarge = mutableListOf<LeftItem>()
            val sealed = making.items.mapNotNull { item ->
                val made = mailboxItems.make(making.acct, making.me, receiver, item.bundle, signer, making.receiverKey)
                when (made) {
                    is ItemMade.Made -> Sealed(
                        bytes = made.bytes,
                        ids = NativeOutboxIds(item.statements, item.entries),
                        ends = making.endsDigest.takeUnless { item.bundle.ends.isEmpty },
                        asks = item.bundle.asks.filter { it.kind == AskKind.Statement }.map { it.entry },
                    )

                    is ItemMade.TooLarge -> null.also { tooLarge += item }
                }
            }
            val gone = NativeOutboxIds(tooLarge.flatMap { it.statements }, tooLarge.flatMap { it.entries })
            return Triple(slot, sealed, gone)
        } finally {
            seed.fill(0)
            secret.fill(0)
            keys?.wipe()
        }
    }

    private fun storeBytes(
        store: NativeAccountStore,
        giverState: GiverState,
    ) = object : ObjectBytes {
        private val statements = HashMap<Id, PublicBytes?>()

        override fun statement(id: Id): PublicBytes? = statements.getOrPut(id) {
            store.statementBytes(id)?.let(::PublicBytes)
        }

        private val sizes = HashMap<Id, Int?>()

        override fun statementSize(id: Id): Int? =
            statements[id]?.size ?: sizes.getOrPut(id) { store.statementSize(id) }

        override fun header(id: Id): PublicBytes? = store.headerBytes(id)?.let(::PublicBytes)

        override fun payload(id: Id): PublicBytes? = store.payloadBytes(id)?.let(::PublicBytes)

        override fun vaultIcon(): PublicBytes? = store.vaultIcons.record(giverState.statements.vaultIcon)

        override fun nameRecord(person: Id): PublicBytes? = store.nameRecordBytes(person)?.let(::PublicBytes)

        override fun recoveryBox(person: Id): PublicBytes? = store.recoveryBoxBytes(person)?.let(::PublicBytes)
    }

    override fun toString(): String = "NativeMailboxLeave"
}
