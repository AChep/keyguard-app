package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.raisedMinimum
import com.artemchep.keyguard.feature.nativeaccount.chain.CutOffs
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementRow
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState

// A hand-over planned cheaply, and made and given to the stream a slice at a time: the
// app's choice.

/**
 * What this device handed one peer, or was handed by it, in one session (the app's choice): ids
 * only, kept as long as the session and never stored, and each fact apart, only as it was seen.
 * What the peer asks for by id is answered whatever this says.
 *
 * - **Rows:** an entry that went as a row of its chain: given by this device as a planned row of
 *   a slice, or handed by the peer as a row this device never asked it for in the session. A
 *   planned row is left out where it is one of these, whatever became of its payload: a payload
 *   that reaches this device later goes to the peer by the peer's ask.
 * - **By id:** a header that went by its id alone, either way: it came with an entry, or it
 *   answered an ask. A header that would come with an entry is left out where it is one of
 *   these or of the rows; a planned row never is.
 * - **Payloads:** an entry whose payload went, either way, with its row or alone. A row goes
 *   without a payload of these, and an ask for one is answered with nothing sent.
 * - **Statements:** a statement that went, either way, a `deviceAdd` beside a row included. It is
 *   not handed again: also a removal the peer handed, whose bytes it holds.
 * - **Spared:** a statement left out of a bundle because the peer's row proved it holds it, where
 *   the list before would have handed it ([HandOver.spared]). The next lists of the session leave
 *   it out as one that went. It is no statement that went: an ask for it is answered, and nothing
 *   else of the session or the outbox reads it. A statement is one of these or a statement that
 *   went, never both, so that [size] counts it once.
 * - **Stops:** where a walk back stops, as at an entry the peer's ends show: an entry the peer
 *   handed as a row, and a chain end a plan of this device walked from once every slice of that
 *   plan was given and every planned row went as a row, with its payload or without. A private
 *   writer's previous tip also qualifies if both devices agreed on it in this session. A row given
 *   by a plan that was dropped is not one: the next plan walks through it.
 */
@Suppress("TooManyFunctions") // An add and a question for each fact a session records.
class PeerHas {
    private val rows = HashSet<Id>()
    private val byId = HashSet<Id>()
    private val payloads = HashSet<Id>()
    private val statements = HashSet<Id>()
    private val spared = HashSet<Id>()
    private val stops = HashSet<Id>()

    /** How many ids it holds, each fact counted apart. */
    val size: Int get() = rows.size + byId.size + payloads.size + statements.size + spared.size + stops.size

    /** The entry [id] went as a row of its chain. */
    fun addRow(id: Id) {
        rows += id
    }

    /** The header [id] went by its id alone: it came with an entry, or answered an ask. */
    fun addById(id: Id) {
        byId += id
    }

    /** The payload of the entry [id] went, with its row or alone. */
    fun addPayload(id: Id) {
        payloads += id
    }

    /** The statement [id] went: spared no more, so that [size] counts it once. */
    fun addStatement(id: Id) {
        statements += id
        spared -= id
    }

    /** The statement [id] was spared: see [PeerHas]. One that went, beside a row too, stays one that went. */
    fun addSpared(id: Id) {
        if (id !in statements) spared += id
    }

    /** A walk back stops at the entry [id]: see [PeerHas]. */
    fun addStop(id: Id) {
        stops += id
    }

    /** The entry [id] went as a row of its chain. */
    fun hasRow(id: Id): Boolean = id in rows

    /** The payload of [id] went. */
    fun hasPayload(id: Id): Boolean = id in payloads

    /** The header [id] went in any way: as a row, or by its id alone. */
    fun hasHeader(id: Id): Boolean = id in rows || id in byId

    /** The statement [id] went. */
    fun hasStatement(id: Id): Boolean = id in statements

    /** The statement [id] was spared: a list leaves it out as one that went, an answer does not. */
    fun wasSpared(id: Id): Boolean = id in spared

    /** A walk back along a chain stops at [id]. */
    fun stopsWalk(id: Id): Boolean = id in stops
}

/**
 * A hand-over planned: what [handOver] works out, but of the chains only the ids of the rows,
 * in the session's order, by the same walks. Its [slice]s, one after the other, are the
 * hand-over: each made from the state the plan was made from ([basis]; the app checks its own
 * number of the state too), and given to the stream only while that is the state.
 *
 * @property rows the entries to hand, in order.
 * @property walkedFrom the chain ends its walks started from: once every slice of it was given
 * and every planned row went as a row, a walk back stops at each of them ([PeerHas]).
 * @property lacking every ask this device would make of the peer now (`HandOver.lacking`).
 * @property peerShowsMore as `HandOver.peerShowsMore`.
 * @property statementAsks the statement asks it sends ([StatementAsks.due]), [STATEMENT_ASKS_LIMIT]
 * a slice, in the order it asks: also in slices with no row.
 */
