package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.account.PersonInCollection
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementRow
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * The giving device's state, made once from one snapshot of what it holds of the statement kind
 * and shared by every peer it looks at ([PeerView]) and every hand-over and mailbox question
 * made from that snapshot. Each part is worked out the first time it is asked for, and only
 * then: a peer's view costs nothing more.
 *
 * It is a function of [statements] alone, and of the build's labels for the digests of its ends.
 * A store lasts one transaction. A mailbox turn or file transfer can reuse this state across
 * transactions while the app verifies that the identity and statement snapshot still match.
 *
 * @property statements what the giver holds of the statement kind.
 * @param primitives the build's primitives for each person's digest in [statementRows].
 */
@Suppress("TooManyFunctions") // One question for each thing a peer's view or a hand-over asks of the snapshot.
class GiverState internal constructor(
    val statements: StatementsHeld,
    private val primitives: Primitives,
    implemented: ULong,
) {
    /** [statements] as holdings with no header and no payload. */
    val holdings: Holdings get() = statements.asHoldings

    /** The account's state by [statements]: theirs, on this build. */
    val state: AccountState by lazy(LazyThreadSafetyMode.PUBLICATION) { statements.stateFor(implemented) }

    /** The account's keys by [statements]: only what the giver asks for reads them. Theirs, on this build. */
    val keys: KeyState by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (implemented == IMPLEMENTED_VERSION) statements.keys else KeyState.of(holdings, state)
    }

    /**
     * Per person, the row of the giver's ends: the ids of their statements
     * that none of theirs names in `prev`, how many it holds, and their digest. The statements
     * held are those of [StatementsHeld.statements], which it took and keeps: one that waits, one
     * found void or refused, and a void `deviceAdd` kept beside a header are not. The same toward
     * every peer, so made once for the snapshot.
     */
    val statementRows: Map<Id, StatementRow> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        statements.statements.values
            .groupBy { it.by }
            .mapValues { (_, mine) -> mine.statementRow(primitives) }
    }

    /**
     * A live session can sometimes prove the two sets differ by a run of host purges.
     * Null leaves the ordinary repair in charge. A peer's extra id is evidence
     * only of what it holds. It never enters our holdings or answers an ask.
     */
    internal fun sessionPurgeDelta(known: Ends?): List<Id>? {
        val host = statements.account.host
        val mine = statementRows[host]
        val peer = known?.statements?.get(host)?.takeIf { it.count != mine?.count }
        if (mine == null || peer == null || !sameGuestRows(known)) return null
        val held = if (statementRows.size == 1) {
            statements.statements
        } else {
            statements.statements.filterValues { it.by == host }
        }
        return when {
            mine.count > peer.count -> held.purgeDelta(mine, peer, host, primitives)

            peer.count == mine.count + 1uL -> (peer.tips - mine.tips.toSet()).singleOrNull()
                ?.takeIf { it !in statements.statements }
                ?.takeIf { extra -> StatementRow.of(peer.tips, held.keys + extra, primitives) == peer }
                ?.let { emptyList() }

            else -> null
        }
    }

    /** [statements] by signer, each by id: what [provenHeld] builds its candidates from. */
    private val statementsBySigner: Map<Id, Map<Id, Statement>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val out = HashMap<Id, HashMap<Id, Statement>>()
        statements.statements.values.forEach { out.getOrPut(it.by) { HashMap() }[it.id] = it }
        out
    }

    /**
     * The statements of [signer] a live peer holds, proven from its [row] of ends: a candidate built
     * from what the giver counts of [signer] and the peer's tips, accepted only where its count and
     * its digest are the row's ([HeldCandidates]). Null where no candidate is: the peer holds a
     * statement the giver cannot name, or lacks one it cannot place. `prev` only suggests a
     * candidate; the digest proves it. A tip of the peer's the giver does not hold is in the set by
     * id alone: it never enters the giver's holdings or answers an ask.
     *
     * Worked out each time it is asked: this state is shared by every peer.
     */
    internal fun provenHeld(
        signer: Id,
        row: StatementRow,
    ): Set<Id>? {
        val mine = statementsBySigner[signer].orEmpty()
        val unknown = row.tips.filterTo(HashSet()) { it !in mine }
        // Above every candidate: the peer holds a statement the giver cannot name. Nothing is sized by it.
        if (row.count > mine.size.toULong() + unknown.size.toULong()) return null
        val tips = statementRows[signer]?.tips.orEmpty()
        return HeldCandidates(mine, tips, row, unknown, primitives).accepted()
    }

    /**
     * Per signer, the ids that the statements of theirs the giver holds name in `prev` and that it
     * neither holds, keeps beside a header, nor found void: what it knows it lacks of the statement
     * kind. A statement whose `prev` was cut short to fit names fewer, and nothing is known of the
     * rest. Each list by id.
     */
    val namedNotHeld: Map<Id, List<Id>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        statements.statements.values
            .flatMap { statement -> statement.base.prev.map { statement.by to it } }
            .filterNot { (_, id) -> statements.knowsStatement(id) }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, ids) -> ids.distinct().sorted() }
    }

    /**
     * The removals that shut someone out ([isRemovalThatShuts]) that the giver keeps, by signer,
     * each list sorted by id.
     */
    private val removalsBySigner: Map<Id, List<Id>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        statements.statements.values
            .filter { it.isRemovalThatShuts() }
            .groupBy({ it.by }, { it.id })
            .mapValues { (_, ids) -> ids.sorted() }
    }

    /**
     * Per person, the live grants of theirs that go to their devices before a removal: each that
     * a `revoke` of another grant of theirs on that collection follows, signed by the same signer
     * with a higher `n`, as where what they may do was lowered. A device that took the `revoke`
     * first would read nothing of the collection until the grant came, which is a loss.
     */
    private val grantsFirst: Map<Id, List<GrantFirst>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val held = statements.statements
        val revokes = held.values.filterIsInstance<Revoke>()
            .mapNotNull { revoke -> (held[revoke.grant] as? Grant)?.let { revoke to it } }
            .groupBy({ (_, grant) -> PersonInCollection(grant.person, grant.collection) }, { it.first })
        if (revokes.isEmpty()) return@lazy emptyMap()
        held.values.filterIsInstance<Grant>()
            .filter { it.id !in state.revoked && state.accessOf(it.person, it.collection) != null }
            .mapNotNull { grant ->
                val after = revokes[PersonInCollection(grant.person, grant.collection)].orEmpty()
                    .filter { it.by == grant.by && it.base.n > grant.base.n }
                if (after.isEmpty()) null else GrantFirst(grant, after)
            }
            .groupBy { it.grant.person }
    }

    /**
     * The order statements go to a device of [person] in ([sessionOrder]), null where the giver
     * cannot tell the person.
     */
    internal fun orderToward(person: Id?): Comparator<Statement> = sessionOrder(
        host = statements.account.host,
        grantsFirst = grantsFirstOf(person).associate { first -> first.grant.id to first.before },
    )

    /**
     * The grants of [person] that go to their devices before one of [removals], statements by id:
     * a giver that hands one of these hands them no later, whether it owes them or not.
     */
    internal fun grantsBefore(
        removals: Set<Id>,
        person: Id?,
    ): List<Id> = if (removals.isEmpty()) {
        emptyList()
    } else {
        grantsFirstOf(person).filter { first -> first.after.any { it.id in removals } }.map { it.grant.id }
    }

    /** [grantsFirst] of [person]: none of the host, who holds no grant. */
    private fun grantsFirstOf(person: Id?): List<GrantFirst> =
        if (person == null || person == statements.account.host) emptyList() else grantsFirst[person].orEmpty()

    /** A live [grant] and the `revoke` statements [after] it that would shut its person out without it. */
    private class GrantFirst(
        val grant: Grant,
        val after: List<Revoke>,
    ) {
        /** The `n` of the first of [after]. */
        val before: ULong = after.minOf { it.base.n }
    }

    /** The `deviceRemove` and `deviceCut` statements the giver keeps, by the device they name, each by id. */
    private val removalsByDevice: Map<Id, List<Statement>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        statements.statements.values
            .mapNotNull { statement ->
                val device = when (statement) {
                    is DeviceRemove -> statement.device
                    is DeviceCut -> statement.device
                    else -> null
                }
                device?.let { it to statement }
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, removals) -> removals.sortedBy { it.id } }
    }

    /** The `personRemove` statements the giver keeps, by the person they name, each by id. */
    private val personRemovesByPerson: Map<Id, List<PersonRemove>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        statements.statements.values
            .filterIsInstance<PersonRemove>()
            .groupBy { it.person }
            .mapValues { (_, removals) -> removals.sortedBy { it.id } }
    }

    /**
     * The active devices of each person by [state], the giver among them, each list by id: the
     * devices [mailboxActiveReceivers] chooses from, and the ones [isMailboxActiveReceiver]
     * ranks one device among without looking at any other person's.
     */
    val activeByPerson: Map<Id, List<Id>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        state.devices.entries
            .filter { (_, standing) -> standing.active }
            .groupBy({ it.value.person }, { it.key })
            .mapValues { (_, devices) -> devices.sorted() }
    }

    /** The active devices of [person] ([activeByPerson]), by id. */
    fun activeOf(person: Id): List<Id> = activeByPerson[person].orEmpty()

    /**
     * Every device that is not active and whose `deviceAdd` the giver holds, counting or kept
     * beside a header, but the giver itself: the devices [mailboxReceivers] leaves only what
     * [mayHandNotActive] lets go to such a device ([notActiveReceiversOf]). By id.
     */
    val notActive: List<Id> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val me = statements.device
        (statements.statements.values + statements.keptBeside.values)
            .filterIsInstance<DeviceAdd>()
            .map { it.id }
            .filter { it != me && !state.isActive(it) }
            .distinct()
            .sorted()
    }

    /**
     * [device] is one of [notActive]: not the giver, not active, and the giver holds its
     * `deviceAdd`, counting or kept beside a header. A few lookups once [state] is known:
     * [notActive] itself is not worked out.
     */
    fun isNotActive(device: Id): Boolean = device != statements.device && !state.isActive(device) &&
        (statements.statements[device] is DeviceAdd || statements.keptBeside[device] is DeviceAdd)

    /**
     * The devices of [notActive] by their person, as [PeerView.person] tells it from the
     * `deviceAdd` the giver holds under the device's id: a device whose id holds a statement of
     * another kind has none here. Each list by id.
     */
    val notActiveByPerson: Map<Id, List<Id>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        notActive
            .mapNotNull { device -> personOf(device)?.let { it to device } }
            .groupBy({ it.first }, { it.second })
    }

    /**
     * The person of [device] as [PeerView.person] tells it with no recorded person: the signer of
     * the `deviceAdd` the giver holds under its id, counting or kept beside a header; null where
     * it holds a statement of another kind there, or none.
     */
    private fun personOf(device: Id): Id? = (holdings.statement(device) as? DeviceAdd)?.by

    /**
     * The removals that shut someone out that the giver holds, of the host and of each of
     * [writers]: by signer, each sorted; a signer with none is left out.
     */
    fun removalsOf(writers: Set<Id>): Map<Id, List<Id>> {
        val removals = removalsBySigner
        return (writers + holdings.host)
            .filter { it in removals }
            .sorted()
            .associateWith { removals.getValue(it) }
    }

    /** The `deviceRemove` and `deviceCut` statements the giver keeps that name [device], by id. */
    fun removalsNaming(device: Id): List<Statement> = removalsByDevice[device].orEmpty()

    /** The `personRemove` statements the giver keeps that name [person], by id. */
    fun personRemovesOf(person: Id): List<PersonRemove> = personRemovesByPerson[person].orEmpty()

    /** The devices of [notActive] whose person is [person] ([notActiveByPerson]), by id. */
    fun notActiveOf(person: Id): List<Id> = notActiveByPerson[person].orEmpty()

    /**
     * The devices of [notActive] the giver may hand [statement] to ([mayHandNotActive]), each
     * with its person as [PeerView.person] tells it with no recorded person ([personOf]): the
     * device a `deviceCut` names; the device a `deviceRemove` names, where its signer is that
     * device's person or the giver cannot tell the person; the devices of the person a
     * `personRemove` names ([notActiveOf]). The result is in id order. Other statements
     * return no devices without reading [notActive].
     */
    fun notActiveReceiversOf(statement: Statement): List<Id> = when (statement) {
        is DeviceRemove -> notActiveNamed(statement.device)
            .filter { device -> mayHandNotActive(statement, device, personOf(device)) }

        is DeviceCut -> notActiveNamed(statement.device)

        is PersonRemove -> notActiveOf(statement.person)

        else -> emptyList()
    }

    /** [device] where it is one of [notActive], which is by id; else none. */
    private fun notActiveNamed(device: Id): List<Id> =
        if (notActive.binarySearch(device) >= 0) listOf(device) else emptyList()

    override fun toString(): String = "GiverState(${statements.statements.size} statements)"

    companion object {
        /** The giver's state of [statements], its ends' digests by [primitives]. */
        fun of(
            statements: StatementsHeld,
            primitives: Primitives,
        ): GiverState = GiverState(statements, primitives, IMPLEMENTED_VERSION)
    }
}

