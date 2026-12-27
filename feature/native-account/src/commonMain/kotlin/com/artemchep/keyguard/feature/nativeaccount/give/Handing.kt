package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.chain.CutOffs
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

// What a device hands one peer, made from one state of the account through questions by
// index.

/**
 * The statements a plan was made from (It is given to the transport only while its number is
 * still the account's): the ids the device kept and kept beside a header. The app checks it
 * again cheaply before it sends, beside its own number of the state.
 */
data class Basis(
    val statements: Set<Id>,
    val keptBeside: Set<Id>,
) {
    /** `true` while [now] is the state this was made from: a plan of another state is dropped and made again. */
    fun isCurrent(now: StatementsHeld): Boolean = statements == now.statements.keys && keptBeside == now.keptBeside.keys

    companion object {
        /**
         * Copies of the ids, not views of [statements]' maps: a plan held after its state has
         * passed keeps only what [isCurrent] compares, not that state's statements.
         */
        fun of(statements: StatementsHeld) = Basis(
            statements = statements.statements.keys.toHashSet(),
            keptBeside = statements.keptBeside.keys.toHashSet(),
        )
    }
}

/**
 * The ends of what this device holds toward one peer, and their digest's
 * input: per person the statements none of theirs names in `prev`, how many it holds and their
 * digest ([GiverState.statementRows]); per chain the counting ends and the held entries of that
 * chain a cut-off names. A chain, and an entry, is in them only
 * where the peer may be handed it ([PeerView.mayHand]): a private part's only toward an active
 * device of its person, a collection's only toward a reader. Toward a device that is not active they are
 * empty: there is no session with it.
 *
 * Reads the statements, [GiveQuestions.chains], and per chain [GiveQuestions.countingEnds] and
 * the cut-offs' named entries by id. [giverState] is the giver's state of the statements
 * [questions] answer: [GiveQuestions.giverState] where not given.
 */
fun endsToward(
    questions: GiveQuestions,
    peer: Id,
    giverState: GiverState = questions.giverState(),
): Ends {
    val statements = giverState.statements
    val view = PeerView(giverState, peer)
    if (!view.isActive) return Ends.None
    val cutOffs = CutOffs(statements.asHoldings, view.state)
    val chains = questions.chains()
        .filter(view::mayHand)
        .associateWith { chain -> chainEnds(questions, view, cutOffs, chain) }
    return Ends.of(giverState.statementRows, chains)
}

/**
 * A chain's counting ends and the entries a cut-off over it names that the device holds: each
 * only where the header held under that id is of [chain] and may be handed to the peer. A
 * cut-off may name an id of another chain, a private part's included; that tells the peer
 * nothing.
 */
private fun chainEnds(
    questions: GiveQuestions,
    view: PeerView,
    cutOffs: CutOffs,
    chain: ChainId,
): List<Id> {
    val counting = questions.countingEnds(chain)
    val named = cutOffs.covering(chain)
        .flatMap { it.cuts[chain].orEmpty() }
        .flatten()
        .distinct()
        .filter { id -> questions.header(id)?.header?.let { it.chain == chain && view.mayHand(it) } == true }
    return (counting + named).distinct()
}

/**
 * The closure of [entry]'s `replaces` over the headers [header] finds: those [allowed] lets
 * go and [peerHolds] does not show held, and the ones those name, in the order they are met;
 * at most [limit] of them. An id that is [entry], met already or of [exclude] is not looked up.
 */
@Suppress("LongParameterList") // The entry, its lookups, the three tests of each header, and its bound.
internal fun namedClosure(
    entry: EntryHeader,
    header: (Id) -> EntryHeader?,
    view: PeerView,
    allowed: (EntryHeader) -> Boolean,
    peerHolds: (EntryHeader) -> Boolean,
    exclude: Set<Id>,
    limit: Int = Int.MAX_VALUE,
): List<EntryHeader> {
    if (view.privatePartOf(entry) != null) return emptyList()
    val out = LinkedHashMap<Id, EntryHeader>()
    val todo = entry.change.replaces.sorted().toMutableList()
    var next = 0
    while (next < todo.size && out.size < limit) {
        val id = todo[next++]
        val named = id.takeUnless { it == entry.id || it in out || it in exclude }?.let(header)
        val goes = named != null && view.privatePartOf(named) == null && allowed(named) && !peerHolds(named)
        if (named != null && goes) {
            out[id] = named
            todo += named.change.replaces.sorted()
        }
    }
    return out.values.toList()
}

