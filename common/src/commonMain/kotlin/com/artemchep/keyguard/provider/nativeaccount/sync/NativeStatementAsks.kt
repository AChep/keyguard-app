package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementRow
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.give.STATEMENT_ASKS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.give.StatementAsks
import com.artemchep.keyguard.feature.nativeaccount.give.WaitingStatement
import com.artemchep.keyguard.feature.nativeaccount.give.lackingStatementIds
import com.artemchep.keyguard.feature.nativeaccount.give.statementAsksToward
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** The ids refused for good, and those of statements not read, an account keeps of each at most (the app's choice). */
const val NATIVE_ASK_NOT_ASKED: Int = 1_024

/** Maximum number of statement ids waiting for a retry per peer. */
const val NATIVE_ASK_WAITS: Int = 4_096

private const val ASK_WAIT_MS: Long = 24L * 60 * 60 * 1_000

/**
 * What this device keeps, while the app runs, of the statements it asks its peers for by id
 * (nothing of it is stored). Each account apart, each part bounded; after a restart it is all
 * gone, and an id may be asked once more.
 *
 * - **Not asked:** the ids of statements this device received whose bytes the rules refused for
 *   a reason that does not change (`StatementAnswer.Refuse`;
 *   bytes that do not read, a statement of another account or with a key that is not usable;
 *   one that waited in the inbox too), each by the hash of its bytes, and the ids of statements
 *   this build cannot read that a session handed or that wait in a
 *   mailbox item left on the relay: asking brings the same bytes. At most [NATIVE_ASK_NOT_ASKED]
 *   of each, the oldest going.
 * - **What each peer showed:** its latest row of each signer this device holds statements of,
 *   from a session's ends or an item's. A signer with no row recorded counts as differing.
 * - **How often each peer is asked:** sessions and mailbox items share a 24-hour wait
 *   from the last send for each id. A change to the peer's rows can affect which ids
 *   to ask for, but leaves their waits intact. Pages resume after the last id sent,
 *   wrapping around to the start. Each active peer keeps at most [NATIVE_ASK_WAITS]
 *   waits. Checking which ids are due changes nothing.
 *
 * Thread-safe.
 */
@Suppress("TooManyFunctions") // What it keeps of each part, and a read and a write of each.
class NativeStatementAsks {
    private val lock = SynchronizedObject()

    private val accounts = HashMap<String, Account>()

    /** What one account keeps. */
    private class Account {
        val refused = LinkedHashSet<Id>()
        val unreadable = LinkedHashSet<Id>()
        var minimum = 1uL
        val deferred = LinkedHashMap<Id, ULong>()
        val peers = HashMap<Id, Peer>()
    }

    /** What one account keeps of one peer. */
    private class Peer {
        /** Its latest row of each signer, as it showed them; null before it showed any. */
        var rows: Map<Id, StatementRow>? = null

        /** When we last asked this peer for each id, in epoch milliseconds. */
        val askedAt = HashMap<Id, Long>()

        /** The last id asked of it, by the signer it was asked under: where its next page starts. */
        var cursor: Pair<Id, Id>? = null
    }

    private fun account(accountId: String): Account = accounts.getOrPut(accountId) { Account() }

    private fun peer(
        accountId: String,
        peer: Id,
    ): Peer = account(accountId).peers.getOrPut(peer) { Peer() }

    /**
     * Of the account [accountId], only what is kept of [active], its active devices, stays: a
     * peer that is no longer one goes, with its waits.
     */
    fun keepActive(
        accountId: String,
        active: Set<Id>,
    ) {
        synchronized(lock) {
            val account = accounts[accountId] ?: return@synchronized
            account.peers.keys.retainAll(active)
        }
    }

    /** [ids] were refused for good by the account [accountId] (see [NativeStatementAsks]). */
    fun refused(
        accountId: String,
        ids: Collection<Id>,
    ) {
        if (ids.isEmpty()) return
        synchronized(lock) { account(accountId).refused.addBounded(ids) }
    }

    /** [ids] are of statements this build cannot read, which a peer of the account [accountId] holds. */
    fun unreadable(
        accountId: String,
        ids: Collection<Id>,
    ) {
        if (ids.isEmpty()) return
        synchronized(lock) { account(accountId).unreadable.addBounded(ids) }
    }

    internal fun defer(
        accountId: String,
        wait: NativeFormatWait,
    ) {
        if (wait.statements.isEmpty()) return
        synchronized(lock) {
            val state = account(accountId)
            for ((id, required) in wait.statements) {
                if (required <= state.minimum) continue
                state.deferred[id] = required
                if (state.deferred.size > NATIVE_ASK_NOT_ASKED) state.deferred.remove(state.deferred.keys.first())
            }
        }
    }

    internal fun advance(
        accountId: String,
        minimum: ULong,
    ) {
        synchronized(lock) {
            val state = account(accountId)
            state.minimum = maxOf(state.minimum, minimum)
            val due = state.deferred.filterValues { it <= state.minimum }.keys
            state.deferred.keys.removeAll(due)
            state.peers.values.forEach { it.askedAt.keys.removeAll(due) }
        }
    }

    /** The ids the account [accountId] does not ask for: refused for good, or unreadable here. */
    fun notAsked(accountId: String): Set<Id> = synchronized(lock) {
        val account = accounts[accountId] ?: return@synchronized emptySet()
        account.refused + account.unreadable + account.deferred.keys
    }

    /**
     * [peer] of the account [accountId] showed [rows], its ends' rows of statements: of those, the
     * rows of the signers of [mine], this device's, are kept as its latest.
     */
    fun shown(
        accountId: String,
        peer: Id,
        rows: Map<Id, StatementRow>,
        mine: Map<Id, StatementRow>,
    ) {
        val kept = rows.filterKeys { it in mine }
        synchronized(lock) { peer(accountId, peer).rows = kept }
    }

    /** The latest rows [peer] of the account [accountId] showed; null where it showed none. */
    private fun rowsOf(
        accountId: String,
        peer: Id,
    ): Map<Id, StatementRow>? = synchronized(lock) { accounts[accountId]?.peers?.get(peer)?.rows }

    /**
     * Of [toward], the ids to ask [peer] of the account [accountId] for now, in the order given,
     * each with its signer in [signerOf], at most [limit]: from after the last one asked of it,
     * round to the start, those it never was asked for and those whose wait is over, while a slot
     * is left. Each wait under way, of an id of [toward] or not, keeps its slot; every other slot
     * is free for this page, and [asked] lets go of waits that are over for the ids it never
     * asked. Only a look: nothing is kept of it.
     */
    @Suppress("LongParameterList") // The peer, what is asked, and when.
    fun due(
        accountId: String,
        peer: Id,
        toward: List<Id>,
        signerOf: Map<Id, Id>,
        host: Id,
        now: Long,
        limit: Int,
    ): List<Id> = synchronized(lock) {
        if (toward.isEmpty() || limit <= 0) return@synchronized emptyList()
        val state = accounts[accountId]?.peers?.get(peer)
        val askedAt = state?.askedAt.orEmpty()
        val cursor = state?.cursor
        val order = compareBy<Pair<Id, Id>> { it.first != host }.thenBy { it.first }.thenBy { it.second }
        val keyOf = { id: Id -> signerOf.getValue(id) to id }
        val from = cursor?.let { at -> toward.indexOfFirst { order.compare(keyOf(it), at) > 0 } }
            ?.takeIf { it >= 0 } ?: 0
        val round = toward.drop(from) + toward.take(from)
        var room = NATIVE_ASK_WAITS - askedAt.values.count { now - it < ASK_WAIT_MS }
        val out = ArrayList<Id>()
        for (id in round) {
            if (out.size >= limit || room <= 0) break
            val last = askedAt[id]
            // One never asked of it, or one whose wait is over, while a slot is left.
            if (last == null || now - last >= ASK_WAIT_MS) {
                out += id
                room--
            }
        }
        out
    }

    /**
     * [ids] were asked of [peer] of the account [accountId] at [now], each under its signer in
     * [signerOf]. A new id where the peer's waits are full takes the slot of a wait that is over,
     * of an id not asked now, the one asked longest ago.
     */
    fun asked(
        accountId: String,
        peer: Id,
        ids: List<Id>,
        signerOf: Map<Id, Id>,
        now: Long,
    ) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val state = peer(accountId, peer)
            // The waits that are over, of ids not asked now, asked longest ago first: worked out where needed.
            var over: ArrayDeque<Id>? = null
            ids.forEach { id ->
                val signer = signerOf[id] ?: return@forEach
                if (id !in state.askedAt && state.askedAt.size >= NATIVE_ASK_WAITS) {
                    val slots = over ?: overWaits(state, ids.toHashSet(), now).also { over = it }
                    state.askedAt.remove(slots.removeFirstOrNull() ?: return@forEach)
                }
                state.askedAt[id] = now
                state.cursor = signer to id
            }
        }
    }

    /**
     * Prepare the missing ids and their signers once for a mailbox scan or a hand-over.
     * Keep waits for all active devices, even when there is nothing to ask for.
     */
    internal fun prepare(
        accountId: String,
        giverState: GiverState,
        waiting: Collection<WaitingStatement>,
    ): Prepared? {
        keepActive(accountId, giverState.state.devices.filterValues { it.active }.keys)
        val lacking = lackingStatementIds(giverState, waiting, notAsked(accountId))
        if (lacking.isEmpty()) return null
        return Prepared(accountId, giverState, lacking)
    }

    /** Local to one transaction. Each peer still has its own rows, cursor and waits. */
    internal inner class Prepared(
        private val accountId: String,
        private val giverState: GiverState,
        private val lacking: Map<Id, List<Id>>,
    ) {
        private val host = giverState.statements.account.host
        private val signers = buildMap<Id, Id> {
            lacking.forEach { (signer, ids) -> ids.forEach { getOrPut(it) { signer } } }
        }

        private fun idsFor(rows: Map<Id, StatementRow>?) =
            statementAsksToward(lacking, host, giverState.statementRows, rows)

        /** One due id makes a mailbox item due even without rows to send. */
        fun isDue(
            peer: Id,
            now: Long,
        ): Boolean {
            val ids = idsFor(rowsOf(accountId, peer))
            return due(accountId, peer, ids, signers, host, now, limit = 1).isNotEmpty()
        }

        /**
         * Mailbox items use the last rows shown. A session passes its own rows, including
         * null for unknown ends, and pages the full set of due ids itself.
         */
        fun toward(
            peer: Id,
            now: Long,
            peerRows: Map<Id, StatementRow>? = rowsOf(accountId, peer),
            limit: Int = STATEMENT_ASKS_LIMIT,
        ): NativeAsking {
            val ids = idsFor(peerRows)
            val page = due(accountId, peer, ids, signers, host, now, limit)
            return NativeAsking(StatementAsks(ids, page), signers)
        }
    }

    /** The ids of the waits of [peer] whose time is over at [now], but of [asking], asked longest ago first. */
    private fun overWaits(
        peer: Peer,
        asking: Set<Id>,
        now: Long,
    ): ArrayDeque<Id> = peer.askedAt.entries
        .filter { (id, last) -> id !in asking && now - last >= ASK_WAIT_MS }
        .sortedBy { it.value }
        .mapTo(ArrayDeque()) { it.key }

    private fun LinkedHashSet<Id>.addBounded(ids: Collection<Id>) {
        ids.forEach { id ->
            remove(id)
            add(id)
        }
        while (size > NATIVE_ASK_NOT_ASKED) remove(first())
    }

    override fun toString(): String = "NativeStatementAsks"
}

