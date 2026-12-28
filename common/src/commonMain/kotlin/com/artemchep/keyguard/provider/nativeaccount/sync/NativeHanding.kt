package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetSmallHeldPayloads
import com.artemchep.keyguard.data.nativeaccount.GetSyncState
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.BundledIds
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.HandOverPlan
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectBytes
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.SliceBudget
import com.artemchep.keyguard.feature.nativeaccount.give.answers
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.give.forFormats
import com.artemchep.keyguard.feature.nativeaccount.give.planHandOver
import com.artemchep.keyguard.feature.nativeaccount.give.roomCandidates
import com.artemchep.keyguard.feature.nativeaccount.give.slice
import com.artemchep.keyguard.feature.nativeaccount.give.toBundles
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.session.SessionView
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlin.time.Instant

/**
 * What this device hands one peer, made under the lock from one state of the account
 * and the number of that state.
 *
 * @property lacking every ask this device would make of the peer now (`give.HandOver.lacking`).
 * @property peerShowsMore the peer's ends name something this device does not hold
 * (`give.HandOver.peerShowsMore`).
 */
@Suppress("LongParameterList") // What one hand-over is, as the module made it.
class NativeHandOverMade internal constructor(
    val bundles: List<Bundle>,
    val stateNumber: Long,
    val lacking: List<Ask> = emptyList(),
    val peerShowsMore: Boolean = true,
    /** The ids of what the bundles hold (`give.BundledIds`). */
    internal val ids: BundledIds = BundledIds(),
    /** Of [ids]' entries, those of a chain the plan walked; the rest answer asks. */
    internal val planned: Set<Id> = emptySet(),
    /**
     * The peer's asks it answers, or that a planned row answered already or answers in it
     * (`give.HandOver.answered`).
     */
    val answered: Set<Ask> = emptySet(),
    /**
     * The peer's asks a planned row of a later slice answers, by the row's place in the plan
     * (`give.HandOver.ahead`).
     */
    val ahead: Map<Ask, Int> = emptyMap(),
    /**
     * The bytes the bundles hand back in answer to the peer's asks: the headers, payloads
     * and statements asked for that they carry (what counts against the asker).
     */
    val answerBytes: Long = 0L,
    internal val owners: Map<PublicBytes, ULong> = emptyMap(),
) {
    private val rowsCarried by lazy(LazyThreadSafetyMode.NONE) { ids.entries.toHashSet() }
    private val payloadsCarried by lazy(LazyThreadSafetyMode.NONE) { ids.payloads.toHashSet() }
    private val statementsCarried by lazy(LazyThreadSafetyMode.NONE) { ids.statements.toHashSet() }

    /** The bundles carry what answers [ask]: the header as a row, the payload, or the statement. */
    internal fun carries(ask: Ask): Boolean = when (ask.kind) {
        AskKind.Header -> ask.entry in rowsCarried
        AskKind.Payload -> ask.entry in payloadsCarried
        AskKind.Statement -> ask.entry in statementsCarried
    }

    /** The statement asks the bundles carry: what this device asked the peer for in them. */
    internal val statementAsks: List<Id>
        get() = bundles.flatMap { it.asks }.filter { it.kind == AskKind.Statement }.map { it.entry }.distinct()

    /** The last ask for a header or a payload the bundles carry: where the plan's page of them ends. */
    internal val lastAsk: Ask?
        get() = bundles.flatMap { it.asks }.lastOrNull { it.kind != AskKind.Statement }

    /**
     * Records in [peerHas] what the bundles hold (`give.PeerHas`), called once they are given to
     * the stream: a planned row as a row, an answer to an ask and a header that came with an
     * entry by its id alone, each payload that went, and each statement; and each statement they
     * spared, which the next lists of the session leave out as though it went.
     */
    internal fun handedTo(peerHas: PeerHas) {
        ids.statements.forEach(peerHas::addStatement)
        ids.spared.forEach(peerHas::addSpared)
        ids.entries.forEach { if (it in planned) peerHas.addRow(it) else peerHas.addById(it) }
        ids.named.forEach(peerHas::addById)
        ids.payloads.forEach(peerHas::addPayload)
    }

    override fun toString(): String = "NativeHandOverMade(${bundles.size} bundles, state $stateNumber)"
}