/**
 * This device may hand [blob] to [peer] (A device hands a blob only to a peer it would hand
 * that payload to): some payload it holds lists the blob, of a header [PeerView.mayHand] lets
 * go to the peer, and the device serves ([PeerView.serves]: no blob range from a build below
 * the minimum). Reads [GiveQuestions.listing]. [giverState] as in [endsToward].
 */
fun mayHandBlob(
    questions: GiveQuestions,
    peer: Id,
    blob: Id,
    giverState: GiverState = questions.giverState(),
): Boolean {
    val view = PeerView(giverState, peer)
    return view.serves && questions.listing(blob).any { view.mayHand(it.header) }
}

/**
 * A row of `entries` to hand over: the entry, whether its payload goes with it, its
 * `deviceAdd`, and what comes with it.
 */
data class EntryRow(
    val entry: Id,
    val payload: Boolean,
    val deviceAdd: Id?,
    val named: List<NamedRow>,
)

/**
 * A header that comes with an entry, or answers an ask, with the `deviceAdd` of its `dev`
 * where the giver holds one.
 */
data class NamedRow(
    val header: Id,
    val deviceAdd: Id?,
)

/**
 * What a device hands one peer, as ids, in the session's order: statements first, the host's,
 * then each person's, removals before the rest; then the chains, each entry with its payload and
 * what comes with it; then the payloads asked for. The app reads each object's bytes and makes
 * the bundles with [toBundles].
 *
 * @property basis the state it was made from: the app sends it only while that is the state.
 * @property writers for each entry, header and payload, the person whose device wrote it, as
 * the giver tells it; null where it cannot.
 * @property removals for each signer, the removals the giver holds that shut someone out: the
 * host's, and those of each writer.
 * @property asks what this device lacks and asks the peer for: [lacking] but what it asked already.
 * @property lacking every ask this device would make of the peer now, asked already or not: what
 * a session keeps of its asks ([com.artemchep.keyguard.feature.nativeaccount.session.Session.send]).
 * @property names the persons whose name record the peer is handed ([PeerView.mayHandName]),
 * but those the app recorded handing it: the app records these once they are sent.
 * @property boxes the persons whose recovery box the peer is handed ([PeerView.mayHandBox]),
 * likewise.
 * @property peerShowsMore the peer's ends name a statement or an entry this device neither
 * holds nor found void: the peer may still have something for it. A session is settled only
 * where this is `false` or the two sides' ends are equal
 * ([com.artemchep.keyguard.feature.nativeaccount.session.Session.settled]).
 * @property answered the asks of the peer it answers, or that a planned row answered already or
 * answers in it: of the rest, the app tries each again later.
 * @property ahead the asks of the peer that a planned row of a later slice answers, each with that
 * row's place in the plan ([HandOverPlan.sliced]): the app waits for the row to go.
 */
class HandOver(
    val basis: Basis,
    val host: Id,
    val statements: List<Id>,
    val entries: List<EntryRow>,
    val payloads: List<Id>,
    val asks: List<Ask>,
    val writers: Map<Id, Id?>,
    val removals: Map<Id, List<Id>>,
    val lacking: List<Ask> = asks,
    val names: List<Id> = emptyList(),
    val boxes: List<Id> = emptyList(),
    val peerShowsMore: Boolean = false,
    val answered: Set<Ask> = emptySet(),
    val ahead: Map<Ask, Int> = emptyMap(),
    /**
     * Host minimum increases leave in their own bundles so each can be applied before newer data.
     * One of [spared] still ends the bundle before it, and is not sent.
     */
    internal val transitions: Set<Id> = emptySet(),
    /**
     * The statements in the order the previous selection packed them: [statements], with each of
     * [spared] in its place. [toBundles] packs this list, so its bundles end where they did.
     */
    internal val packed: List<Id> = statements,
    /**
     * Of [packed], what the peer's ends prove it holds ([GiverState.provenHeld]): each takes its
     * room in a bundle, and goes only where that bundle goes whole ([toBundles]).
     */
    val spared: Set<Id> = emptySet(),
    /** Same audience as the owner's name, even while that name record is missing. */
    internal val giveIcon: Boolean = false,
) {
    /** `true` if there is nothing to hand over or ask for. */
    val isEmpty: Boolean
        get() = statements.isEmpty() && entries.isEmpty() && payloads.isEmpty() && asks.isEmpty() &&
            names.isEmpty() && boxes.isEmpty() && !giveIcon
}

