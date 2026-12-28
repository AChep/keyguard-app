package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderRules
import com.artemchep.keyguard.feature.nativeaccount.chain.isWholeAfter
import com.artemchep.keyguard.feature.nativeaccount.item.Field
import com.artemchep.keyguard.feature.nativeaccount.item.HeldItem
import com.artemchep.keyguard.feature.nativeaccount.item.ItemFields
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRules
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey

/**
 * Works out what [change] calls for, and only that (a pass must give what a rebuild of the
 * same facts gives). [questions] answer as the device holds things after the change, with each
 * header's facts as they were right before it. After a change a [PassChange] cannot say, the
 * caller runs [rebuild] instead. It reads the statements, and headers only by the questions'
 * indexes:
 *
 * 1. Each header that arrived is read or not by the statements alone, and is whole one step
 *    from the entry before it. A header that became whole makes the headers that name it as
 *    `prev` whole in turn, and so on along the chain.
 * 2. Its verdict follows from the statements, its wholeness and the cut-offs over its chain.
 *    A header that arrived on a chain some removal covers, or that a removal's cut-off names
 *    for any chain, can change what that cut-off shows inside: every header of such a chain
 *    is judged again.
 * 3. The items judged again are those of the headers that arrived, of each header whose
 *    verdict changed, of the headers that name one that arrived in `replaces` (what they lack
 *    changed), and of each payload that arrived or went.
 */
fun pass(
    questions: Questions,
    change: PassChange,
): Outcome = Pass(questions, change).outcome()

/** Reads the fields of [item] from kept facts, checking payloads only for winning setters. */
fun answerItem(
    questions: Questions,
    item: ItemKey,
): FieldAnswers {
    val resolved = ResolvedItem(questions, item)
    val held = mutableMapOf<Id, Boolean>()
    val fields = resolved.fields.answers(resolved.purged) { id ->
        held.getOrPut(id) { questions.payload(id) == PayloadState.Held }
    }
    return PointAnswer(fields)
}

private class PointAnswer(override val fields: Map<FieldPath, FieldAnswer>) : FieldAnswers

/** Winners, alternatives and names for writing and taking, independent of payload presence. */
internal fun resolveFields(
    questions: Questions,
    item: ItemKey,
): Map<FieldPath, Field> = ResolvedItem(questions, item).fields.fields

/** The same field rule over kept facts for a read, or the facts just judged by a pass. */
private class ResolvedItem(
    questions: Questions,
    item: ItemKey,
    facts: PassFacts = PassFacts(questions, emptySet()),
    val purged: Boolean = item in questions.statements().state.purged,
) {
    val headers = questions.item(item).map(facts::remember).associateBy { it.id }
    val verdicts: Map<Id, EntryVerdict>
    val fields: ItemFields

    init {
        val readable = headers.values.filter { facts.isReadable(it.id) }
        verdicts = readable.associate { it.id to checkNotNull(facts.verdictOf(it.id)) }
        fields = ItemFields.of(readable, verdicts::get, facts::isReadable, purged)
    }
}