/**
 * Raw chain reads under the vault lock. One instance per change shared across peers,
 * or one per receiving session across bundles. Visibility and cut-offs are always
 * recomputed by endsToward. An intervening change invalidates this snapshot.
 */
internal class NativeChangedChains(private val accountId: String) {
    private var number: Long? = null
    private var count: Long? = null
    private var device: Id? = null
    private var chains: List<ChainId>? = null
    private val ends = mutableMapOf<ChainId, List<Id>>()

    fun questions(
        store: NativeAccountStore,
        state: Long,
        headers: Long,
        appended: List<HeldHeader>?,
    ): GiveQuestions {
        check(store.accountId == accountId)
        val same = number == state && device == store.device
        if (same && appended != null && count == headers - appended.size) {
            if (appended.isNotEmpty()) extend(appended)
        } else {
            chains = null
            ends.clear()
        }
        number = state
        count = headers
        device = store.device
        return object : GiveQuestions by store {
            override fun chains(): List<ChainId> = chains ?: store.chains().also { chains = it }

            override fun countingEnds(chain: ChainId): List<Id> = ends.getOrPut(chain) { store.countingEnds(chain) }
        }
    }

    /** Only a straight, counting suffix can replace a cached tip. Reload any other changed chain. */
    private fun extend(appended: List<HeldHeader>) {
        val known = chains ?: return
        val byChain = appended.groupBy { it.header.chain }
        for ((chain, rows) in byChain) {
            val before = ends[chain]
            if (before == null && chain in known) continue
            var tip = before?.singleOrNull()
            val straight = before.orEmpty().size <= 1 && rows.all { held ->
                val next = held.facts?.verdict == EntryVerdict.Counts && held.header.prev == tip
                tip = held.header.id
                next
            }
            if (straight) ends[chain] = listOf(rows.last().header.id) else ends.remove(chain)
        }
        chains = (known + byChain.keys).distinct()
    }
}

/**
 * What a session is told of the account toward one peer, made under the lock ([NativeHanding.viewAt]):
 * the module's [view], whether this device keeps a room with the peer ([kept]), the state's
 * number it was made from, and the sync rules of its [accountType].
 */
internal class NativeSessionViewAt(
    val view: SessionView,
    val kept: Boolean,
    store: NativeAccountStore,
    private val peer: Id,
    val stateNumber: Long,
    private val headerCount: Long?,
) {
    val accountType = store.account.type
    private val accountId = store.accountId
    private val device = store.device

    // Saves and incoming headers need not raise stateNumber. Between changes
    // of that number headers can only accumulate. Discarding a copy and its
    // headers raises it, as does a statement changing any signature checks.
    fun localEnds(
        store: NativeAccountStore,
        toward: Id,
        current: GetSyncState,
    ): Ends? = view.ends.takeIf {
        stateNumber == current.stateNumber && headerCount == current.headers &&
            accountId == store.accountId && device == store.device && peer == toward
    }

    override fun toString(): String = "NativeSessionViewAt(kept=$kept, state $stateNumber)"
}

/**
 * A hand-over planned under the lock from one state of the account (`give.HandOverPlan`), with
 * that state's number: its slices are made from that state alone, and it is made again where
 * the state moved on.
 */
class NativeHandOverPlan internal constructor(
    val stateNumber: Long,
    internal val plan: HandOverPlan,
    /** The signer each statement the plan asks for is asked under (`NativeAsking.signers`). */
    internal val signers: Map<Id, Id> = emptyMap(),
) {
    /** A slice of it remains. */
    val hasMore: Boolean get() = plan.hasMore

    /** How many of its planned rows the slices made so far went through (`give.HandOverPlan.sliced`). */
    val sliced: Int get() = plan.sliced

    /**
     * How many of its asks for headers and payloads its first slice left out for want of room
     * (`give.HandOverPlan.asksLeft`).
     */
    val asksLeft: Int get() = plan.asksLeft

    /**
     * Records in [peerHas] what [made], a slice of this plan, holds, once it was given to the
     * stream ([NativeHandOverMade.handedTo]). After its last slice, where every slice was given
     * and every planned row went as a row, in their bundles or before (a slice leaves out a row
     * that went), a walk back stops at each end it walked from (`give.PeerHas`), with or without
     * the rows' payloads: a payload that comes later goes by the peer's ask. A plan with a slice
     * that was not given is dropped before this.
     */
    internal fun handed(
        made: NativeHandOverMade,
        peerHas: PeerHas,
    ) {
        made.handedTo(peerHas)
        if (!plan.hasMore && plan.planned.all(peerHas::hasRow)) {
            plan.walkedFrom.forEach(peerHas::addStop)
        }
    }

    override fun toString(): String = "NativeHandOverPlan($plan, state $stateNumber)"
}