// A host proof may replace the whole repair list only if no guest needs repair.
internal fun GiverState.sameGuestRows(known: Ends): Boolean {
    val host = statements.account.host
    return statementRows.size == known.statements.size &&
        statementRows.all { (person, row) -> person == host || known.statements[person] == row }
}

// prev only suggests which ids to try. It need not be complete, and a peer
// can lack a statement behind a tip. Verify the entire remaining row once.
private fun Map<Id, Statement>.purgeDelta(
    mine: StatementRow,
    peer: StatementRow,
    host: Id,
    primitives: Primitives,
): List<Id>? {
    val count = (mine.count - peer.count).toInt() // Positive and at most this map's size.
    var tip = (mine.tips - peer.tips.toSet()).singleOrNull()
    val extra = HashMap<Id, Purge>()
    while (tip != null && extra.size < count && tip !in extra) {
        val purge = this[tip] as? Purge ?: break
        extra[tip] = purge
        tip = purge.base.prev.singleOrNull()
    }
    if (extra.size != count) return null
    val remaining = values.filter { it.id !in extra }
    return if (remaining.statementRow(primitives) == peer) {
        extra.values.sortedWith(sessionOrder(host)).map { it.id }
    } else {
        null
    }
}

/**
 * What a peer may hold of one signer, tried in order, each hashed only where
 * its size is the peer's count: the first whose count and digest are those of [row] is what the
 * peer holds, unless the hash collides. A wrong, missing or foreign `prev` can cost a match and
 * cannot make one wrong. Each walk visits an id once and follows only `prev` ids of [mine].
 *
 * @param mine what the giver counts of the signer, by id.
 * @param tips the giver's tips of the signer: those of [mine] none of [mine] names in `prev`.
 * @param row the peer's row of the signer.
 * @param unknown the tips of [row] outside [mine], in every candidate by id alone.
 */
