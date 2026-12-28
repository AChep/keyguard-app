package com.artemchep.keyguard.feature.nativeaccount.keep

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.RemovalLists
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.item.Field
import com.artemchep.keyguard.feature.nativeaccount.item.HeldItem
import com.artemchep.keyguard.feature.nativeaccount.item.ItemFields
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.item.heldItems
import com.artemchep.keyguard.feature.nativeaccount.item.shown
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.FieldAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * The one kept copy of a collection that shows, worked out from the copies a device fixed of it.
 *
 * @property collection the collection.
 * @property items every item some copy has, with its answer in the form the module gives for
 * an item a device reads: each field's current entry and what is also there, and what it shows.
 * A copy asks for nothing, so no item lacks anything, and nothing is due for erasure.
 * @property beside what shows with each field of [items] beside that answer, by the field.
 * @property verdicts the answer on each header the merged copy reads.
 * @property keptBeside the void `deviceAdd` statements kept beside their headers: those of the
 * copies, and each one the merged statements make void.
 */
data class MergedCopy(
    val collection: Id,
    val items: Map<ItemKey, ItemAnswer>,
    val beside: Map<FieldKey, KeptBeside>,
    val verdicts: Map<Id, EntryVerdict>,
    val keptBeside: Set<Id>,
)

/**
 * What shows with a field of an item of a kept copy, beside its current entry and what is also
 * there. The four sets do not meet.
 *
 * @property withItem values current in one copy and not current in the merged one, that the
 * merged copy's current entry has not seen: they show with the item.
 * @property seen values current in one copy that the merged copy's current entry has seen:
 * they do not show. Where the field shows as not received, or shows nothing, nothing is seen.
 * @property ownLeftOut the person's own entries of the field that a removal made void, as
 * values that are also there, unless the merged copy's current entry has seen them, as above;
 * none of [withItem] and [seen].
 * @property cannotTell the entries of the field the merged copy cannot tell: they show with the
 * item, none of them as current; none of [withItem] and [seen].
 */
data class KeptBeside(
    val withItem: Set<Id>,
    val seen: Set<Id>,
    val ownLeftOut: Set<Id>,
    val cannotTell: Set<Id>,
)

/**
 * The merged reading of [copies], the kept copies of one collection of one person: as one
 * device would read it that held all of them, with one exception, an item that a `purge` took
 * out of one copy stays if another copy has it. It is a function of the set:
 * the order the copies come in, and a copy given twice, change nothing.
 *
 * - The items are those some copy has, read under every statement of the copies but the
 *   `purge` statements, with every header of them. A `deviceAdd` those statements make void is
 *   kept beside its headers, as a device that took them would keep it.
 * - So an entry is current only if it is inside every cut-off any of the copies held, also
 *   where that copy never held the entry, and a payload any copy holds is held.
 * - A value current in one copy and not in the merged one shows with the item, unless the entry
 *   that gives the merged copy its current value has seen it ([KeptBeside]).
 * - The person's own entries that a removal made void show as also there, also in a field that
 *   nothing else sets or deletes, unless the current entry has seen them.
 */
fun mergedCopy(copies: Collection<KeptCopy>): MergedCopy {
    val set = copies.toSet()
    require(set.isNotEmpty()) { "A merged copy is of one copy or more." }
    val first = set.first()
    require(set.all { it.account == first.account && it.person == first.person && it.collection == first.collection }) {
        "The copies merged are of one account, one person and one collection."
    }
    val holdings = mergedHoldings(set.map { it.asHoldings() })
    val answers = DeviceAnswers.of(holdings)
    val readings = set.map(::readCopy)
    val items = readings.flatMapTo(mutableSetOf()) { it.items }
    val wasCurrent = readings
        .flatMap { it.current.entries }
        .groupBy({ it.key }, { it.value })
        .mapValues { it.value.toSet() }
    val held = heldItems(holdings, answers.headers, answers.fields)
    val reader = MergedItems(holdings, answers, wasCurrent)
    val read = items.associateWith { item -> reader.read(item, held[item]) }
    return MergedCopy(
        collection = first.collection,
        items = read.mapValues { it.value.first },
        beside = read.values.flatMap { it.second.entries }.associate { it.key to it.value },
        verdicts = answers.headers.verdicts,
        keptBeside = holdings.keptBeside.keys,
    )
}