/**
 * What a native account hands its peers, under the lock and by index: the session's view of the
 * account toward a peer, and the hand-overs. Every answer is the module's (`give`); this reads
 * the store and the bytes it holds.
 */
@Suppress("TooManyFunctions") // The view, the hand-overs and their checks, and what a peer was given or holds.
class NativeHanding(
    private val primitives: Primitives,
    /**
     * The vault's statement snapshots: a store made for a transaction the caller names takes the
     * account's statements from them, and publishes what it loads ([storeOf]).
     */
    private val snapshots: NativeStatementSnapshots? = null,
) {
    private val statementCodec = Statements(primitives)

    /**
     * The view of the account [accountId] toward [peer] (`session.SessionView`), inside the
     * caller's transaction: this device's ends toward it and their digest, and whether the peer
     * is an active device by this device's state while this device is one too. Null where the
     * account is gone. See [viewAt].
     */
    fun view(
        database: Database,
        accountId: String,
        peer: Id,
        now: Instant,
    ): SessionView? = viewAt(database, accountId, peer, now)?.view

    /**
     * [view], with whether this device may keep a room with [peer] ([keptPeers]), the
     * state's number it was made from, and the account type, inside the caller's
     * transaction. A peer that is not kept may still be active: leaving the rooms is not being
     * removed (`session.CloseWhy.Removed` is for a peer that is not active).
     */
    internal fun viewAt(
        database: Database,
        accountId: String,
        peer: Id,
        now: Instant,
        changed: NativeChangedChains? = null,
        appended: List<HeldHeader>? = emptyList(),
        /** The caller's transaction, which a store of it shares the statements in ([storeOf]). */
        transaction: TransactionCallbacks? = null,
    ): NativeSessionViewAt? {
        val store = storeOf(database, accountId, transaction) ?: return null
        val giverState = store.giverState()
        val state = giverState.state
        val me = store.device
        val active = me != null && peer != me && state.isActive(me) && state.isActive(peer)
        val current = store.syncState()
        val number = current.stateNumber
        val count = current.headers.takeIf { active }
        val questions = count?.let { changed?.questions(store, number, it, appended) } ?: store
        val ends = endsToward(questions, peer, giverState)
        val kept = active && peer in keptPeers(database, store, now)
        return NativeSessionViewAt(
            view = SessionView(peerActive = active, ends = ends, digest = ends.digest(primitives)),
            kept = kept,
            store = store,
            peer = peer,
            stateNumber = number,
            headerCount = count,
        )
    }

    /** The number of the state of the account [accountId], inside the caller's transaction; null where it is gone. */
    internal fun stateNumber(
        database: Database,
        accountId: String,
    ): Long? = storeOf(database, accountId)?.stateNumber()

    /**
     * Plans what this device hands [peer] of the account [accountId], inside the caller's
     * transaction (`give.planHandOver`): with the peer's [peerEnds], what this device [asked]
     * already, and none of what the peer has in this session, [peerHas]; what the peer handed
     * that this build cannot read, [waiting], is neither what it shows more of nor asked for.
     * Null where the account is gone. Each name record and recovery box the peer may be given is
     * in its first slice. A device below the account's minimum version hands
     * nothing: the module decides it by the state now (`give.PeerView.serves`).
     *
     * With [asks], it asks the peer for the statements this device lacks: those of a signer whose row
     * in [peerEnds] differs, all while they are not known; every one of them open, and those due at
     * [now] sent. The rows of [peerEnds] are kept as the peer's latest ([NativeStatementAsks.shown]).
     * Its asks for headers and payloads start after [askedTo], the last one sent the peer; with none,
     * at the one at [askStart], modulo their count (`give.planHandOver`). [previous] is the view this
     * session was last told under the vault lock.
     */
    @Suppress("LongParameterList") // The peer, what it showed and has, what was asked of it, and the asks.
    internal fun plan(
        database: Database,
        accountId: String,
        peer: Id,
        peerEnds: Ends?,
        asked: Set<Ask>,
        peerHas: PeerHas,
        waiting: Set<Id> = emptySet(),
        asks: NativeStatementAsks? = null,
        now: Long = 0L,
        askedTo: Ask? = null,
        askStart: Int = 0,
        previous: NativeSessionViewAt? = null,
        deferPeerRepair: Boolean = false,
        peerMatchedLocalEnds: Boolean = false,
        startSmall: Boolean = false,
        store: NativeAccountStore? = storeOf(database, accountId),
    ): NativeHandOverPlan? {
        if (store == null) return null
        check(store.accountId == accountId)
        val current = store.syncState()
        val giverState = store.giverState()
        val asking = asks?.let {
            peerEnds?.let { ends -> asks.shown(accountId, peer, ends.statements, giverState.statementRows) }
            val inbox = waitingStatements(database, accountId, statementCodec)
            asks.prepare(accountId, giverState, inbox)
                ?.toward(peer, now, peerRows = peerEnds?.statements, limit = Int.MAX_VALUE)
        } ?: NativeAsking.None
        val plan = planHandOver(
            store,
            peer,
            peerEnds,
            asked,
            peerHas = peerHas,
            waiting = waiting,
            giverState = giverState,
            statementAsks = asking.asks,
            askedTo = askedTo,
            askStart = askStart,
            localEnds = previous?.localEnds(store, peer, current),
            deferPeerRepair = deferPeerRepair,
            peerMatchedLocalEnds = peerMatchedLocalEnds,
            smallFirst = if (startSmall) {
                { id ->
                    val length = database.nativePayloadQueries.getLengthByEntryId(accountId, id.toByteArray())
                        .executeAsOneOrNull() ?: 0L
                    length <= SMALL_PAYLOAD_BYTES
                }
            } else {
                null
            },
        )
        return NativeHandOverPlan(current.stateNumber, plan, asking.signers)
    }

    /**
     * The next slice of [plan], inside the caller's transaction, as bundles of the bytes the
     * store holds (`give.slice`, then `give.toBundles`): at most [limit] planned rows, but those
     * [peerHas] leaves out, bringing at most [headerLimit] headers with them, and the answers to
     * [peerAsks] that fit [answersLeft] bytes. Its own asks at most [askRoom], what
     * the session may still keep open (`session.Session.askRoom`). Null where the account is gone or
     * [plan] is not of its state now ([isCurrent]): a slice is made only from the state its plan
     * was.
     */
    @Suppress("LongParameterList") // The plan, its slice's bounds, what the peer asked and has.
    fun slice(
        database: Database,
        accountId: String,
        plan: NativeHandOverPlan,
        limit: Int,
        peerAsks: List<Ask>,
        peerHas: PeerHas,
        headerLimit: Int = NATIVE_SLICE_HEADERS,
        answersLeft: Long = Long.MAX_VALUE,
        askRoom: Int = Int.MAX_VALUE,
        paddedBytes: Int? = null,
        transaction: TransactionCallbacks? = null,
    ): NativeHandOverMade? {
        val store = storeOf(database, accountId, transaction) ?: return null
        return slice(database, store, plan, limit, peerAsks, peerHas, headerLimit, answersLeft, askRoom, paddedBytes)
    }

    /**
     * Plan, trim the outbox and slice with one store inside the same transaction. A statement
     * with a row toward the peer still to be left goes in the slice that can spare what the
     * peer's ends prove it holds (`give.HandOverPlan.narrowsStatements`), as it would without the
     * proof: its row goes once it was written. So does a statement the peer asked for, of
     * [pending], every ask of the peer's the session holds, tried or not: the ask is answered
     * with nothing more sent.
     */
    @Suppress("LongParameterList")
    internal fun slice(
        database: Database,
        store: NativeAccountStore,
        plan: NativeHandOverPlan,
        limit: Int,
        peerAsks: List<Ask>,
        peerHas: PeerHas,
        headerLimit: Int = NATIVE_SLICE_HEADERS,
        answersLeft: Long,
        askRoom: Int,
        paddedBytes: Int?,
        formats: List<ULong>? = null,
        pending: Sequence<Ask> = emptySequence(),
    ): NativeHandOverMade? {
        if (!isCurrent(store, plan)) return null
        val answers = AnswerSizes(store, plan.plan.peer, peerHas)
        val asks = answers.admitted(peerAsks, answersLeft)
        val small = store.prefetch(plan, peerHas, minOf(limit, headerLimit, NATIVE_SLICE_ROWS))
        val bytes = bytesOf(store, small)
        val questions = if (small.isEmpty()) {
            store
        } else {
            object : GiveQuestions by store {
                override fun payload(entry: Id): PayloadState =
                    if (entry in small) PayloadState.Held else store.payload(entry)
            }
        }
        val queued = if (plan.plan.narrowsStatements) {
            val asked = pending.filter { it.kind == AskKind.Statement }.map { it.entry }
            NativeOutbox(database, store.accountId).rows(plan.plan.peer).statements.toHashSet().apply { addAll(asked) }
        } else {
            emptySet()
        }
        val slice = plan.plan.slice(
            questions, limit, asks, peerHas, headerLimit, store.giverState(), askRoom,
            budget = paddedBytes?.let { SliceBudget(bytes, it) },
            keep = queued,
        )
        val ids = BundledIds()
        val owners = mutableMapOf<PublicBytes, ULong>()
        val allowed = if (formats != null && !formats.containsAll(AccountFormats.Current.readable)) {
            slice.forFormats(formats, bytes, store::nameFormat, owners)
        } else {
            slice
        }
        val bundles = allowed.toBundles(bytes, ids)
        // A slice that spares a statement it holds is not split: each bundle ends no later than without the proof.
        val spares = allowed.spared.any { bytes.statementSize(it) != null }
        val carried = ids.answers(slice.answered)
        val answerBytes = answers.of(carried.intersect(asks.toSet()))
        return NativeHandOverMade(
            bundles = if (paddedBytes == null || spares) bundles else bundles.smallChangesFirst(),
            stateNumber = plan.stateNumber,
            lacking = slice.lacking,
            peerShowsMore = slice.peerShowsMore,
            ids = ids,
            planned = plan.plan.planned,
            answered = if (allowed === slice) slice.answered else carried,
            ahead = slice.ahead,
            answerBytes = answerBytes,
            owners = owners,
        )
    }

    /** Between slices, both the state number and the statements must still match [plan]. */
    fun isCurrent(
        database: Database,
        accountId: String,
        plan: NativeHandOverPlan,
        transaction: TransactionCallbacks? = null,
    ): Boolean {
        val store = storeOf(database, accountId, transaction) ?: return false
        return isCurrent(store, plan)
    }

    /**
     * Both checks, also where [store] took the vault's snapshot: the number, and the statements'
     * ids against the plan's basis. A snapshot gives the statements without a load; a plan of
     * another state, of the same number after a rollback or of another account, still fails the
     * second check, and the caller plans again.
     */
    internal fun isCurrent(
        store: NativeAccountStore,
        plan: NativeHandOverPlan,
    ): Boolean = store.stateNumber() == plan.stateNumber && plan.plan.basis.isCurrent(store.statements())

    /**
     * [ids] were written to the stream of [peer]: they are left to [peer] in the mailbox no more.
     * Inside the caller's transaction.
     */
    internal fun handedOn(
        database: Database,
        accountId: String,
        peer: Id,
        ids: NativeOutboxIds,
    ) {
        if (ids.isEmpty) return
        NativeOutbox(database, accountId).remove(peer, ids)
    }

    /**
     * Of what is still to be left to [peer] in the mailbox, what the [ends] it showed say it
     * holds goes, inside the caller's transaction, with [plan], made against those ends: an
     * entry the plan does not hand it (the peer holds it, may not have it, or this session gave
     * it); a statement the device no longer holds, or one of a person whose row of the ends, its
     * count and digest with it, is this device's. It reads no chain: the plan walked them. A row
     * of [given], what this session gave its writer that is not written yet, stays.
     */
    internal fun dropShownHeld(
        database: Database,
        store: NativeAccountStore,
        peer: Id,
        ends: Ends,
        plan: NativeHandOverPlan,
        given: Set<Id> = emptySet(),
    ) {
        // A build below the account's minimum version planned nothing: its rows stay as they are.
        if (store.isBelowMinimum()) return
        val outbox = NativeOutbox(database, store.accountId)
        val rows = outbox.rows(peer)
        if (rows.isEmpty) return
        val giverState = store.giverState()
        val held = giverState.statements.statements
        val mine = giverState.statementRows
        val statements = rows.statements.filter { id ->
            if (id in given) return@filter false
            val by = held[id]?.by ?: return@filter true
            ends.statements[by] == mine[by]
        }
        // A deferred chain was never walked. Absence from this plan says nothing about
        // those rows. The comparison after the wait will trim the outbox normally.
        val entries = if (plan.plan.deferredPeerChains) {
            emptyList()
        } else {
            rows.entries.filter { it !in plan.plan.planned && it !in given }
        }
        outbox.remove(peer, NativeOutboxIds(statements, entries))
    }

    /**
     * A store of the account [accountId], or null where it is gone. With [transaction], the one
     * the store lives in, it takes the statements from the vault's snapshots and publishes what
     * it loads once that commits ([NativeStatementSnapshots]); without it, it loads them.
     */
    internal fun storeOf(
        database: Database,
        accountId: String,
        transaction: TransactionCallbacks? = null,
    ): NativeAccountStore? {
        val token = database.nativeAccountToken(accountId)
            ?: return null
        val shared = transaction?.let { snapshots?.within(it) }
        return NativeAccountStore(database, token, primitives, shared = shared)
    }

    // Only look ahead within this slice. The protocol still chooses which bytes may
    // go to the peer. Oversized, missing and named rows are read individually.
    private fun NativeAccountStore.prefetch(
        plan: NativeHandOverPlan,
        peerHas: PeerHas,
        limit: Int,
    ): Map<Id, GetSmallHeldPayloads> {
        val first = plan.sliced
        val rows = plan.plan.rows
        val count = minOf(limit, rows.size - first)
        if (count < 2) return emptyMap()
        val wanted = rows.subList(first, first + count).filterNot { peerHas.hasRow(it) || peerHas.hasPayload(it) }
        return if (wanted.size > 1) smallHeldPayloads(wanted) else emptyMap()
    }

    private fun bytesOf(
        store: NativeAccountStore,
        small: Map<Id, GetSmallHeldPayloads>,
    ) = object : ObjectBytes {
        /** The `deviceAdd` beside every row of a chain is one statement: read once. */
        private val statements = HashMap<Id, PublicBytes?>()

        override fun statement(id: Id): PublicBytes? = statements.getOrPut(id) {
            store.statementBytes(id)?.let(::PublicBytes)
        }

        /** The sizes of the statements whose bytes are not read: those spared, which stay out. */
        private val sizes = HashMap<Id, Int?>()

        override fun statementSize(id: Id): Int? =
            statements[id]?.size ?: sizes.getOrPut(id) { store.statementSize(id) }

        // Reuse the bytes read while fitting the opening messages. This cache
        // belongs to one slice and never outlives its transaction.
        private val headers = HashMap<Id, PublicBytes?>()
        private val payloads = HashMap<Id, PublicBytes?>()

        override fun header(id: Id): PublicBytes? = headers.getOrPut(id) {
            (small[id]?.bytes ?: store.headerBytes(id))?.let(::PublicBytes)
        }

        override fun payload(id: Id): PublicBytes? = payloads.getOrPut(id) {
            (small[id]?.payload ?: store.payloadBytes(id))?.let(::PublicBytes)
        }

        override fun vaultIcon(): PublicBytes? = store.vaultIcons.record()

        override fun nameRecord(person: Id): PublicBytes? = store.nameRecordBytes(person)?.let(::PublicBytes)

        override fun recoveryBox(person: Id): PublicBytes? = store.recoveryBoxBytes(person)?.let(::PublicBytes)
    }
}

