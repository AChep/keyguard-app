package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id

// An Ends message or a bundle may not fit one message, so it is
// sent in as many parts as it needs, `more` absent on the last. A row for one person or one
// chain may come in several parts, each part of a person's row with its count and digest. The
// receiver joins them (Ends.plus, Bundle.plus).
//
// The sizes below are upper bounds of what each piece adds to the encoding, so that a part is
// never larger than its limit: a list's head is counted at its largest, five bytes.

/** A map's head with fewer than 24 keys, a key below 24, and `more`. */
private const val MAP_HEAD = 1
private const val FIELD = 1 + 5
private const val MORE = 2
private const val ID_ITEM = 2 + ID_SIZE
private const val HEAD = 5

/** An unsigned integer at its largest: its head and eight bytes. */
private const val UINT = 9

/** A row `[person, [id]]` of removals before its ids: the row's head, the person, the head of its ids. */
private const val REMOVAL_ROW = 1 + ID_ITEM + HEAD

/**
 * A row `[person, [id], count, digest]` before its ids: the row's head, the person, the head of
 * its ids, the count and the digest.
 */
private const val PERSON_ROW = 1 + ID_ITEM + HEAD + UINT + ID_ITEM

/** A row `[dev, auth, [id]]` before its ids. */
private const val CHAIN_ROW = 1 + 2 * ID_ITEM + HEAD

/** The two fields of ends, inside a bundle: the key, the map's head, and its two fields. */
private const val ENDS_IN_BUNDLE = 1 + MAP_HEAD + 2 * FIELD

/** Splits ends and bundles into the parts a session sends. */
object Parts {
    /**
     * [ends] in parts, each of which is at most [limit] bytes as encoded in an Ends message,
     * `more` on every part but the last. Ends that name nothing are one part.
     */
    fun ends(
        ends: Ends,
        limit: Int = MESSAGE_BYTES_LIMIT,
    ): List<SessionMessage.EndsPart> {
        val parts = Splitter(limit, base = MAP_HEAD + 2 * FIELD + MORE)
        ends.statements.forEach { (person, row) -> row.tips.forEach { parts.statementEnd(person, row, it) } }
        ends.chains.forEach { (chain, ids) -> ids.forEach { parts.chainEnd(chain, it) } }
        val built = parts.finish().map { it.ends() }
        return built.mapIndexed { index, part -> SessionMessage.EndsPart(part, more = index < built.lastIndex) }
    }

    /**
     * [bundle] in parts, each of which is at most [limit] bytes as encoded in a Bundle message,
     * `more` on every part but the last; the lists in the order of the bundle's fields, each
     * element whole. An empty bundle is one part. A part carries in `deviceAdds` each
     * `deviceAdd` its own rows name, once: one that two parts need goes in both, and is counted
     * in each. A row of `entries` that does not fit a part with the `deviceAdd`s it names goes
     * as several rows of that entry, one after the other: the first with its payload and
     * `deviceAdd`, each with as many of the headers that come with it as fit, in their order;
     * the receiver reads the rows of one entry together. One object larger than a part can hold
     * is the caller's error: an object is at most 256 KiB.
     */
    fun bundle(
        bundle: Bundle,
        limit: Int = MESSAGE_BYTES_LIMIT,
    ): List<SessionMessage.BundlePart> {
        val base = bundleOverhead(bundle)
        val parts = Splitter(limit, base)
        bundle.removals.forEach { (person, ids) -> ids.forEach { parts.removal(person, it) } }
        bundle.statements.forEach { parts.element(objectSize(it)) { statements += it } }
        bundle.entries
            .flatMap { rowsOf(it, room = limit - base) }
            .forEach { row ->
                val adds = deviceAddsOf(row)
                parts.add({ part -> entrySize(row) + adds.filter { it !in part.deviceAdds }.sumOf(::objectSize) }) {
                    entries += row
                    deviceAdds += adds
                }
            }
        bundle.payloads.forEach { parts.element(objectSize(it)) { payloads += it } }
        bundle.asks.forEach { parts.element(1 + HEAD + ID_ITEM) { asks += it } }
        bundle.names.forEach { parts.element(objectSize(it)) { names += it } }
        bundle.icons.forEach { parts.element(objectSize(it)) { icons += it } }
        bundle.boxes.forEach { parts.element(objectSize(it)) { boxes += it } }
        bundle.ends.statements.forEach { (person, row) ->
            row.tips.forEach { parts.statementEnd(person, row, it) }
        }
        bundle.ends.chains.forEach { (chain, ids) -> ids.forEach { parts.chainEnd(chain, it) } }
        val built = parts.finish().map { it.bundle() }
        return built.mapIndexed { index, part -> SessionMessage.BundlePart(part, more = index < built.lastIndex) }
    }

    private fun bundleOverhead(bundle: Bundle): Int {
        // Reserve the nested map in every part of a bundle with ends, including when fitting rows.
        val ends = if (bundle.ends.isEmpty) 0 else ENDS_IN_BUNDLE
        // Preserve the existing frame budget when the optional icon field is absent.
        val fields = BUNDLE_FIELDS.size - 1 - if (bundle.icons.isEmpty()) 1 else 0
        return MAP_HEAD + fields * FIELD + MORE + ends
    }