@Suppress("LongParameterList") // What a plan holds of each part of a hand-over.
class HandOverPlan internal constructor(
    val basis: Basis,
    val host: Id,
    val peer: Id,
    internal val active: Boolean,
    internal val known: Ends?,
    internal val myEnds: Ends,
    val rows: List<Id>,
    val walkedFrom: List<Id>,
    val lacking: List<Ask>,
    internal val asks: List<Ask>,
    internal val names: List<Id>,
    internal val boxes: List<Id>,
    val peerShowsMore: Boolean,
    internal val statementAsks: List<Ask> = emptyList(),
    /** The live session owes another plan. No walk or stop was recorded for these chains. */
    val deferredPeerChains: Boolean = false,
    internal val deferredStatements: Boolean = false,
    private val repairing: Set<ChainId> = emptySet(),
) {
    /** This walk includes history behind an unfamiliar tip after the bounded wait. */
    val repairingChains: Boolean get() = repairing.isNotEmpty()

    /** A late arrival or a new peer view can make the rest of an unconfirmed walk obsolete. */
    fun repairChanged(
        local: Ends,
        remote: Ends?,
    ): Boolean = repairing.any { chain ->
        myEnds.chains[chain] != local.chains[chain] || known?.chains?.get(chain) != remote?.chains?.get(chain)
    }

    /** Keep the live session pending until another comparison or the repair deadline. */
    val deferredRepair: Boolean get() = deferredPeerChains || deferredStatements

    /**
     * The next slice spares, of the differing statement lists, what the peer's ends prove it holds
     * ([slice], `keep`): it is the first, toward an active peer whose ends are known, and no
     * statement waits.
     */
    val narrowsStatements: Boolean get() = slices == 0 && active && known != null && !deferredStatements

    /** The place of each of [rows] in it. */
    private val places: Map<Id, Int> = HashMap<Id, Int>(rows.size * 2).also { places ->
        rows.forEachIndexed { index, id -> places.getOrPut(id) { index } }
    }

    /** [rows], as a set. */
    val planned: Set<Id> = places.keys

    /** The place in [rows] the next slice starts at. */
    internal var next: Int = 0

    /** How many of [rows] the slices made so far went through: a row at a place below it went, or was left out. */
    val sliced: Int get() = next

    /** The place of [id] in [rows]; null where it is not planned. */
    internal fun placeOf(id: Id): Int? = places[id]

    /** The slices made of it. */
    internal var slices: Int = 0

    /** How many of [statementAsks] the slices made so far sent. */
    internal var statementAsksSent: Int = 0

    /**
     * The next page of [statementAsks], at most [room] of them: the slice made now sends it.
     * Where [room] cuts it short, this plan sends no more of them: a later plan does.
     */
    internal fun nextStatementAsks(room: Int): List<Ask> {
        val count = minOf(STATEMENT_ASKS_LIMIT, statementAsks.size - statementAsksSent)
        val page = statementAsks.subList(statementAsksSent, statementAsksSent + minOf(count, room.coerceAtLeast(0)))
        statementAsksSent = if (page.size < count) statementAsks.size else statementAsksSent + count
        return page.toList()
    }

    /**
     * The page of [asks] the first slice sends: as many as fit [room], less the room this plan's
     * statement asks take. The session keeps no more open, and no later slice of the plan finds
     * more room: the rest wait for a plan made once answers came, or for the next session.
     */
    internal fun asksPage(room: Int): List<Ask> = asks.take((room - statementAsks.size).coerceAtLeast(0))
        .also { asksLeft = asks.size - it.size }

    /**
     * How many of its asks for headers and payloads its first slice left out for want of room
     * ([asksPage]): none before that slice is made. The app ends a session that keeps them waiting.
     */
    var asksLeft: Int = 0
        private set

    /** The statements the slices made so far hold. */
    internal val statementsGiven: MutableSet<Id> = HashSet()

    /** The headers that came with a row of the slices made so far: each comes once in a plan. */
    internal val namedGiven: MutableSet<Id> = HashSet()

    /** A slice remains: none was made yet, or planned rows or statement asks are left. */
    val hasMore: Boolean get() = slices == 0 || next < rows.size || statementAsksSent < statementAsks.size

    override fun toString(): String = "HandOverPlan(${rows.size} rows, at $next, ${lacking.size} asks)"
}

/**
 * Plans what this device hands [peer] (see [handOver]), and holds none of [peerHas]: a walk
 * back stops at an id of it as at one the peer's ends show, and no row of such an id is
 * planned. A short walk back to a known end reads headers by id. Longer walks
 * use [GiveQuestions.links] where the app answers it. [giverState] as in [endsToward].
 *
 * [localEnds] may reuse this device's own ends toward this peer. The caller must check
 * the account, both devices and the revision of the snapshot they came from. Set
 * [peerMatchedLocalEnds] only if this peer showed those same ends immediately before
 * its latest change on this connection.
 *
 * [deferPeerRepair] lets a live session wait briefly for a new chain or statement
 * tip before returning old history. Where [HandOverPlan.deferredRepair] is true,
 * keep the hand-over pending and plan again without deferral by a fixed deadline.
 * [smallFirst] can select a first row from another chain for a short connection.
 * The order within each chain and the set of entries owed stay the same.
 *
 * [statementAsks] are the statements it asks the peer for: each of [StatementAsks.lacking] is
 * open in [HandOverPlan.lacking], and the slices send [StatementAsks.due], but those [asked]
 * already and those of [waiting].
 *
 * Its asks for headers and payloads ([HandOverPlan.asks]) are in their order, of kind, then of
 * id, from the first after [askedTo] on, then those before it: where the asks one session keeps
 * open cannot hold them all, the next goes on from where the last one stopped. Where [askedTo]
 * is null, they start at the ask at [askStart], modulo their count: an app that draws it lets
 * each restart start elsewhere. Whatever the device holds in a private part, the order is the
 * same.
 */