/**
 * Every statement and header of [copies] but the `purge` statements, as one device would hold
 * them. Where two copies hold one object in two forms, one with a signature checked and one
 * without, the merged copy holds what any of them checked ([joinHeader], [joinStatement]): what
 * it reads does not depend on the order of the copies.
 */
private fun mergedHoldings(
    copies: Collection<Holdings>,
    writers: Set<Id> = buildSet { copies.forEach { copy -> copy.headers.values.mapTo(this) { it.device } } },
): Holdings {
    val first = copies.first()
    val forms = copies
        .flatMap { it.statements.values + it.keptBeside.values }
        .groupBy { it.id }
        .mapValues { joinStatement(it.value) }
    val statements = copies.flatMapTo(mutableSetOf()) { it.statements.keys }.associateWith(forms::getValue)
    val headers = copies.flatMap { it.headers.values }.groupBy { it.id }.mapValues { joinHeader(it.value) }
    val lists = RemovalLists(statements.values, first.account.host)
    val madeVoid = statements.values
        .filter { add -> add is DeviceAdd && add.id in writers && lists.voids(add) }
        .mapTo(mutableSetOf()) { it.id }
    val keptBeside = (copies.flatMapTo(mutableSetOf()) { it.keptBeside.keys } + madeVoid).associateWith(forms::getValue)
    return Holdings(
        account = first.account,
        person = first.person,
        device = copies.map { it.device }.distinct().singleOrNull(),
        statements = statements.filterValues { it !is Purge && it.id !in madeVoid },
        keptBeside = keptBeside,
        headers = headers,
        payloads = copies.flatMapTo(mutableSetOf()) { it.payloads },
        erased = emptySet(),
        foundVoid = emptySet(),
    )
}

/**
 * The statement side of [mergedCopy] for the row writer. The caller scans the
 * frozen headers separately and supplies every writer, including named headers
 * of other chains. A checked signature in any copy suffices.
 */
fun mergedStatements(
    copies: Collection<StatementsHeld>,
    writers: Set<Id>,
): StatementsHeld {
    val sources = copies.map { it.asHoldings }
    val first = sources.first()
    require(sources.all { it.account == first.account && it.person == first.person })
    return StatementsHeld.of(mergedHoldings(sources, writers))
}

/**
 * One header of [forms], all of one id, so of the same bytes: they differ at most in whether its
 * signature was checked. The checked form, where any is.
 */
private fun joinHeader(forms: List<EntryHeader>): EntryHeader = forms.firstOrNull { it.signed } ?: forms.first()

/**
 * One statement of [forms], all of one id, so of the same bytes: they differ at most in what a
 * check of a signature found. The form whose person's signature checked, where any is (its keys
 * part is read only then); of a `deviceAdd`, also the device's own signature, its key, its label
 * and its platform where any form has them.
 */
private fun joinStatement(forms: List<Statement>): Statement {
    val form = forms.firstOrNull { it.personSigned } ?: forms.first()
    if (form !is DeviceAdd) return form
    val adds = forms.filterIsInstance<DeviceAdd>()
    return form.copy(
        deviceSigned = adds.any { it.deviceSigned },
        signKey = adds.firstNotNullOfOrNull { it.signKey },
        label = adds.firstNotNullOfOrNull { it.label },
        platform = adds.firstNotNullOfOrNull { it.platform },
    )
}

