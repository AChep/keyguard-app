package com.artemchep.keyguard.feature.nativeaccount.item

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderVerdicts
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey

/**
 * One field of an item, by the field rule.
 *
 * @property winner the entry whose value the field takes; null where the field has no entry
 * that counts, or where every one of them has seen another.
 * @property alsoThere the other entries no counting one has seen: the app shows them with the
 * item.
 * @property names what a change to the field names in `replaces`: the winner, the ones also
 * there, and of the held entries for the field that the device cannot tell yet, those no other
 * entry for the field has seen.
 */
data class Field(
    val winner: Id?,
    val alsoThere: Set<Id>,
    val names: Set<Id>,
    val pendingCut: Boolean = false,
) {
    companion object {
        /** No earlier value may be shown or acknowledged while a removal is unresolved. */
        val Pending = Field(null, emptySet(), emptySet(), pendingCut = true)
    }
}

/**
 * The items a device reads off the headers it holds.
 *
 * @property items each item some readable header changes, by the field rule.
 * @property fields every field some readable header sets or deletes, of an item no `purge`
 * names.
 * @property lacking per item, what a held entry of it names in `replaces` and the device lacks:
 * what it asks for.
 */
class Fields private constructor(val items: Map<ItemKey, ItemFields>) {
    val fields: Map<FieldKey, Field> = items.entries
        .flatMap { (item, fields) -> fields.fields.map { (path, field) -> FieldKey(item, path) to field } }
        .toMap()

    val lacking: Map<ItemKey, Set<Id>> = items
        .mapValues { it.value.lacking }
        .filterValues { it.isNotEmpty() }

    companion object {
        /** The fields of the readable headers of [verdicts], of items that [purged] does not name. */
        fun of(
            holdings: Holdings,
            verdicts: HeaderVerdicts,
            purged: Set<ItemKey>,
        ): Fields {
            val readable = verdicts.readable
            val items = readable.values
                .groupBy { ItemKey(holdings.collectionOf(it), it.change.item) }
                .mapValues { (item, headers) ->
                    ItemFields.of(headers, verdicts.verdicts::get, readable::containsKey, purged = item in purged)
                }
            return Fields(items)
        }
    }
}

/**
 * One item by the field rule, read off the headers of it the device reads.
 *
 * @property fields every field one of those headers sets or deletes, by its path; none where
 * a `purge` names the item.
 * @property counting the entries that count for each of those fields.
 * @property lacking what one of those headers names in `replaces` and the device lacks: what
 * it asks for.
 */
class ItemFields private constructor(
    val fields: Map<FieldPath, Field>,
    val counting: Map<FieldPath, List<Id>>,
    val lacking: Set<Id>,
    private val headers: Map<Id, EntryHeader>,
) {
    /**
     * What [entry] has seen: the entries of the same item it names
     * in `replaces`, and what those have seen, whether or not they count; also one it names
     * that the device lacks, beyond which nothing is followed.
     */
    fun seenBy(entry: Id): Set<Id> = seenFrom(listOf(entry), lacking, excludeSelf = false) {
        headers[it]?.change?.replaces
    }

    /** A winner always comes from the readable headers indexed when the field was resolved. */
    internal fun winningHeader(path: FieldPath): EntryHeader? = fields[path]?.winner?.let(headers::getValue)

    /** Filter candidates against the same readable headers used by the replacement walk. */
    internal fun sourcesFor(
        path: FieldPath,
        include: (EntryHeader) -> Boolean,
    ): List<Id> = counting[path].orEmpty().filter { include(headers.getValue(it)) }

    /** Entries seen by at least one different source, including through void entries. */
    internal fun seenByOthers(sources: List<Id>): Set<Id> = seenFrom(sources, lacking) { headers[it]?.change?.replaces }

    companion object {
        /** An item of which the device reads no header. */
        val None = ItemFields(emptyMap(), emptyMap(), emptySet(), emptyMap())

        /**
         * The item of [headers], every header of it the device reads, with the [verdict] on each.
         * [isReadable] says whether the device reads a header that is not among them, which is
         * then a header of another item. An item that is [purged] has no fields.
         */
        fun of(
            headers: Collection<EntryHeader>,
            verdict: (Id) -> EntryVerdict?,
            isReadable: (Id) -> Boolean,
            purged: Boolean,
        ): ItemFields {
            val byId = headers.associateBy { it.id }
            val live = if (purged) emptyList() else headers
            val counting = byField(live) { verdict(it) == EntryVerdict.Counts }
            val blocked = byField(live) { verdict(it) == EntryVerdict.PendingCut }
            val undecided = byField(live) { verdict(it) == EntryVerdict.CannotTell }
            val lacking = headers.asSequence()
                .flatMap { it.change.replaces }
                .filterTo(mutableSetOf()) { it !in byId && !isReadable(it) }
            // Fields edited together often have identical candidates. Only the decision is
            // shared. Whether a winner sets or deletes the path is still judged per field.
            val decisions = FieldDecisions(lacking, { byId[it]?.change?.replaces }) { byId.getValue(it).change.time }
            val fields = (counting.keys + undecided.keys + blocked.keys).associateWith { path ->
                if (path in blocked) return@associateWith Field.Pending
                val counts = counting[path].orEmpty()
                val pending = undecided[path].orEmpty()
                decisions.field(counts, pending)
            }
            return ItemFields(fields, counting, lacking, byId)
        }
    }
}