@Suppress("LongParameterList") // The peer, what it showed and asked, and what it was handed, has and handed that waits.
fun planHandOver(
    questions: GiveQuestions,
    peer: Id,
    peerEnds: Ends?,
    asked: Set<Ask> = emptySet(),
    peerHas: PeerHas? = null,
    waiting: Set<Id> = emptySet(),
    giverState: GiverState = questions.giverState(),
    statementAsks: StatementAsks = StatementAsks.None,
    askedTo: Ask? = null,
    askStart: Int = 0,
    localEnds: Ends? = null,
    deferPeerRepair: Boolean = false,
    peerMatchedLocalEnds: Boolean = false,
    smallFirst: ((Id) -> Boolean)? = null,
): HandOverPlan {
    val statements = giverState.statements
    val view = PeerView(giverState, peer)
    if (!view.isActive) {
        val empty = emptyList<Nothing>()
        return HandOverPlan(
            basis = Basis.of(statements),
            host = statements.account.host,
            peer = peer,
            active = false,
            known = peerEnds,
            myEnds = Ends.None,
            rows = empty,
            walkedFrom = empty,
            lacking = empty,
            asks = empty,
            names = empty,
            boxes = empty,
            peerShowsMore = false,
        )
    }
    val cached = localEnds?.takeIf {
        it.statements == giverState.statementRows && it.chains.keys.all(view::mayHand)
    }
    val mine = cached ?: endsToward(questions, peer, giverState)
    val matched = peerMatchedLocalEnds && cached != null && peerEnds?.statements == mine.statements
    return Handing(questions, view, peerEnds, mine, peerHas, deferPeerRepair && peerEnds != null, matched)
        .plan(asked, waiting, statementAsks, askedTo, askStart, smallFirst)
}

/** The order of a plan's asks: by kind, then by id. */
private val askOrder: Comparator<Ask> = compareBy<Ask> { it.kind }.thenBy { it.entry }

/**
 * These asks, in [askOrder], from the first after [from] on, then those before it; where [from]
 * is null, from the one at [start], modulo their count.
 */
private fun List<Ask>.after(
    from: Ask?,
    start: Int,
): List<Ask> {
    if (isEmpty()) return this
    val at = if (from == null) start.mod(size) else indexOfFirst { askOrder.compare(it, from) > 0 }
    return if (at <= 0) this else subList(at, size) + subList(0, at)
}

/**
 * What a bounded walk owes a peer ([owedRows]): the rows in a session's order, at most the
 * limit; the chains further behind than the limit, which go by session; and whether the walks
 * stopped at the limit, with more found or chains not walked.
 */
internal class OwedRows(
    val rows: List<Id>,
    val behind: List<ChainId>,
    val more: Boolean,
)

/**
 * The rows [peer] lacks by [peerEnds], each chain's walk bounded by [limit] ([OwedRows]): what
 * [planHandOver] plans of the chains, where every walk is that short, and nothing else of it.
 * Nothing where the peer is not an active device by this device's state. [giverState] as in
 * [endsToward].
 */
internal fun owedRows(
    questions: GiveQuestions,
    peer: Id,
    peerEnds: Ends,
    limit: Int,
    giverState: GiverState = questions.giverState(),
): OwedRows {
    val view = PeerView(giverState, peer)
    if (!view.isActive) return OwedRows(emptyList(), emptyList(), more = false)
    return Handing(questions, view, peerEnds, endsToward(questions, peer, giverState), peerHas = null)
        .owedRows(limit)
}

/**
 * The next slice of [this] plan, made from the state [questions] answer, which must be the one
 * the plan was made from: the next [limit] planned rows that [peerHas] does not leave out, each
 * as [handOver] makes it (its payload, its `deviceAdd`, the headers that come with it, but those
 * planned, given with an earlier row of the plan or that [peerHas] holds, and its writer), and
 * the answers to [peerAsks]. The first slice also holds the plan's asks, name records,
 * recovery boxes and, unless statements are deferred, the shared icon. Each slice holds
 * the next page of its statement asks ([HandOverPlan.statementAsks]).
 * It takes no more rows once its rows bring [headerLimit] headers, the last one with as many of
 * those as are left: a bound on what one slice reads.
 *
 * Its asks are at most [askRoom], what the session may still keep open: the first slice holds
 * as many of the plan's asks as fit beside all of its statement asks, and the rest of them are
 * not sent by this plan ([HandOverPlan.asksPage]); a page of statement asks the room cuts short
 * is the last of this plan's.
 *
 * Of [peerAsks], [HandOver.answered] says which it answers: a header that goes as a row of this
 * slice or as an answer, or a planned row that went as a row already; a payload that goes with
 * a row of this slice or alone, or one [peerHas] holds, which is not sent again; a statement
 * that goes in this slice, or went to the peer before. [HandOver.ahead]
 * says which a planned row of a later slice answers, with its place in the plan: that row
 * carries it, and it does not go now. The rest it cannot answer now.
 *
 * With known ends the first slice holds the differing statement lists, or the run of host purges
 * that alone tells the two sides apart ([GiverState.sessionPurgeDelta]). Of the lists, the
 * statements the peer's row of their signer proves it holds ([GiverState.provenHeld]) are spared
 * ([HandOver.spared]). They count towards [budget] and the bundle boundaries in [toBundles]
 * even though they are not sent. Each of [keep] goes whatever
 * the row proves, and an answer always goes. While waiting for a statement tip it still sends
 * removals. With unknown ends each slice sends the removals its objects need. A statement a slice
 * of [peerHas]'s session spared ([PeerHas.wasSpared]) is left out of each of these lists, as one
 * that went; an ask for it is still answered. Explicit answers can go in any slice.
 * A bundle names only removals of its own writers and the host ([toBundles]).
 *
 * [giverState] as in [endsToward]: of the state [questions] answer now, never one kept from the
 * plan's.
 */
fun HandOverPlan.slice(
    questions: GiveQuestions,
    limit: Int = Int.MAX_VALUE,
    peerAsks: List<Ask> = emptyList(),
    peerHas: PeerHas? = null,
    headerLimit: Int = Int.MAX_VALUE,
    giverState: GiverState = questions.giverState(),
    askRoom: Int = Int.MAX_VALUE,
    budget: SliceBudget? = null,
    keep: Set<Id> = emptySet(),
): HandOver {
    require(limit > 0 && headerLimit > 0) { "A slice holds at least one row." }
    val statements = giverState.statements
    check(basis.isCurrent(statements)) { "A slice is made from the state its plan was made from." }
    val first = slices == 0
    slices += 1
    val view = PeerView(giverState, peer)
    if (!active || !view.isActive) {
        next = rows.size
        statementAsksSent = statementAsks.size
        val empty = emptyList<Nothing>()
        return HandOver(basis, host, empty, empty, empty, empty, emptyMap(), emptyMap())
    }
    return Handing(questions, view, known, myEnds, peerHas, keep = keep)
        .slice(this, first, limit, peerAsks, headerLimit, askRoom, budget)
}