// Let a small change commit before the records. Keep them in the same turn, so
// they never queue behind a backlog. Leave statement and large transfers intact.
private fun List<Bundle>.smallChangesFirst(): List<Bundle> {
    val bundle = singleOrNull() ?: return this
    val entriesOnly = bundle.entries.isNotEmpty() && bundle.statements.isEmpty() && bundle.payloads.isEmpty()
    val records = bundle.names.isNotEmpty() || bundle.icons.isNotEmpty() || bundle.boxes.isNotEmpty()
    val bytes = bundle.entries.sumOf { it.header.size.toLong() + (it.payload?.size ?: 0) }
    return if (entriesOnly && records && bytes <= SMALL_PAYLOAD_BYTES) {
        listOf(
            bundle.copy(names = emptyList(), icons = emptyList(), boxes = emptyList()),
            Bundle(names = bundle.names, icons = bundle.icons, boxes = bundle.boxes),
        )
    } else {
        this
    }
}

// Leave space in the first frame for a writer registration, a name and a recovery box.
private const val SMALL_PAYLOAD_BYTES = 12 * 1024L

/**
 * What the answers to the asks of [peer] take of its share. Admission and charging agree even when
 * an owed row repeats a known deviceAdd. A payload or statement already sent on this stream costs
 * no room, and a statement that several asks bring ([PeerView.answerOf]) counts once.
 */