private class HeldCandidates(
    private val mine: Map<Id, Statement>,
    private val tips: List<Id>,
    private val row: StatementRow,
    private val unknown: Set<Id>,
    private val primitives: Primitives,
) {
    private val shown = row.tips.toSet()
    private val known = row.tips.filter { it in mine }

    /** The most any candidate holds: all of [mine] and [unknown]. */
    private val most = mine.size.toULong() + unknown.size.toULong()

    /** What [known] reach by `prev` inside [mine], [known] among them. */
    private val closure: Set<Id> = walk(known) { id -> mine.getValue(id).base.prev.filter { it in mine } }

    /** The first candidate the peer's row proves, with [unknown]; null where none is. */
    fun accepted(): Set<Id>? = sequenceOf<() -> Set<Id>?>({ closure }, ::closureWithGaps, ::allOfMine, ::newestLeftOut)
        .mapNotNull { candidate -> candidate() }
        .firstOrNull(::reproduces)
        ?.plus(unknown)

    /** [held] and [unknown] have the peer's count and digest: compared by size before a hash. */
    private fun reproduces(held: Set<Id>): Boolean = held.size.toULong() + unknown.size.toULong() == row.count &&
        StatementRow.of(row.tips, held + unknown, primitives) == row

    /**
     * The closure less each statement that is not a tip of the peer's and from which one is
     * reached: a peer that shows a tip holds nothing that names it. A device that took new tips
     * before what lies behind them shows this. Tried where the closure is too large and the peer
     * shows two tips or more of [mine].
     */
    private fun closureWithGaps(): Set<Id>? {
        if (known.size < 2 || closure.size.toULong() + unknown.size.toULong() <= row.count) return null
        val naming = HashMap<Id, MutableList<Id>>()
        closure.forEach { id ->
            mine.getValue(id).base.prev.forEach { prev ->
                if (prev in closure) naming.getOrPut(prev) { ArrayList() } += id
            }
        }
        val reach = walk(known) { id -> naming[id].orEmpty() }
        return closure.filterTo(HashSet()) { it in shown || it !in reach }
    }

    /** All of [mine]: the peer holds it and its own tips beside. Tried where it shows a tip the giver lacks. */
    private fun allOfMine(): Set<Id>? = mine.keys.takeIf { unknown.isNotEmpty() && closure.size < mine.size }

    /**
     * [mine] less its newest, as many as the peer's count leaves over, found from the one tip of
     * [tips] the peer does not show by single `prev` steps: each step but the last needs exactly
     * one `prev` id of [mine]. A tip the peer shows is never left out.
     */
    private fun newestLeftOut(): Set<Id>? {
        val tip = tips.filter { it !in shown }.singleOrNull()
        if (tip == null || row.count >= most || most - row.count > mine.size.toULong()) return null
        val count = (most - row.count).toInt()
        val newest = LinkedHashSet<Id>()
        var at: Id? = tip
        while (at != null && newest.size < count) {
            if (at in shown || !newest.add(at)) break
            at = if (newest.size < count) mine.getValue(at).base.prev.filter { it in mine }.singleOrNull() else null
        }
        return if (newest.size == count) mine.keys - newest else null
    }
}

/** The ids reached from [from], [from] among them, each next by [next]: iterative, each id once. */
private inline fun walk(
    from: List<Id>,
    next: (Id) -> List<Id>,
): Set<Id> {
    val reached = HashSet<Id>()
    val stack = ArrayDeque<Id>()
    from.forEach { if (reached.add(it)) stack.addLast(it) }
    while (stack.isNotEmpty()) {
        next(stack.removeAt(stack.lastIndex)).forEach { if (reached.add(it)) stack.addLast(it) }
    }
    return reached
}

/** The summary for one signer, also used to check the set left after omitting purges. */
private fun List<Statement>.statementRow(primitives: Primitives): StatementRow {
    val named = flatMapTo(HashSet()) { it.base.prev }
    val held = map { it.id }
    return StatementRow.of(tips = held.filter { it !in named }, held = held, primitives = primitives)
}