/**
 * The statements the peer of [view] lacks by its ends [peerEnds] (null while they are not known):
 * of each person whose row of [myEnds] and of the peer's differ, in its tips, its count or its
 * digest, those the peer's ends do not show (an end does not show what lies behind it: equal
 * tips over a missing statement show in the count and the digest); and, while its ends are not
 * known, each removal of [removals], and the grants that go before one ([PeerView.grantsBefore]).
 * A removal of a person whose rows are equal is not: the peer holds it. Only what
 * [PeerView.mayHand] allows; in a session's order ([sessionOrder]).
 */
internal fun lackingStatements(
    view: PeerView,
    myEnds: Map<Id, StatementRow>,
    peerEnds: Ends?,
    removals: Map<Id, List<Id>>,
): List<Id> {
    val theirs = peerEnds ?: Ends.None
    val shown = theirs.statements.values.flatMapTo(HashSet()) { it.tips }
    val differ = (myEnds.keys + theirs.statements.keys)
        .filter { peerEnds != null && myEnds[it] != theirs.statements[it] }
        .toSet()
    // Once the ends are known, a removal is owed only where its signer's rows differ: [differ] has it.
    val removed = if (peerEnds == null) removals.values.flatten().toSet() else emptySet()
    val named = removed + view.grantsBefore(removed)
    return view.statements.statements.values
        .filter { (it.by in differ || it.id in named) && it.id !in shown && view.mayHand(it) }
        .sortedWith(view.order)
        .map { it.id }
}

/**
 * The order statements go in: the host's first, then
 * each person's, removals first, then minimum increases in ascending order, then by `n` and id.
 * Each of [grantsFirst], a grant by id, goes as a removal of the `n` it is given, just before the
 * removals of that `n` ([GiverState.orderToward]). It orders every statement.
 */
internal fun sessionOrder(
    host: Id,
    grantsFirst: Map<Id, ULong> = emptyMap(),
): Comparator<Statement> = compareBy<Statement> { it.by != host }
    .thenBy { it.by }
    .thenBy { !it.isRemovalThatShuts() && it.id !in grantsFirst }
    .thenBy { it.raisedMinimum ?: ULong.MAX_VALUE }
    .thenBy { grantsFirst[it.id] ?: it.base.n }
    .thenBy { it.id !in grantsFirst }
    .thenBy { it.base.n }
    .thenBy { it.id }

// Bound the extra point reads before switching to one scan of the chain.
private const val SHORT_WALK = 8

/** What a slice owes the peer of statements, in order, and of those what it spares ([HandOver.spared]). */
private class OwedStatements(
    val statements: List<Id>,
    val spared: Set<Id> = emptySet(),
) {
    /** Of [packed], what it spares but [answers]: an answer always goes. */
    fun sparedOf(
        packed: List<Id>,
        answers: List<Id>,
    ): Set<Id> {
        if (spared.isEmpty()) return emptySet()
        val answered = answers.toHashSet()
        return packed.filterTo(HashSet()) { it in spared && it !in answered }
    }

    companion object {
        val None = OwedStatements(emptyList())
    }
}