/** The entries of [headers] that [accept] takes, for each field they set or delete. */
private fun byField(
    headers: Collection<EntryHeader>,
    accept: (Id) -> Boolean,
): Map<FieldPath, List<Id>> {
    val result = mutableMapOf<FieldPath, MutableList<Id>>()
    for (header in headers) {
        if (!accept(header.id)) continue
        for (path in header.change.fields) result.getOrPut(path) { mutableListOf() }.add(header.id)
    }
    return result
}

/**
 * Walk the replacement graph from all sources together. Remember the first source
 * reaching each id, then null once a second source reaches it. Two suffice even for
 * cycles, since at most one source can be the id itself. Each edge is followed at
 * most twice. A readable entry of another item is neither reachable through [replaces] nor in [lacking].
 */
internal fun seenFrom(
    sources: List<Id>,
    lacking: Set<Id>,
    excludeSelf: Boolean = true,
    replaces: (Id) -> Collection<Id>?,
): Set<Id> {
    if (sources.isEmpty()) return emptySet()
    val from = HashMap<Id, Id?>()
    val pending = ArrayList<Id>()
    for (source in sources) {
        pending.addAll(replaces(source) ?: continue)
        while (pending.isNotEmpty()) {
            val next = pending.removeAt(pending.lastIndex)
            val links = replaces(next)
            if (links == null && next !in lacking) continue
            if (from.recordSource(next, source) && links != null) {
                pending.addAll(links)
            }
        }
    }
    if (excludeSelf) {
        for (source in sources) {
            if (from[source] == source) from.remove(source)
        }
    }
    return from.keys
}

/** Propagate a first or second distinct source to this entry's ancestors. */
private fun MutableMap<Id, Id?>.recordSource(
    entry: Id,
    source: Id,
): Boolean {
    if (entry in this) {
        val first = this[entry]
        if (first == null || first == source) return false
        this[entry] = null
    } else {
        this[entry] = source
    }
    return true
}

/** Identical candidate lists share a decision, including across pages of one item's history. */
internal class FieldDecisions(
    private val lacking: Set<Id>,
    private val replaces: (Id) -> Collection<Id>?,
    private val time: (Id) -> ULong,
) {
    private val decisions = mutableMapOf<Pair<List<Id>, List<Id>>, Field>()

    /** A lone candidate always survives, even when a cycle leads back to it. */
    private fun unseen(candidates: List<Id>): List<Id> = if (candidates.size < 2) {
        candidates
    } else {
        candidates - seenFrom(candidates, lacking, replaces = replaces)
    }

    /** Of the counting entries no other has seen, the latest time wins, then the higher id. */
    fun field(
        counting: List<Id>,
        undecided: List<Id>,
    ): Field = decisions.getOrPut(counting to undecided) {
        val rest = unseen(counting)
        val winner = rest.maxWithOrNull(compareBy<Id>(time, { it }))
        val names = rest.toMutableSet()
        val alsoThere = names - setOfNotNull(winner)
        if (undecided.isNotEmpty()) names += unseen(counting + undecided)
        Field(winner, alsoThere, names)
    }
}