/**
 * What this device hands [peer], a device known by its `deviceAdd`, given the peer's
 * [peerEnds] and what the peer asked for, [peerAsks]. Nothing at all where the peer is not an
 * active device by this device's state.
 *
 * - **Statements** the peer lacks: of each person whose row of the ends differs, its tips, its
 *   count or its digest, those not in the peer's ends (an end does not show what lies behind
 *   it: `prev` is not a condition), and each removal the hand-over names that the peer's ends
 *   do not show. Only what [PeerView.mayHand] allows.
 * - **Entries** of each chain the peer may be handed: back from each of this device's ends that
 *   the peer's ends lack, to an entry the peer's ends show, the chain's first entry, or one
 *   this device lacks. A chain no cut-off covers goes first entry first; a covered one from the
 *   named entries backwards. Each with its payload where held, its `deviceAdd`,
 *   and the headers it names in `replaces` that the peer lacks and the ones those name, void
 *   ones included, each only where "who gets what" allows; none with an entry of a private
 *   part, and none of a private part.
 * - **Answers** to the peer's asks: a header with its `deviceAdd`, a payload, each only where
 *   allowed; nothing of a private part by id.
 * - **Asks,** whatever the two sides' ends say: the named headers this device lacks for the
 *   items of [GiveQuestions.lacking] that the peer may be asked for ([PeerView.mayAskFor]),
 *   and the `prev` it lacks behind each entry a cut-off names ([PeerView.mayAskForPrev]),
 *   but those in [asked] already; the payloads it lacks of [GiveQuestions.notReceived] that the
 *   peer may hold; the first page of [statementAsks] ([planHandOver]).
 * - **Answers** to the peer's statement asks: the statement asked for, where held; nothing more.
 *
 * - **Name records, shared icon and recovery boxes** the peer may be handed
 *   ([PeerView.mayHandName], [PeerView.mayHandVaultIcon], [PeerView.mayHandBox]). The icon
 *   waits for any deferred statements. The session sends each distinct record once by its bytes.
 *
 * With [peerEnds] null, while the peer's ends are not known, it is the answers to the asks
 * alone, with the removals they name.
 *
 * [waiting] are the objects the peer handed that waited on this device: this build can
 * never take them, so the peer's ends that name them do not show more
 * ([HandOver.peerShowsMore]), and they are not asked for.
 *
 * A device whose build is below the account's minimum version ([PeerView.serves]) hands
 * nothing: no statement, entry, payload, name, icon or recovery box, and no answer to an ask.
 * It still asks for what it lacks.
 *
 * Reads statements as a whole value, [GiveQuestions.chains] and each chain's ends, and headers
 * by id along the walks.
 *
 * It is [planHandOver] and one [slice] of the whole plan: a session hands the same in slices.
 * [giverState] as in [endsToward].
 */
fun handOver(
    questions: GiveQuestions,
    peer: Id,
    peerEnds: Ends?,
    peerAsks: List<Ask> = emptyList(),
    asked: Set<Ask> = emptySet(),
    waiting: Set<Id> = emptySet(),
    giverState: GiverState = questions.giverState(),
    statementAsks: StatementAsks = StatementAsks.None,
): HandOver = planHandOver(
    questions,
    peer,
    peerEnds,
    asked,
    waiting = waiting,
    giverState = giverState,
    statementAsks = statementAsks,
).slice(questions, peerAsks = peerAsks, giverState = giverState)