/** The work of one plan or one slice of a hand-over, made from one state. */
@Suppress("TooManyFunctions") // One function for each part of a hand-over, and its lookups.
private class Handing(
    private val questions: GiveQuestions,
    private val view: PeerView,
    private val known: Ends?,
    private val myEnds: Ends,
    private val peerHas: PeerHas?,
    private val deferPeerRepair: Boolean = false,
    private val peerMatchedLocalEnds: Boolean = false,
    /** Statements that go whatever the peer's ends prove it holds: of a slice ([slice]). */
    private val keep: Set<Id> = emptySet(),
) {
    private var deferred = false
    private val repairing = mutableSetOf<ChainId>()

    /** Per signer, what the peer's row proves it holds ([GiverState.provenHeld]): worked out once. */
    private val proven = HashMap<Id, Set<Id>?>()
    private val peerEnds = known ?: Ends.None
    private val matchingStatements = peerEnds.statements == myEnds.statements
    private val statements = view.statements
    private val host = statements.account.host
    private val cutOffs by lazy(LazyThreadSafetyMode.NONE) { CutOffs(statements.asHoldings, view.state) }
    private val held = HashMap<Id, HeldHeader?>()

    @Suppress("LongParameterList") // What the peer was asked, what waits, and where its asks start.
    fun plan(
        asked: Set<Ask>,
        waiting: Set<Id>,
        statementAsks: StatementAsks,
        askedTo: Ask?,
        askStart: Int,
        smallFirst: ((Id) -> Boolean)?,
    ): HandOverPlan {
        val walkedFrom = ArrayList<Id>()
        val send = known != null && view.serves
        val rows = if (send) chainRows(walkedFrom, waiting, smallFirst) else emptyList()
        val people = if (send) view.state.people.filterValues { it }.keys.sorted() else emptyList()
        val asking = statementAsks.lacking.filter { it !in waiting }.map { Ask(AskKind.Statement, it) }
        val lacking = asks().filter { it.entry !in waiting } + asking
        val open = asking.toHashSet()
        return HandOverPlan(
            basis = Basis.of(statements),
            host = host,
            peer = view.peer,
            active = true,
            known = known,
            myEnds = myEnds,
            rows = rows,
            walkedFrom = walkedFrom,
            lacking = lacking,
            asks = lacking.filter { it.kind != AskKind.Statement && it !in asked }.after(askedTo, askStart),
            names = people.filter(view::mayHandName),
            boxes = people.filter(view::mayHandBox),
            peerShowsMore = known == null || peerShowsMore(waiting),
            statementAsks = statementAsks.due.map { Ask(AskKind.Statement, it) }.filter { it in open && it !in asked },
            deferredPeerChains = deferred,
            deferredStatements = send && deferPeerRepair && shouldDeferStatements(waiting),
            repairing = repairing,
        )
    }

    // A tip alone cannot prove which intermediate statements the peer holds.
    // With no chain work and just one new host tip, let the peer send first.
    private fun shouldDeferStatements(waiting: Set<Id>): Boolean {
        val mine = myEnds.statements[host]
        val peer = peerEnds.statements[host]
        val tip = peer?.tips?.singleOrNull() ?: return false
        return mine != null && peer.count > mine.count + 1uL && view.giverState.sameGuestRows(peerEnds) &&
            !statements.knowsStatement(tip) &&
            tip !in waiting && peerHas?.hasStatement(tip) != true && myEnds.chains == peerEnds.chains
    }

    @Suppress("LongParameterList") // The plan, which slice, and its four bounds.
    fun slice(
        plan: HandOverPlan,
        first: Boolean,
        limit: Int,
        peerAsks: List<Ask>,
        headerLimit: Int,
        askRoom: Int,
        budget: SliceBudget?,
    ): HandOver {
        // Pagination is independent of the rows. Select it once, including when
        // a shorter prefix changes which peer asks wait for a later slice.
        val asks = if (first) plan.asksPage(askRoom) else emptyList()
        val page = asks + plan.nextStatementAsks(askRoom - asks.size)
        val (entries, through) = nextEntries(plan, limit, headerLimit)
        val candidate = assemble(plan, first, entries, peerAsks, page)
        val count = budget?.rows(candidate, entries.size) ?: entries.size
        val chosen = if (count == entries.size) {
            candidate
        } else {
            assemble(plan, first, entries.take(count), peerAsks, page)
        }
        plan.next = if (count == entries.size) through else checkNotNull(plan.placeOf(entries[count].entry))
        for (i in 0 until count) entries[i].named.mapTo(plan.namedGiven) { it.header }
        plan.statementsGiven += chosen.statements
        return chosen
    }

    // An image sent ahead of its decision would be refused and marked sent for this session.
    private fun givesIcon(plan: HandOverPlan): Boolean =
        !plan.deferredStatements && host in plan.names && view.mayHandVaultIcon()

    private fun assemble(
        plan: HandOverPlan,
        first: Boolean,
        entries: List<EntryRow>,
        peerAsks: List<Ask>,
        page: List<Ask>,
    ): HandOver {
        // A giver below the minimum answers no ask.
        val answers = if (view.serves) answer(peerAsks, plan, entries) else Answers()
        val all = entries + answers.rows
        val payloads = answers.payloads
        val writers = LinkedHashMap<Id, Id?>()
        all.forEach { row ->
            writers[row.entry] = writerOf(row.entry)
            row.named.forEach { writers[it.header] = writerOf(it.header) }
        }
        payloads.forEach { writers[it] = writerOf(it) }
        val removals = view.removalsOf(writers.values.filterNotNullTo(HashSet()))
        // Known ends fix the list for the whole plan. Unknown ends depend on this slice's writers.
        val owed = if (view.serves && (first || known == null)) owed(plan, removals) else OwedStatements.None
        val packed = (owed.statements + answers.statements)
            .distinct()
            .filter { it !in plan.statementsGiven && peerHas?.hasStatement(it) != true }
        val spared = owed.sparedOf(packed, answers.statements)
        val statements = if (spared.isEmpty()) packed else packed.filter { it !in spared }
        return HandOver(
            basis = plan.basis,
            host = host,
            statements = statements,
            entries = all,
            payloads = payloads,
            asks = page,
            writers = writers,
            removals = removals,
            lacking = plan.lacking,
            names = if (first) plan.names else emptyList(),
            giveIcon = first && givesIcon(plan),
            boxes = if (first) plan.boxes else emptyList(),
            peerShowsMore = plan.peerShowsMore,
            answered = answers.answered,
            ahead = answers.ahead,
            transitions = packed.filterTo(HashSet()) { id ->
                val change = this.statements.statements[id]
                change?.by == host && change.raisedMinimum != null
            },
            packed = packed,
            spared = spared,
        )
    }

    /**
     * The statements a slice of [plan] owes the peer of itself, as they were listed before any was
     * spared: the run of host purges that alone tells the two sides apart
     * ([GiverState.sessionPurgeDelta]), which spares nothing, or else [lackingStatements], with
     * [removals] those of its writers and the host. Of the latter, with known ends, those the
     * peer's ends prove it holds are spared ([sparedOf]). Either way it leaves out what a slice of
     * the session spared ([PeerHas.wasSpared]), as one that went: the list before handed it.
     */
    private fun owed(
        plan: HandOverPlan,
        removals: Map<Id, List<Id>>,
    ): OwedStatements {
        // While waiting, use the unknown-ends rule to send required removals immediately.
        val comparison = known.takeUnless { plan.deferredStatements }
        view.giverState.sessionPurgeDelta(comparison)?.let { return OwedStatements(it.notSpared()) }
        val listed = lackingStatements(view, myEnds.statements, comparison, removals).notSpared()
        return OwedStatements(listed, if (comparison == null) emptySet() else listed.sparedOf(comparison))
    }

    /** Of these statements, those no slice of the session spared ([PeerHas.wasSpared]). */
    private fun List<Id>.notSpared(): List<Id> = if (peerHas == null) this else filter { !peerHas.wasSpared(it) }

    /**
     * Of these statements, which [lackingStatements] lists for the peer of [peerEnds], those the
     * peer's row of their signer proves it holds ([GiverState.provenHeld]), but each of [keep]: the
     * rest holds every one of them it lacks. A signer with no proof spares nothing.
     */
    private fun List<Id>.sparedOf(peerEnds: Ends): Set<Id> {
        val held = statements.statements
        return filterTo(HashSet()) { id ->
            id !in keep && held[id]?.by?.let { provenOf(it, peerEnds) }?.contains(id) == true
        }
    }

    /** What the row of [signer] in [peerEnds] proves the peer holds: once for each signer. */
    private fun provenOf(
        signer: Id,
        peerEnds: Ends,
    ): Set<Id>? = if (signer in proven) {
        proven[signer]
    } else {
        peerEnds.statements[signer]
            ?.let { view.giverState.provenHeld(signer, it) }
            .also { proven[signer] = it }
    }

    private fun nextEntries(
        plan: HandOverPlan,
        limit: Int,
        headerLimit: Int,
    ): Pair<List<EntryRow>, Int> {
        val entries = ArrayList<EntryRow>()
        val brought = HashSet<Id>()
        var next = plan.next
        while (next < plan.rows.size && entries.size < limit && brought.size < headerLimit) {
            val id = plan.rows[next++]
            if (leavesOutRow(id)) continue
            val named = comesWith(id, plan, brought, headerLimit - brought.size)
            named.mapTo(brought) { it.header }
            entries += row(id).copy(named = named)
        }
        return entries to next
    }

    /** A planned row of [id] is left out: [peerHas] holds it as a row, whatever became of its payload. */
    private fun leavesOutRow(id: Id): Boolean = peerHas?.hasRow(id) == true

    /**
     * The peer's ends name a statement or an entry this device neither holds nor found void, nor
     * found it could not read when the peer handed it ([waiting]).
     */
    private fun peerShowsMore(waiting: Set<Id>): Boolean = peerEnds.statements.values.any { row ->
        row.tips.any { !statements.knowsStatement(it) && it !in waiting }
    } || peerEnds.chains.any { (chain, ids) ->
        // A close after grace must not confirm a tip known only in a private part.
        ids.any { id -> id !in waiting && header(id)?.let { it.chain == chain && view.mayHand(it) } != true }
    }

    // ------------------------------------------------------------------------ chains

    /**
     * Each chain the peer lacks entries of, with the ids of those, in the order they are handed;
     * the ends each walk started from go in [walkedFrom].
     */
    private fun chainRows(
        walkedFrom: MutableList<Id>,
        waiting: Set<Id>,
        smallFirst: ((Id) -> Boolean)?,
    ): List<Id> {
        val rows = ArrayList<Id>()
        val heads = ArrayList<Int>()
        for ((chain, mine) in myEnds.chains) {
            val group = chainRows(chain, mine, walkedFrom, waiting)
            if (group.isEmpty()) continue
            if (heads.size < SHORT_WALK) heads += rows.size
            rows += group
        }
        // Look ahead only at independent chain heads. Move at most one row
        // ahead of a bulky first row, so the latter still gets the next turn.
        if (smallFirst != null && heads.size > 1) {
            val at = heads.firstOrNull { smallFirst(rows[it]) }
            if (at != null && at > 0) rows.add(0, rows.removeAt(at))
        }
        return rows
    }

    private fun chainRows(
        chain: ChainId,
        mine: List<Id>,
        walkedFrom: MutableList<Id>,
        waiting: Set<Id>,
    ): List<Id> {
        val theirs = peerEnds.chains[chain].orEmpty().toSet()
        val starts = mine.filter { it !in theirs && peerHas?.stopsWalk(it) != true }
        if (starts.isEmpty() || waitForChain(chain, mine, theirs, waiting)) return emptyList()
        walkedFrom += starts
        val short = if (theirs.isNotEmpty() && starts.size <= SHORT_WALK) {
            walkChain(chain, starts, theirs, SHORT_WALK)
        } else {
            null
        }
        val rows = short ?: checkNotNull(walkChain(chain, starts, theirs, links = questions.links(chain)))
        return rows.filterNot(::leavesOutRow)
    }

    // Only a single tip on each side can be the simple append we want to wait for.
    private fun waitForChain(
        chain: ChainId,
        mine: List<Id>,
        theirs: Set<Id>,
        waiting: Set<Id>,
    ): Boolean {
        // An unfamiliar tip on our own chain is evidence of a restore. Start repair now.
        val comparable = matchingStatements && chain.device != statements.device
        if (!comparable || mine.size != 1 || theirs.size != 1) return false
        val tip = theirs.single()
        val unknown = tip !in waiting && peerHas?.hasHeader(tip) != true && header(tip) == null
        return when {
            !unknown || cutOffs.covering(chain).isNotEmpty() -> false

            // A forwarder can send first, but its agreement never establishes a writer stop.
            peerMatchedLocalEnds && chain.device == view.peer -> true

            deferPeerRepair -> {
                deferred = true
                true
            }

            else -> {
                repairing += chain
                false
            }
        }
    }

    /**
     * The rows of each chain the peer lacks entries of, as [chainRows] orders them, but each walk
     * bounded (what a mailbox owes): a chain whose walks back do not reach an
     * entry the peer's ends show, the first entry or one not held within [limit] entries is
     * owed nothing, and goes in [OwedRows.behind]. No chain is walked once [limit] rows are
     * found ([OwedRows.more]). Reads headers by id, at most [limit] + 1 of each chain walked.
     */
    fun owedRows(limit: Int): OwedRows {
        val rows = ArrayList<Id>()
        val behind = ArrayList<ChainId>()
        for ((chain, mine) in myEnds.chains) {
            val theirs = peerEnds.chains[chain].orEmpty().toSet()
            val starts = mine.filter { it !in theirs }
            if (starts.isEmpty()) continue
            if (rows.size >= limit) return OwedRows(rows.take(limit), behind, more = true)
            val walked = walkChain(chain, starts, theirs, limit)
            if (walked == null) behind += chain else rows += walked
        }
        return OwedRows(rows.take(limit), behind, more = rows.size > limit)
    }

    /**
     * The rows of [chain] back from [starts] to what [theirs] shows, in [chainRows]'s order; null
     * where a walk would take more than [limit] of them.
     */
    private fun walkChain(
        chain: ChainId,
        starts: List<Id>,
        theirs: Set<Id>,
        limit: Int = Int.MAX_VALUE,
        links: Map<Id, Id?>? = null,
    ): List<Id>? {
        val walked = LinkedHashSet<Id>()
        for (end in starts) {
            if (!walkBack(end, chain, theirs, walked, links, limit)) return null
        }
        val covered = cutOffs.covering(chain).isNotEmpty()
        return if (covered) walked.toList() else firstEntryFirst(walked.toList().asReversed(), links)
    }

    /**
     * Back from [end] along `prev`, within [chain], to an entry [theirs] shows or the peer has
     * by [peerHas], the first entry, or one not held; by [links] where the app answers them.
     * `false` where it stopped instead because [walked] would hold more than [bound] entries.
     */
    @Suppress("LongParameterList", "ReturnCount") // Where it starts and stops, what it walked, how and how far.
    private fun walkBack(
        end: Id,
        chain: ChainId,
        theirs: Set<Id>,
        walked: MutableSet<Id>,
        links: Map<Id, Id?>?,
        bound: Int,
    ): Boolean {
        fun stopsAt(id: Id): Boolean = id in theirs || id in walked || peerHas?.stopsWalk(id) == true
        var id: Id? = end
        while (id != null && !stopsAt(id)) {
            if (walked.size >= bound) return false
            val prev = if (links != null) {
                if (!links.containsKey(id)) return true
                links[id]
            } else {
                (header(id)?.takeIf { it.chain == chain } ?: return true).prev
            }
            walked += id
            id = prev
        }
        return true
    }

    /**
     * Entries of an uncovered chain in an order where each comes after its `prev`, where it is
     * among them. Without recursion: two ends over a long shared part of one chain put the
     * second end first, and its visit goes down the whole shared part.
     */
    private fun firstEntryFirst(
        walked: List<Id>,
        links: Map<Id, Id?>?,
    ): List<Id> {
        val set = walked.toSet()
        val done = LinkedHashSet<Id>()
        val path = ArrayList<Id>()
        val onPath = HashSet<Id>()
        walked.forEach { from ->
            // Back along `prev` to one done already or not among them, then each on the way forward.
            var id: Id? = from
            while (id != null && id in set && id !in done) {
                if (!onPath.add(id)) break
                path += id
                id = if (links != null) links[id] else header(id)?.prev
            }
            for (index in path.indices.reversed()) done += path[index]
            path.clear()
            onPath.clear()
        }
        return done.toList()
    }

    /** The row of [id], with its payload where held here and [peerHas] does not hold it. */
    private fun row(id: Id): EntryRow {
        val header = checkNotNull(header(id))
        return EntryRow(
            entry = id,
            payload = peerHas?.hasPayload(id) != true && questions.payload(id) == PayloadState.Held,
            deviceAdd = header.device.takeIf(view::holdsDeviceAdd),
            named = emptyList(),
        )
    }

    /**
     * What comes with [entry]: at most [limit] headers, none planned, none given with an earlier
     * row of [plan], and none [peerHas] holds, which are not looked up.
     */
    private fun comesWith(
        entry: Id,
        plan: HandOverPlan,
        brought: Set<Id>,
        limit: Int,
    ): List<NamedRow> {
        val header = header(entry) ?: return emptyList()
        val rows = plan.planned
        val lookup = { id: Id ->
            if (id in brought || id in plan.namedGiven || peerHas?.hasHeader(id) == true) {
                null
            } else {
                header(id)
            }
        }
        return namedClosure(header, lookup, view, view::mayHand, ::peerHolds, rows, limit)
            .map { NamedRow(it.id, it.device.takeIf(view::holdsDeviceAdd)) }
    }

    /**
     * The peer holds [header], as far as its ends show: they name it, or it counts here and the
     * peer's ends show every end of its chain this device has, of which it is then a part.
     */
    private fun peerHolds(header: EntryHeader): Boolean {
        val theirs = peerEnds.chains[header.chain].orEmpty()
        val mine = myEnds.chains[header.chain]
        val counts = held(header.id)?.facts?.verdict == EntryVerdict.Counts
        return header.id in theirs || (mine != null && theirs.containsAll(mine) && theirs.isNotEmpty() && counts)
    }

    // ------------------------------------------------------------------------ asks

    /** What a slice answers of the peer's asks: rows, payloads and statements alone, the asks answered, those ahead. */
    private class Answers {
        val rows = ArrayList<EntryRow>()
        val payloads = ArrayList<Id>()
        val statements = ArrayList<Id>()
        val answered = LinkedHashSet<Ask>()
        val ahead = LinkedHashMap<Ask, Int>()
    }

    /**
     * The peer's asks, each answered where allowed: a header with its `deviceAdd` as a row, a
     * payload alone. A planned row answers a header ask where it goes in this slice, [given],
     * or went as a row already, and answers it later where it is a row of a later slice; a
     * payload ask likewise, where the row carries the payload. A payload [peerHas] holds is
     * answered with nothing sent. Whether a row is ahead is read from its place in the plan.
     */
    private fun answer(
        peerAsks: List<Ask>,
        plan: HandOverPlan,
        given: List<EntryRow>,
    ): Answers {
        val inSlice = given.associateBy { it.entry }
        val answers = Answers()
        peerAsks.distinct().forEach { ask ->
            when (ask.kind) {
                AskKind.Header -> answerHeader(ask, plan, inSlice, answers)
                AskKind.Payload -> answerPayload(ask, plan, inSlice, answers)
                AskKind.Statement -> answerStatement(ask, plan, answers)
            }
        }
        return answers
    }

    /** The header ask [ask]: by a planned row, now, before or later, or by the header alone. */
    private fun answerHeader(
        ask: Ask,
        plan: HandOverPlan,
        inSlice: Map<Id, EntryRow>,
        answers: Answers,
    ) {
        val id = ask.entry
        val place = plan.placeOf(id)
        when {
            place != null && (id in inSlice || peerHas?.hasRow(id) == true) -> answers.answered += ask

            place != null && place >= plan.next -> answers.ahead[ask] = place

            else -> headerAlone(id)?.let { row ->
                answers.rows += row
                answers.answered += ask
            }
        }
    }

    /** The payload ask [ask]: gone already, with a planned row, now or later, or alone. */
    private fun answerPayload(
        ask: Ask,
        plan: HandOverPlan,
        inSlice: Map<Id, EntryRow>,
        answers: Answers,
    ) {
        val id = ask.entry
        if (peerHas?.hasPayload(id) == true || inSlice[id]?.payload == true) {
            answers.answered += ask
            return
        }
        val header = header(id)
        if (header == null || !view.mayHand(header) || questions.payload(id) != PayloadState.Held) return
        val place = plan.placeOf(id)
        if (place != null && place >= plan.next && peerHas?.hasRow(id) != true) {
            answers.ahead[ask] = place
        } else {
            answers.payloads += id
            answers.answered += ask
        }
    }

    /**
     * The statement ask [ask]: the statement asked for, where this device holds it and may hand
     * it, after the grants that go before it, and nothing more ([PeerView.answerOf]); answered
     * with nothing sent where it went to the peer already, in this plan or by [peerHas].
     */
    private fun answerStatement(
        ask: Ask,
        plan: HandOverPlan,
        answers: Answers,
    ) {
        val id = ask.entry
        if (id in plan.statementsGiven || peerHas?.hasStatement(id) == true) {
            answers.answered += ask
            return
        }
        val answer = view.answerOf(id)
        if (answer.isEmpty()) return
        answers.statements += answer
        answers.answered += ask
    }

    /** The header [id] as an answer to an ask, with its `deviceAdd`; null where it may not go. */
    private fun headerAlone(id: Id): EntryRow? = header(id)
        ?.takeIf { view.privatePartOf(it) == null && view.mayHand(it) }
        ?.let { EntryRow(it.id, payload = false, it.device.takeIf(view::holdsDeviceAdd), named = emptyList()) }

    /** Every ask this device would make of the peer now. */
    private fun asks(): List<Ask> {
        // What an entry of a collection names and the device holds only in a private part is asked
        // for as if it lacked it: what it asks tells nothing of a private part.
        val lacking = questions.lacking().filterKeys(view::mayAskFor).values.flatten() +
            questions.namedInPrivatePart().filterKeys(view::mayAskFor).values.flatten()
        val named = (lacking + prevsBehindCutOffs())
            .distinct()
            .sorted()
            .map { Ask(AskKind.Header, it) }
        val payloads = questions.notReceived()
            .distinct()
            .sorted()
            .filter { id -> header(id)?.let(view::mayHand) == true }
            .map { Ask(AskKind.Payload, it) }
        return named + payloads
    }

    /**
     * The `prev` this device lacks behind each entry a cut-off names that it holds, on each
     * chain it may ask the peer for (whatever the two sides' ends say). A whole entry
     * already has every predecessor. Otherwise read the covered chain once
     * ([GiveQuestions.chain]).
     */
    private fun prevsBehindCutOffs(): List<Id> = questions.chains()
        .filter { chain -> cutOffs.covering(chain).isNotEmpty() && view.mayAskForPrev(chain) }
        .flatMap { chain ->
            val named = cutOffs.covering(chain)
                .flatMap { it.cuts[chain].orEmpty() }
                .flatten()
                .distinct()
            if (named.size <= SHORT_WALK && named.all { held(it)?.facts?.whole == true }) {
                return@flatMap emptyList()
            }
            val chainHeaders = questions.chain(chain).associateBy { it.header.id }
            named.mapNotNull { missingBehind(it, chainHeaders) }
        }

    /**
     * The first `prev` back from [named] that is not among [held] and that this device lacks, or
     * holds only as a header of a private part: that is asked for as if it lacked it, since what
     * it asks tells nothing of a private part, as [GiveQuestions.namedInPrivatePart].
     * Null where none.
     */
    private fun missingBehind(
        named: Id,
        held: Map<Id, HeldHeader>,
    ): Id? {
        val seen = HashSet<Id>()
        var prev = held[named]?.header?.prev
        while (prev != null && prev in held && seen.add(prev)) prev = held[prev]?.header?.prev
        val missing = prev?.takeIf { it !in held } ?: return null
        // A header held only in a private part is asked for all the same: a decoy.
        val outside = header(missing)?.takeIf { view.privatePartOf(it) == null }
        return missing.takeIf { outside == null }
    }

    // ------------------------------------------------------------------------ lookups

    private fun held(id: Id): HeldHeader? = if (held.containsKey(id)) {
        held[id]
    } else {
        questions.header(id).also { held[id] = it }
    }

    private fun header(id: Id): EntryHeader? = held(id)?.header

    private fun writerOf(id: Id): Id? = header(id)?.let(view::writerOf)
}