private class AnswerSizes(
    private val store: NativeAccountStore,
    peer: Id,
    private val peerHas: PeerHas,
) {
    private val view by lazy(LazyThreadSafetyMode.NONE) { PeerView(store.giverState(), peer) }

    /** Admit [asks] in order within [left] bytes. The hand-over still sends everything it owes. */
    fun admitted(
        asks: List<Ask>,
        left: Long,
    ): List<Ask> {
        if (left == Long.MAX_VALUE) return asks
        var room = left
        val counted = HashSet<Ask>()
        return asks.filter { ask ->
            val answer = objectsOf(ask) - counted
            val bytes = answer.sumOf(::size)
            (bytes <= room).also { fits ->
                if (fits) {
                    room -= bytes
                    counted += answer
                }
            }
        }
    }

    /** The bytes of the answers to [asks]. */
    fun of(asks: Collection<Ask>): Long = asks.flatMapTo(HashSet(), ::objectsOf).sumOf(::size)

    /** Each object that answers [ask], as an ask for it alone. */
    private fun objectsOf(ask: Ask): List<Ask> =
        if (ask.kind == AskKind.Statement) view.answerOf(ask.entry).map { ask.copy(entry = it) } else listOf(ask)

    private fun size(answer: Ask): Long {
        val id = answer.entry
        val bytes = when (answer.kind) {
            AskKind.Header -> store.headerBytes(id)
            AskKind.Payload -> if (peerHas.hasPayload(id)) null else store.payloadBytes(id)
            AskKind.Statement -> if (peerHas.hasStatement(id)) null else store.statementBytes(id)
        }
        return bytes?.size?.toLong() ?: 0L
    }
}

/** The devices active by the state of [store]'s account: this device's own too, where it is. */
internal fun activeDevices(store: NativeAccountStore): Set<Id> =
    store.giverState().state.devices.filterValues { it.active }.keys

/** The people active by the state of [store]'s account: what a pairing that adds a person listens for. */
internal fun activePeople(store: NativeAccountStore): Set<Id> = store.giverState().state.people.filterValues { it }.keys

/**
 * The devices this device may keep a room with, by the module's `give.roomCandidates`: every
 * candidate, also past the limit of rooms, which the link keeps by turns; none once it has
 * stopped, and only devices active by its state. A session with any other device is closed.
 */
internal fun keptPeers(
    database: Database,
    store: NativeAccountStore,
    now: Instant,
): Set<Id> {
    val giverState = store.giverState()
    // Read at once: the rule asks it of each active device, again as it sorts them.
    val lastMet = NativePeers(database, store.accountId).lastMetOfActive(giverState)
    return roomCandidates(giverState, lastMet, now.toEpochMilliseconds()).devices.toSet()
}