/** The person's own edit made void by a removal, excluding headers that fail rule 1 or 2. */
internal inline fun Holdings.isOwnLeftOut(
    header: EntryHeader,
    verdict: EntryVerdict?,
    fails: (EntryHeader) -> Boolean,
): Boolean = verdict == EntryVerdict.Void && !fails(header) && statement(header.device)?.by == person

/** Only a received value or a deletion can hide edits the winner has seen. */
internal val Shown.hidingWinner: Id?
    get() = when (this) {
        is Shown.Value -> entry
        is Shown.Deleted -> entry
        Shown.Absent, is Shown.NotReceived -> null
    }

/** Reads the items of a merged copy, see [mergedCopy]. */
private class MergedItems(
    private val holdings: Holdings,
    private val answers: DeviceAnswers,
    private val wasCurrent: Map<FieldKey, Set<Id>>,
) {
    private val pathsWereCurrent = wasCurrent.keys.groupBy({ it.item }, { it.path })

    /**
     * The fields of [key]: each one an entry the merged copy reads, counting or one it cannot
     * tell, sets or deletes; each one that was current in a copy; and each one only the person's
     * own entries that a removal made void set or delete, which show as also there.
     */
    fun read(
        key: ItemKey,
        item: HeldItem?,
    ): Pair<ItemAnswer, Map<FieldKey, KeptBeside>> {
        val fields = item?.fields?.fields.orEmpty()
        val ownLeftOut = item?.let { held -> held.headers.values.filter { isOwnLeftOut(it, held) } }.orEmpty()
        val paths = fields.keys + pathsWereCurrent[key].orEmpty() + ownLeftOut.flatMap { it.change.fields }
        val read = paths.associateWith { path -> field(key, item ?: noItem(key), path, fields[path] ?: NO_FIELD) }
        val answer = ItemAnswer(
            fields = read.mapValues { it.value.first },
            lacking = emptySet(),
            payloads = item?.payloads.orEmpty().associateWith { emptySet() },
        )
        return answer to read.entries.associate { (path, it) -> FieldKey(key, path) to it.second }
    }

    private fun field(
        key: ItemKey,
        item: HeldItem,
        path: FieldPath,
        field: Field,
    ): Pair<FieldAnswer, KeptBeside> {
        val winner = item.fields.winningHeader(path)
        val shown = shown(path, winner, purged = false, holdsPayload = holdings.payloads::contains)
        val was = wasCurrent[FieldKey(key, path)].orEmpty()
        val seenByWinner = shown.hidingWinner?.let(item.fields::seenBy).orEmpty()
        val seen = was intersect seenByWinner
        val ofField = item.headers.values.filter { path in it.change.fields }
        val ownLeftOut = ofField
            .filter { isOwnLeftOut(it, item) }
            .mapTo(mutableSetOf()) { it.id } - was - seenByWinner
        val cannotTell = ofField
            .filter {
                val verdict = item.verdicts[it.id]
                verdict == EntryVerdict.CannotTell || verdict == EntryVerdict.PendingCut
            }
            .mapTo(mutableSetOf()) { it.id } - was
        val beside = KeptBeside(
            withItem = was - setOfNotNull(field.winner) - field.alsoThere - seen,
            seen = seen,
            ownLeftOut = ownLeftOut,
            cannotTell = cannotTell,
        )
        return FieldAnswer(field, shown) to beside
    }

    private fun isOwnLeftOut(
        header: EntryHeader,
        item: HeldItem,
    ): Boolean = holdings.isOwnLeftOut(header, item.verdicts[header.id]) { it.id in answers.headers.failing }

    /** An item some copy has of which the merged copy holds no header: it has none of its own. */
    private fun noItem(key: ItemKey) = HeldItem(key, emptyMap(), emptyMap(), ItemFields.None, emptySet())

    private companion object {
        /** A field no entry that the merged copy reads sets or deletes. */
        val NO_FIELD = Field(winner = null, alsoThere = emptySet(), names = emptySet())
    }
}