/**
 * The statement asks toward one peer ([NativeStatementAsks.Prepared.toward]): the module's [asks], and the
 * signer each id is asked under.
 */
class NativeAsking(
    val asks: StatementAsks,
    val signers: Map<Id, Id>,
) {
    override fun toString(): String = "NativeAsking($asks)"

    companion object {
        val None = NativeAsking(StatementAsks.None, emptyMap())
    }
}

/**
 * The statements that wait in the inbox of the account [accountId], inside the caller's
 * transaction: each by its id, with its signer where [codec] reads it. One query.
 */
internal fun waitingStatements(
    database: Database,
    accountId: String,
    codec: Statements,
): List<WaitingStatement> = NativeInboxStore(database, accountId).statements()
    .distinctBy { it.id }
    .map { row ->
        val read = codec.read(row.bytes) as? Read.Ok
        WaitingStatement(row.id, read?.value?.fields?.common?.by)
    }

/**
 * A statement id identifies its bytes, including the signer. Check the inbox independently
 * of the account state number, since waiting rows can change between two receivers.
 * Only the decoded facts are reused. Each transaction prepares its own asks and waits.
 */
internal fun mailboxStatements(
    database: Database,
    accountId: String,
    codec: Statements,
    previous: Map<Id, WaitingStatement>?,
): Map<Id, WaitingStatement> {
    if (previous != null) {
        val ids = NativeInboxStore(database, accountId).statementKeys().mapTo(HashSet()) { it.second }
        if (ids == previous.keys) return previous
    }
    return waitingStatements(database, accountId, codec).associateBy { it.id }
}