    /**
     * [entry] as rows that each fit [room] with the `deviceAdd`s they name, where it does not
     * itself: in a part of its own, a row carries each of those.
     */
    private fun rowsOf(
        entry: BundleEntry,
        room: Int,
    ): List<BundleEntry> {
        if (sizeAlone(entry) <= room) return listOf(entry)
        val rows = mutableListOf(entry.copy(named = emptyList()))
        val named = mutableListOf<MutableList<NamedHeader>>(mutableListOf())
        val adds = HashSet<PublicBytes>()
        entry.deviceAdd?.let(adds::add)
        var size = sizeAlone(rows.first())
        entry.named.forEach { one ->
            val cost = { objectSize(one.header) + (one.deviceAdd?.takeIf { it !in adds }?.let(::objectSize) ?: 0) }
            if (size + cost() > room && (named.last().isNotEmpty() || rows.size == 1)) {
                rows += BundleEntry(header = entry.header)
                named += mutableListOf<NamedHeader>()
                adds.clear()
                size = sizeAlone(rows.last())
            }
            size += cost()
            named.last() += one
            one.deviceAdd?.let(adds::add)
        }
        return rows.zip(named) { row, list -> row.copy(named = list) }
    }

    private fun objectSize(bytes: PublicBytes): Int = HEAD + bytes.size

    /** A row of `entries` as encoded, without the `deviceAdd`s it names: those go in `deviceAdds`. */
    private fun entrySize(entry: BundleEntry): Int = MAP_HEAD + FIELD + objectSize(entry.header) +
        (entry.payload?.let { FIELD + objectSize(it) } ?: 0) +
        FIELD + entry.named.sumOf { objectSize(it.header) }

    /** A row with each `deviceAdd` it names: what it takes of a part of its own. */
    private fun sizeAlone(entry: BundleEntry): Int = entrySize(entry) + deviceAddsOf(entry).sumOf(::objectSize)

    /** The `deviceAdd`s [entry]'s headers name, each once. */
    private fun deviceAddsOf(entry: BundleEntry): Set<PublicBytes> = buildSet { entry.collectDeviceAdds(this) }
}

/** One part as it is filled. */
private class Part {
    val removals = LinkedHashMap<Id, MutableList<Id>>()
    val statements = mutableListOf<PublicBytes>()
    val entries = mutableListOf<BundleEntry>()
    val payloads = mutableListOf<PublicBytes>()
    val asks = mutableListOf<Ask>()
    val names = mutableListOf<PublicBytes>()
    val icons = mutableListOf<PublicBytes>()
    val boxes = mutableListOf<PublicBytes>()

    /** The `deviceAdd`s its rows name: each goes once in the part's `deviceAdds`, which the rows carry. */
    val deviceAdds = HashSet<PublicBytes>()

    /** The tips of each person that went in this part. */
    val statementEnds = LinkedHashMap<Id, MutableList<Id>>()

    /** The row of each person of [statementEnds]: each part of it carries its count and digest. */
    val statementRows = HashMap<Id, StatementRow>()
    val chainEnds = LinkedHashMap<ChainId, MutableList<Id>>()

    var empty = true

    fun ends(): Ends = Ends.of(
        statementEnds.mapValues { (person, tips) -> statementRows.getValue(person).copy(tips = tips) },
        chainEnds,
    )

    fun bundle(): Bundle = Bundle(
        removals = removals,
        statements = statements,
        entries = entries,
        payloads = payloads,
        asks = asks,
        names = names,
        icons = icons,
        boxes = boxes,
        ends = ends(),
    )
}

/** Fills parts in turn: a piece that does not fit what is left of a part starts the next. */
private class Splitter(
    private val limit: Int,
    private val base: Int,
) {
    private val done = mutableListOf<Part>()
    private var part = Part()
    private var used = base

    fun removal(
        person: Id,
        id: Id,
    ) = add({ if (person in it.removals) ID_ITEM else REMOVAL_ROW + ID_ITEM }) {
        removals.getOrPut(person) { mutableListOf() } += id
    }

    /** The tip [id] of [person]'s [row]: a part that holds one of its tips holds its count and digest. */
    fun statementEnd(
        person: Id,
        row: StatementRow,
        id: Id,
    ) = add({ if (person in it.statementEnds) ID_ITEM else PERSON_ROW + ID_ITEM }) {
        statementRows[person] = row
        statementEnds.getOrPut(person) { mutableListOf() } += id
    }

    fun chainEnd(
        chain: ChainId,
        id: Id,
    ) = add({ if (chain in it.chainEnds) ID_ITEM else CHAIN_ROW + ID_ITEM }) {
        chainEnds.getOrPut(chain) { mutableListOf() } += id
    }

    fun element(
        size: Int,
        put: Part.() -> Unit,
    ) = add({ size }, put)

    /** A piece that costs what [cost] says of the part it would go in, which [put] puts there. */
    fun add(
        cost: (Part) -> Int,
        put: Part.() -> Unit,
    ) {
        var size = cost(part)
        if (used + size > limit && !part.empty) {
            done += part
            part = Part()
            used = base
            size = cost(part)
        }
        require(used + size <= limit) { "A piece of $size bytes does not fit a part of $limit bytes." }
        part.put()
        used += size
        part.empty = false
    }

    fun finish(): List<Part> = done + part
}