private class Pass(
    private val questions: Questions,
    private val change: PassChange,
) {
    private val statements = questions.statements()
    private val state = statements.state
    private val rules = HeaderRules(statements.asHoldings, state, statements.keys)
    private val answering = ItemAnswering(state, ErasingRules(statements.asHoldings, state, rules.cutOffs))
    private val facts = PassFacts(questions, change.headers)

    private val arrived: List<EntryHeader> = change.headers.sorted().map { id ->
        val held = requireNotNull(facts.held(id)) { "The change names the header $id, which the device does not hold." }
        facts.arrived(held.header, rules.isReadable(held.header))
    }

    fun outcome(): Outcome {
        settleWholeness()
        judgeVerdicts()
        val changed = facts.changed()
        return Outcome(changed, itemsToJudge(changed.keys).associateWith(::answer))
    }

    private fun answer(item: ItemKey): ItemAnswer {
        val resolved = ResolvedItem(questions, item, facts, purged = item in state.purged)
        val payloads = resolved.headers.keys.filterTo(mutableSetOf()) { questions.payload(it) == PayloadState.Held }
        return answering.answer(HeldItem(item, resolved.headers, resolved.verdicts, resolved.fields, payloads))
    }

    // ---------------------------------------------------------------- rule 3: whole

    /**
     * A header that arrived is not whole until shown so, as it was not while it was missing.
     * From each, wholeness that changed is carried on to the headers that name it as `prev`.
     * The order the headers are taken in does not change where this ends.
     */
    private fun settleWholeness() {
        arrived.forEach { facts.whole[it.id] = false }
        val toVisit = arrived.toMutableList()
        while (toVisit.isNotEmpty()) {
            val header = toVisit.removeAt(toVisit.lastIndex)
            val now = isWholeNow(header)
            if (now != facts.isWhole(header.id)) {
                facts.whole[header.id] = now
                toVisit += questions.following(header.id).map(facts::remember)
            }
        }
    }

    private fun isWholeNow(header: EntryHeader): Boolean {
        if (!facts.isReadable(header.id)) return false
        val previous = header.prev?.let(facts::readableHeader)
        val previousIsWhole = previous != null && facts.isWhole(previous.id)
        return isWholeAfter(header, previous, previousIsWhole, rules::isValid)
    }

    // ---------------------------------------------------------------- the verdicts

    private fun judgeVerdicts() {
        val toJudge = mutableMapOf<Id, EntryHeader>()
        (arrived + facts.whole.keys.map(facts::header)).forEach { toJudge[it.id] = it }
        coveredChainsToJudge().forEach { chain ->
            questions.chain(chain).map(facts::remember).forEach { toJudge[it.id] = it }
        }
        val insides = rules.insides(facts::readableHeader)
        toJudge.values
            .filter { facts.isReadable(it.id) }
            .forEach { facts.verdicts[it.id] = rules.verdict(it, facts.isWhole(it.id), insides) }
    }

    /**
     * The chains whose cut-offs a header that arrived may show something new inside: its own
     * chain, where a removal covers it, and each chain a covering removal's cut-off names it
     * for, which need not be its own.
     */
    private fun coveredChainsToJudge(): Set<ChainId> {
        val readableArrived = arrived.filter { facts.isReadable(it.id) }
        if (readableArrived.isEmpty()) return emptySet()
        val ids = readableArrived.map { it.id }.toSet()
        val namedFor = state.countingOf<CarriesCutOffs>()
            .flatMap { removal ->
                removal.cuts
                    .filter { (chain, cuts) ->
                        cuts.any { named -> named.any(ids::contains) } && covers(removal, chain)
                    }
                    .keys
            }
        val own = readableArrived
            .map { it.chain }
            .filter { rules.cutOffs.covering(it).isNotEmpty() }
        return (namedFor + own).toSet()
    }

    private fun covers(
        removal: CarriesCutOffs,
        chain: ChainId,
    ): Boolean = rules.cutOffs.covering(chain).any { it.id == removal.id }

    // ---------------------------------------------------------------- the items

    private fun itemsToJudge(changed: Set<Id>): Set<ItemKey> {
        val verdictChanged = changed.filter { facts.verdictOf(it) != facts.cached(it)?.verdict }
        val namingArrived = arrived
            .filter { facts.isReadable(it.id) }
            .flatMap { questions.naming(it.id).map(facts::remember) }
        val payloads = (change.payloads + change.erased).mapNotNull { facts.held(it)?.header }
        return (arrived + verdictChanged.map(facts::header) + namingArrived + payloads)
            .map(statements::itemOf)
            .toSet()
    }
}

/**
 * The headers a pass read, and their facts: as the app kept them, from before the change, and
 * as the pass worked them out.
 *
 * @param arrivedIds the headers of the change, which have no kept facts.
 */
private class PassFacts(
    private val questions: Questions,
    private val arrivedIds: Set<Id>,
) {
    /** Every header read so far, by id: null for an id the device does not hold. */
    private val read = mutableMapOf<Id, HeldHeader?>()

    /** Whether the device reads each header that arrived. */
    private val readable = mutableMapOf<Id, Boolean>()

    /** The wholeness and the verdicts the pass worked out, of the headers it judged. */
    val whole = mutableMapOf<Id, Boolean>()
    val verdicts = mutableMapOf<Id, EntryVerdict?>()

    fun held(id: Id): HeldHeader? = if (id in read) read[id] else questions.header(id).also { read[id] = it }

    fun header(id: Id): EntryHeader = checkNotNull(held(id)) { "The header $id went in a pass." }.header

    fun remember(held: HeldHeader): EntryHeader {
        read[held.header.id] = held
        return held.header
    }

    /** Records that [header] arrived, and whether the device reads it. */
    fun arrived(
        header: EntryHeader,
        isReadable: Boolean,
    ): EntryHeader {
        readable[header.id] = isReadable
        return header
    }

    fun readableHeader(id: Id): EntryHeader? = held(id)?.header?.takeIf { isReadable(id) }

    /** The facts as they were before the change; null for a header that arrived with it, or one not held. */
    fun cached(id: Id): HeaderFacts? = held(id)
        ?.takeIf { id !in arrivedIds }
        ?.let { checkNotNull(it.facts) { "The header $id has no facts, and the change does not name it." } }

    fun isReadable(id: Id): Boolean = readable[id] ?: cached(id)?.readable ?: false

    fun isWhole(id: Id): Boolean = whole[id] ?: cached(id)?.whole ?: false

    fun verdictOf(id: Id): EntryVerdict? = if (id in verdicts) verdicts[id] else cached(id)?.verdict

    /** The facts of every header that arrived or that the pass judged, where they differ from the kept ones. */
    fun changed(): Map<Id, HeaderFacts> = (readable.keys + whole.keys + verdicts.keys)
        .associateWith(::now)
        .filter { (id, facts) -> facts != cached(id) }

    private fun now(id: Id): HeaderFacts = if (isReadable(id)) {
        HeaderFacts(readable = true, whole = isWhole(id), verdict = verdictOf(id))
    } else {
        HeaderFacts.Unread
    }
}
