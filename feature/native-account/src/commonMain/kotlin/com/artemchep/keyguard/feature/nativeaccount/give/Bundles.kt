package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.MESSAGE_BYTES_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.NamedHeader
import com.artemchep.keyguard.feature.nativeaccount.codec.Parts
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * The most parts a bundle of a session is sent in, and joined from: what a receiver holds of
 * one bundle before it judges it (the app's choice).
 */
const val BUNDLE_PARTS_LIMIT: Int = 16

/**
 * What a part holds of a bundle's elements beside its own head, counted low: [Parts.bundle]
 * adds an element to a part while it fits.
 */
private const val PART_ROOM: Long = MESSAGE_BYTES_LIMIT - 1024L

/**
 * What a bundle holds of elements, so that [Parts.bundle] never needs more than
 * [BUNDLE_PARTS_LIMIT] parts. It fills each part while the next element fits, so any two parts
 * in a row hold more than a part's room: a bundle of at most eight parts' room needs at most 16.
 */
private const val BUNDLE_BUDGET: Long = (BUNDLE_PARTS_LIMIT / 2 - 1) * PART_ROOM

/** What one entry's rows hold at most: half a bundle, so that it fits one with its removals. */
private const val ENTRY_BUDGET: Long = BUNDLE_BUDGET / 2

/** An object's share of the encoding beside its bytes, counted high. */
private const val OBJECT_OVERHEAD = 16

/** A removal named in a bundle, with its row's share, counted high (37 bytes). */
private const val REMOVAL_COST = 48

/** An ask, counted high: `[what, entry id]`. */
private const val ASK_COST = 48

// Map, nine optional list fields, their list heads and the padding length prefix.
private const val MESSAGE_OVERHEAD = 64L

/**
 * The most a bundle that leaves out a spared statement ([HandOver.spared]) holds of the rest, as
 * the guard counts it: what the bundle counts, [MESSAGE_OVERHEAD] and [REMOVAL_ROW_GUARD] for each
 * signer's row of removals it names. That is no less than what [Parts.bundle] reserves for the
 * rest, so the rest goes as one part of at most 512 KiB as padded. The rest is
 * a subset of the bundle as packed, at its place. Above this the bundle goes whole, as packed.
 */
private const val SPARED_MESSAGE_BYTES = 512L * 1024

/**
 * A signer's row of removals beside its ids, `[person, [id]]`, as [Parts.bundle] reserves it: the
 * guard of [SPARED_MESSAGE_BYTES] counts it, the packing budget does not.
 */
private const val REMOVAL_ROW_GUARD = 40L

/**
 * A soft target for one padded message. Size the mandatory material and all answers
 * first, then fit a prefix of the planned rows. Nothing here drops an object or
 * splits an entry. A large first row goes alone through the normal hard limits.
 * A spared statement ([HandOver.spared]) counts towards the size limit even though its bytes are omitted.
 */
class SliceBudget(
    private val bytes: ObjectBytes,
    private val paddedBytes: Int,
) {
    internal fun rows(
        slice: HandOver,
        planned: Int,
    ): Int {
        if (planned <= 1) return planned
        val chunk = Chunk(slice, singleMessage)
        // Only sizes are counted here. A statement that goes is sized by its bytes, which packing
        // the slice reads again: an [ObjectBytes] that keeps them reads each once. A spared one is
        // sized alone, and its bytes are read only where it goes.
        slice.packed.forEach { id ->
            val spared = id in slice.spared
            val size = if (spared) bytes.statementSize(id) else bytes.statement(id)?.size
            size?.let { chunk.statement(id, it, bytes = null, spared = spared) }
        }
        slice.names.mapNotNullTo(chunk.names, bytes::nameRecord)
        if (slice.giveIcon) bytes.vaultIcon()?.let { chunk.icons += it }
        slice.boxes.mapNotNullTo(chunk.boxes, bytes::recoveryBox)
        chunk.asks += slice.asks
        slice.entries.drop(planned).forEach { Item.Row(it).build(bytes, singleMessage)?.let(chunk::add) }
        slice.payloads.forEach { Item.Payload(it).build(bytes, singleMessage)?.let(chunk::add) }
        var room = paddedBytes - MESSAGE_OVERHEAD - chunk.size
        var count = planned
        for (index in 0 until planned) {
            val row = Item.Row(slice.entries[index]).build(bytes, singleMessage)
            if (row != null) {
                room -= chunk.cost(row) + chunk.removalsCost(row)
                if (room < 0L) {
                    count = maxOf(1, index)
                    break
                }
                chunk.add(row)
            }
        }
        return count
    }

    private companion object {
        // Each deviceAdd appears once in a message, including beside named headers.
        val singleMessage = BundleBudget(BUNDLE_BUDGET, ENTRY_BUDGET, REMOVAL_COST.toLong(), false, 1)
    }
}

/** The bytes the app stored of each object a hand-over names; null for one it no longer holds. */
interface ObjectBytes {
    fun statement(id: Id): PublicBytes?

    /**
     * The size of the statement [id]'s bytes, as [statement] gives them; null where there are
     * none. A spared statement ([HandOver.spared]) is packed by its size, and its bytes are read
     * only where it goes. By default, the size of [statement].
     */
    fun statementSize(id: Id): Int? = statement(id)?.size

    fun header(id: Id): PublicBytes?

    fun payload(id: Id): PublicBytes?

    /** The name record of [person] the device holds: the one the latest statement naming it names. None by default. */
    fun nameRecord(person: Id): PublicBytes? = null

    fun vaultIcon(): PublicBytes? = null

    /** The recovery box of [person] the device keeps. None by default. */
    fun recoveryBox(person: Id): PublicBytes? = null
}

/**
 * The ids of what [toBundles] put in the bundles it made: what the peer is handed once they
 * are given to the stream. An object whose bytes were gone, or that did not fit, is not here.
 */
class BundledIds {
    /** The statements, and the `deviceAdd` of each row and of each header that comes with an entry. */
    val statements: MutableList<Id> = mutableListOf()

    /** The entry of each row: of a chain, or answering an ask. */
    val entries: MutableList<Id> = mutableListOf()

    /** The headers that came with an entry. */
    val named: MutableList<Id> = mutableListOf()

    /** The entries whose payload went: with the entry's row, or alone. */
    val payloads: MutableList<Id> = mutableListOf()

    /**
     * The statements left out because the peer's row proved it holds them, where the list before
     * would have handed them ([HandOver.spared]): their bytes were there, and their bundle did not
     * go whole. None of them went ([PeerHas.addSpared]).
     */
    val spared: MutableList<Id> = mutableListOf()
}

/**
 * [this] hand-over as bundles, in its order, each of which [Parts.bundle] sends in at most
 * [BUNDLE_PARTS_LIMIT] parts: the statements first, in the session's order (removals before the
 * rest), as many bundles as they need. Next come names, the shared icon and recovery boxes,
 * then asks, entries and payloads. So every removal a bundle names goes in it or before it. Each bundle that holds
 * entries, headers or payloads names every removal the taking rule asks for of them, the list
 * never cut short; a bundle of statements alone names none. An object whose bytes are gone is left
 * out, and so is a header that comes with an entry while the giver holds no `deviceAdd` of its
 * `dev`: the bundle must carry the `deviceAdd` of each such header. A `deviceAdd` goes once in
 * each message, whatever number of headers name it there ([BundleBudget.deviceAddCopies]).
 *
 * An entry whose row would not fit one part goes in several rows of that entry in one bundle:
 * the first with its payload and `deviceAdd`, each with as many of the headers that come with
 * it as fit, in the order they are named, so that a header comes after the one that names it
 * (the receiver reads what the rows of one entry name together). Headers that do not fit one
 * bundle are left out: the receiver asks for them once it holds the ones that name them.
 *
 * The statements are packed as [HandOver.packed] lists them: a spared one ([HandOver.spared]) takes
 * its room and moves each boundary as it would if it went, a transition's bundle of its own too,
 * and is not put in. A bundle left with nothing that goes is not made. A bundle whose rest is
 * above [SPARED_MESSAGE_BYTES] goes with its spared statements put back: as packed.
 *
 * [ids], where given, is told the ids of what went in.
 */
fun HandOver.toBundles(
    bytes: ObjectBytes,
    ids: BundledIds? = null,
): List<Bundle> {
    val fitted = fitBundles(bytes, BundleBudget.Session)
    if (ids != null) {
        fitted.bundles.forEach { one ->
            ids.statements += one.ids.statements
            ids.entries += one.ids.entries
            ids.named += one.ids.named
            ids.payloads += one.ids.payloads
        }
        ids.spared += fitted.spared
    }
    return fitted.bundles.map { it.bundle }
}

/**
 * How [fitBundles] fits a hand-over: what a bundle holds of elements, what one entry's rows hold
 * at most, what a signer's row of removals costs beside its ids, and whether a statement or an
 * entry that does not fit a bundle of its own is left out ([Fitted.dropped]) instead of going
 * alone. With [dropsWhatDoesNotFit], an entry whose headers that come with it do not all fit
 * its rows is left out whole too: a session's receiver asks for the rest, and a mailbox item
 * carries no ask for a header.
 *
 * [deviceAddCopies] is how many messages one bundle's `deviceAdd` may go in: a bundle carries
 * each once, and so does each part of it, each with the `deviceAdd`s its own rows name. A
 * `deviceAdd` is counted once for each header that names it, up to that many times: once in a
 * mailbox item, at most once per part of a session's bundle.
 */
internal class BundleBudget(
    val bundle: Long,
    val entry: Long,
    val removalRow: Long,
    val dropsWhatDoesNotFit: Boolean,
    val deviceAddCopies: Int,
    // Allow a single complete unit through for exact measurement by the mailbox packer.
    val alone: Long = bundle,
) {
    companion object {
        /** A session's: 16 parts of 1 MiB ([BUNDLE_PARTS_LIMIT]), each with the `deviceAdd`s its rows name. */
        val Session = BundleBudget(
            bundle = BUNDLE_BUDGET,
            entry = ENTRY_BUDGET,
            removalRow = 0L,
            dropsWhatDoesNotFit = false,
            deviceAddCopies = BUNDLE_PARTS_LIMIT,
        )
    }
}

/** One bundle [fitBundles] made, with the ids of what went in it. */
internal class FittedBundle(
    val bundle: Bundle,
    val ids: BundledIds,
)

/**
 * What [fitBundles] made: the bundles in order; the statements and entries that do not fit a
 * bundle of their own by the budget, with what they must name; those whose bytes are gone; and
 * the spared statements left out ([BundledIds.spared]).
 */
internal class Fitted(
    val bundles: List<FittedBundle>,
    val dropped: List<Id>,
    val gone: List<Id>,
    val spared: List<Id> = emptyList(),
)

/** The work of [toBundles], by [budget]. */
internal fun HandOver.fitBundles(
    bytes: ObjectBytes,
    budget: BundleBudget,
): Fitted {
    val fitter = Fitter(this, budget, bytes)
    packed.forEach { id ->
        if (id in spared) {
            fitter.statement(id, bytes.statementSize(id), statement = null)
        } else {
            bytes.statement(id).let { fitter.statement(id, it?.size, it) }
        }
    }
    names.mapNotNull(bytes::nameRecord).forEach { fitter.other(it) { names += it } }
    if (giveIcon) bytes.vaultIcon()?.let { fitter.other(it) { icons += it } }
    boxes.mapNotNull(bytes::recoveryBox).forEach { fitter.other(it) { boxes += it } }
    asks.forEach(fitter::ask)
    val items = entries.map { Item.Row(it) } + payloads.map { Item.Payload(it) }
    items.forEach { item -> item.build(bytes, budget)?.let(fitter::built) ?: fitter.gone(item.id) }
    return fitter.finish()
}

/** Fills bundles in the hand-over's order: what does not fit what is left of one starts the next. */
private class Fitter(
    private val handOver: HandOver,
    private val budget: BundleBudget,
    /** What a spared statement put back is read from ([Chunk.fitted]). */
    private val bytes: ObjectBytes,
) {
    private val bundles = mutableListOf<FittedBundle>()
    private val dropped = mutableListOf<Id>()
    private val gone = mutableListOf<Id>()
    private val sparedOut = mutableListOf<Id>()
    private var current = Chunk(handOver, budget)

    private fun fit(size: Long) = fit { size }

    /** What does not fit what is left of the bundle begun, by [size] of it, starts the next. */
    private fun fit(size: () -> Long) {
        if (!current.isEmpty && current.size + size() > budget.bundle) close()
    }

    /** Ends the bundle begun, if it holds anything: it is made where something of it goes. */
    private fun close() {
        if (current.isEmpty) return
        sparedOut += current.sparedOut
        if (current.goes) bundles += current.fitted(bytes)
        current = Chunk(handOver, budget)
    }

    /** The budget drops what does not fit a bundle of its own: [size] in the one now begun. */
    private fun dropsAlone(size: () -> Long): Boolean =
        budget.dropsWhatDoesNotFit && current.isEmpty && size() > budget.alone

    /**
     * The statement [id] of [size] bytes, null where they are gone, and its [statement] bytes:
     * of a spared one ([HandOver.spared]) only its size is read. A spared one takes its room as
     * it would if it went, and is not put in; with its bytes gone it takes none, and is not
     * reported gone.
     */
    fun statement(
        id: Id,
        size: Int?,
        statement: PublicBytes?,
    ) {
        val spared = id in handOver.spared
        when {
            size == null -> if (!spared) gone += id

            // A host minimum increase ends the bundle begun, and goes in one of its own.
            id in handOver.transitions -> {
                close()
                val ids = BundledIds().also { it.statements += id }
                if (spared) {
                    sparedOut += id
                } else {
                    bundles += FittedBundle(Bundle(statements = listOf(checkNotNull(statement))), ids)
                }
            }

            else -> packed(id, size, statement, spared)
        }
    }

    /** Any other statement: in the bundle begun where it fits, else in the next. */
    private fun packed(
        id: Id,
        size: Int,
        statement: PublicBytes?,
        spared: Boolean,
    ) {
        val counted = size + OBJECT_OVERHEAD.toLong()
        fit(counted)
        if (dropsAlone { counted }) {
            if (!spared) dropped += id
        } else {
            current.statement(id, size, statement, spared)
        }
    }

    /** A detached record, fitted before selecting its destination chunk. */
    fun other(
        bytes: PublicBytes,
        add: Chunk.() -> Unit,
    ) {
        fit(bytes.size + OBJECT_OVERHEAD.toLong())
        current.add()
    }

    fun ask(ask: Ask) {
        fit(ASK_COST.toLong())
        current.asks += ask
    }

    /** The entry or payload [id], whose bytes are gone: nothing of it goes. */
    fun gone(id: Id) {
        gone += id
    }

    fun built(built: Built) {
        if (built.cut && budget.dropsWhatDoesNotFit) {
            dropped += built.ids.first()
            return
        }
        // What it adds depends on what the bundle holds: a `deviceAdd` it carries already costs less.
        fit { current.cost(built) + current.removalsCost(built) }
        if (dropsAlone { current.cost(built) + current.removalsCost(built) }) {
            dropped += built.ids.first()
        } else {
            current.add(built)
            current.ids.add(built)
        }
    }

    /** The bundles made: at least one, an empty one for a hand-over of nothing that goes. */
    fun finish(): Fitted {
        sparedOut += current.sparedOut
        if (current.goes || bundles.isEmpty()) bundles += current.fitted(bytes)
        return Fitted(bundles, dropped, gone, sparedOut)
    }
}

private sealed interface Item {
    /** The entry of a row, or of a payload alone. */
    val id: Id

    data class Row(val row: EntryRow) : Item {
        override val id: Id get() = row.entry
    }

    data class Payload(override val id: Id) : Item

    /** The object as bundle bytes, and the ids it covers; null where its bytes are gone. */
    fun build(
        bytes: ObjectBytes,
        budget: BundleBudget,
    ): Built? = when (this) {
        is Payload -> bytes.payload(id)?.let {
            Built(
                it.size + OBJECT_OVERHEAD.toLong(),
                listOf(id),
                emptyList(),
                it,
                emptyList(),
                DeviceAdds(budget.deviceAddCopies),
                carriesPayload = true,
                cut = false,
            )
        }

        is Row -> bytes.header(row.entry)?.let { header -> rows(header, bytes, budget) }
    }

    /**
     * The headers that come with [Row]'s entry, each with the `deviceAdd` it names, its id and
     * the id of that `deviceAdd`: read one after the other, and no further than the caller goes.
     * One whose bytes or whose `deviceAdd`'s bytes are gone is left out.
     */
    private fun Row.named(bytes: ObjectBytes): Sequence<Triple<Id, NamedHeader, Id>> =
        row.named.asSequence().mapNotNull { named ->
            val id = named.deviceAdd ?: return@mapNotNull null
            val add = bytes.statement(id) ?: return@mapNotNull null
            bytes.header(named.header)?.let { Triple(named.header, NamedHeader(it, add), id) }
        }

    /**
     * [Row]'s entry as rows that each fit a part with the `deviceAdd`s they name, all of them
     * within one entry's budget, each `deviceAdd` counted as [BundleBudget.deviceAddCopies] says.
     */
    private fun Row.rows(
        header: PublicBytes,
        bytes: ObjectBytes,
        budget: BundleBudget,
    ): Built {
        val named = named(bytes)
        val own = row.deviceAdd?.let { id -> bytes.statement(id)?.let { id to it } }
        val first = BundleEntry(
            header = header,
            payload = if (row.payload) bytes.payload(row.entry) else null,
            deviceAdd = own?.second,
        )
        val rows = mutableListOf(first)
        val ids = mutableListOf(row.entry)
        val statements = listOfNotNull(own?.first).toMutableList()
        val adds = DeviceAdds(budget.deviceAddCopies)
        // What the row now filled holds, and the `deviceAdd`s it names: a part may hold it alone.
        val inRow = HashSet<Id>()
        own?.let { (id, add) ->
            adds.name(id, sizeOf(add))
            inRow += id
        }
        var last = sizeOf(first) + adds.size
        var total = sizeOf(first)
        var cut = false
        for ((id, one, add) in named) {
            val cost = sizeOf(one)
            val addCost = sizeOf(checkNotNull(one.deviceAdd))
            val opens = last + cost + (if (add in inRow) 0 else addCost) > PART_ROOM
            val added = if (opens) sizeOf(BundleEntry(header = header)) + cost else cost
            if (total + added + adds.size + adds.cost(add, addCost) > budget.entry) {
                cut = true
                break
            }
            if (opens) {
                rows += BundleEntry(header = header, named = listOf(one))
                inRow.clear()
                last = added
            } else {
                rows[rows.lastIndex] = rows.last().let { it.copy(named = it.named + one) }
                last += cost
            }
            if (inRow.add(add)) last += addCost
            adds.name(add, addCost)
            total += added
            ids += id
            statements += add
        }
        return Built(total, ids, rows, null, statements, adds, carriesPayload = first.payload != null, cut = cut)
    }
}

/** The ids of [built], a row's entry with what comes with it; nothing of a payload alone. */
private fun BundledIds.add(built: Built) {
    if (built.carriesPayload) payloads += built.ids.first()
    if (built.entries.isEmpty()) return
    entries += built.ids.first()
    named += built.ids.drop(1)
    statements += built.statements
}

/** A row of `entries`, counted high, without the `deviceAdd`s it names: those go in `deviceAdds` ([DeviceAdds]). */
private fun sizeOf(entry: BundleEntry): Long =
    listOfNotNull(entry.header, entry.payload).sumOf(::sizeOf) + OBJECT_OVERHEAD + entry.named.sumOf(::sizeOf)

/** A header that comes with an entry, counted high: its bytes in its row. */
private fun sizeOf(named: NamedHeader): Long = sizeOf(named.header)

/** An object, counted high: its bytes and its share of the encoding. */
private fun sizeOf(bytes: PublicBytes): Long = bytes.size.toLong() + OBJECT_OVERHEAD

/** Statements, counted high. */
private fun sizeOf(statements: List<Packed>): Long = statements.sumOf { it.size.toLong() + OBJECT_OVERHEAD }

/**
 * A statement as packed: its id, its size, its bytes where they were read, and whether it is
 * spared ([HandOver.spared]). The bytes of a spared one are not read to pack it.
 */
private class Packed(
    val id: Id,
    val size: Int,
    val bytes: PublicBytes?,
    val spared: Boolean,
)

/**
 * The `deviceAdd`s of a bundle, or of one entry's rows, by id: each with its size, counted high,
 * and how many of their headers name it. Each is counted once for each header that names it, up
 * to [copies] times ([BundleBudget.deviceAddCopies]): once a message carries it, a message's
 * other headers that name it cost nothing more of it.
 */
private class DeviceAdds(private val copies: Int) {
    private val sizes = HashMap<Id, Long>()
    private val namings = HashMap<Id, Int>()

    /** What they are counted, all together. */
    var size = 0L
        private set

    /** What a header that names [id], of [size] bytes counted high, adds to [size]. */
    fun cost(
        id: Id,
        size: Long,
        namings: Int = 1,
    ): Long {
        val before = this.namings[id] ?: 0
        return size * (minOf(before + namings, copies) - minOf(before, copies))
    }

    /** What [more] adds to [size]. */
    fun cost(more: DeviceAdds): Long =
        more.sizes.entries.sumOf { (id, size) -> cost(id, size, more.namings.getValue(id)) }

    /** A header that names [id], of [size] bytes counted high. */
    fun name(
        id: Id,
        size: Long,
        namings: Int = 1,
    ) {
        this.size += cost(id, size, namings)
        sizes[id] = size
        this.namings[id] = (this.namings[id] ?: 0) + namings
    }

    /** [more] joins these. */
    fun add(more: DeviceAdds) = more.sizes.forEach { (id, size) -> name(id, size, more.namings.getValue(id)) }
}

private class Built(
    /** Its rows and its payload, counted high, without the `deviceAdd`s they name. */
    val size: Long,
    val ids: List<Id>,
    val entries: List<BundleEntry>,
    val payload: PublicBytes?,
    /** The `deviceAdd` beside its rows. */
    val statements: List<Id>,
    /** The `deviceAdd`s its rows name. */
    val deviceAdds: DeviceAdds,
    /** The entry's payload goes in it: with its first row, or alone. */
    val carriesPayload: Boolean,
    /** Some header that comes with the entry did not fit its rows, and is left out of them. */
    val cut: Boolean,
)

private class Chunk(
    private val handOver: HandOver,
    private val budget: BundleBudget,
) {
    val ids = BundledIds()

    /** The statements in the order packed, each with whether it is spared ([HandOver.spared]). */
    private val statements = mutableListOf<Packed>()
    val names = mutableListOf<PublicBytes>()
    val icons = mutableListOf<PublicBytes>()
    val boxes = mutableListOf<PublicBytes>()
    val asks = mutableListOf<Ask>()
    private val entries = mutableListOf<BundleEntry>()
    private val payloads = mutableListOf<PublicBytes>()
    private val signers = HashSet<Id>()
    private val deviceAdds = DeviceAdds(budget.deviceAddCopies)
    private var objects = 0L
    private var named = 0L
    private var rows = 0L

    val hasObjects: Boolean get() = entries.isNotEmpty() || payloads.isNotEmpty()

    /** Nothing is packed in it: no statement, spared or not, and nothing else. */
    val isEmpty: Boolean
        get() = !hasObjects && statements.isEmpty() && asks.isEmpty() && names.isEmpty() &&
            icons.isEmpty() && boxes.isEmpty()

    /** Something of it goes: more than the statements it spares. */
    val goes: Boolean
        get() = hasObjects || asks.isNotEmpty() || names.isNotEmpty() || icons.isNotEmpty() || boxes.isNotEmpty() ||
            statements.any { !it.spared }

    /** What it holds, counted high, the statements it spares too. */
    val size: Long
        get() = objects + deviceAdds.size + sizeOf(statements) + (names + icons + boxes).sumOf { sizeOf(it) } +
            ASK_COST.toLong() * asks.size + REMOVAL_COST * named + budget.removalRow * rows

    /**
     * The statement [id] of [size] bytes, packed in order, with its [bytes] where they were read;
     * [spared] where it takes its room and is not sent.
     */
    fun statement(
        id: Id,
        size: Int,
        bytes: PublicBytes?,
        spared: Boolean,
    ) {
        statements += Packed(id, size, bytes, spared)
    }

    /** What adding [built] adds of objects: its rows, and of the `deviceAdd`s they name, what this bundle lacks. */
    fun cost(built: Built): Long = built.size + deviceAdds.cost(built.deviceAdds)

    /** What adding [built] adds of removals named: their ids, and the row of each signer with any. */
    fun removalsCost(built: Built): Long {
        val new = newSigners(built)
        return REMOVAL_COST * new.sumOf(::removalsOf) + budget.removalRow * new.count { removalsOf(it) > 0 }
    }

    fun add(built: Built) {
        val new = newSigners(built)
        named += new.sumOf(::removalsOf)
        rows += new.count { removalsOf(it) > 0 }
        signers += new
        entries += built.entries
        built.payload?.let { payloads += it }
        objects += built.size
        deviceAdds.add(built.deviceAdds)
    }

    /** The signers whose removals [built] adds to what this bundle names: the host, and its writers. */
    private fun newSigners(built: Built): Set<Id> {
        if (handOver.removals.isEmpty()) return emptySet()
        val writers = built.ids.mapNotNullTo(hashSetOf(handOver.host)) { handOver.writers[it] }
        writers.retainAll(handOver.removals.keys)
        writers.removeAll(signers)
        return writers
    }

    private fun removalsOf(signer: Id): Long = handOver.removals[signer].orEmpty().size.toLong()

    /** It spares statements, and the rest, as the guard counts it, is within [SPARED_MESSAGE_BYTES]. */
    private val sparesFit: Boolean
        get() {
            val spared = statements.filter { it.spared }
            val rest = size - sizeOf(spared) + MESSAGE_OVERHEAD + REMOVAL_ROW_GUARD * rows
            return spared.isNotEmpty() && rest <= SPARED_MESSAGE_BYTES
        }

    /** The spared statements [fitted] leaves out: none where it goes whole. */
    val sparedOut: List<Id> get() = if (sparesFit) statements.filter { it.spared }.map { it.id } else emptyList()

    /**
     * The bundle, with its spared statements left out where the rest fits [SPARED_MESSAGE_BYTES],
     * else put back: as packed, their bytes read from [bytes] now. [ids] are told the statements
     * that go.
     */
    fun fitted(bytes: ObjectBytes): FittedBundle {
        val packed = if (sparesFit) statements.filter { !it.spared } else statements
        val sent = packed.mapNotNull { one -> (one.bytes ?: bytes.statement(one.id))?.let { one.id to it } }
        ids.statements.addAll(0, sent.map { it.first })
        return FittedBundle(bundle(sent.map { it.second }), ids)
    }

    private fun bundle(statements: List<PublicBytes>): Bundle = Bundle(
        removals = if (hasObjects) handOver.removals.filterKeys { it in signers } else emptyMap(),
        statements = statements,
        entries = entries,
        payloads = payloads,
        asks = asks,
        names = names,
        icons = icons,
        boxes = boxes,
    )
}
