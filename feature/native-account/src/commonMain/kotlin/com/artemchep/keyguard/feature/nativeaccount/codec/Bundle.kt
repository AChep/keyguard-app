@file:Suppress("ReturnCount") // A reader stops at the first field it cannot read: the bundle is malformed then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// Keys 5 to 12, 14 and 15 of a mailbox item's body are the bundle, which a
// session carries too, each left out where it would be empty. Key 13 is a
// session's `more`.
//
//     5 removals: [[person, [id]]]     6 statements: [bytes]
//     7 entries: [{1 header, 2 payload, 4 [header]}]
//     8 payloads: [bytes]              9 asks: [[what, id]]
//     10 names: [bytes]   11 boxes: [bytes]   12 ends: {1 statements, 2 chains}, as in Ends.kt
//     14 deviceAdds: [bytes], each once, in ascending order of ids
//     15 icons: [bytes], the salted shared vault image
//
// A header names its `deviceAdd` by `dev`. The wire carries each one once per bundle.
// The reader associates it with each header that names it.

internal const val BUNDLE_REMOVALS = 5
internal const val BUNDLE_STATEMENTS = 6
internal const val BUNDLE_ENTRIES = 7
internal const val BUNDLE_PAYLOADS = 8
internal const val BUNDLE_ASKS = 9
internal const val BUNDLE_NAMES = 10
internal const val BUNDLE_BOXES = 11
internal const val BUNDLE_ENDS = 12
internal const val BUNDLE_DEVICE_ADDS = 14
internal const val BUNDLE_ICONS = 15

/** The keys of the bundle in a body: what a mailbox item's body and a session's Bundle message share. */
internal val BUNDLE_FIELDS: Set<Int> = (BUNDLE_REMOVALS..BUNDLE_ENDS).toSet() + BUNDLE_DEVICE_ADDS + BUNDLE_ICONS

private const val ENTRY_HEADER = 1
private const val ENTRY_PAYLOAD = 2
private const val ENTRY_NAMED = 4
private val ENTRY_FIELDS = setOf(ENTRY_HEADER, ENTRY_PAYLOAD, ENTRY_NAMED)
private val ENDS_FIELDS = setOf(ENDS_STATEMENTS, ENDS_CHAINS)

private const val REMOVAL_ROW = 2
private const val ASK_ROW = 2

/**
 * Request kinds understood in sessions and mailbox items. Readers skip well-formed rows
 * of other kinds.
 */
enum class AskKind(val code: Int) {
    /** A header an entry names in `replaces`, or as `prev` inside a cut-off. */
    Header(1),

    /** The payload of that entry. */
    Payload(2),

    /** A statement the giver lacks, by its id: one that a statement it holds names in `prev`. */
    Statement(ASK_STATEMENT),
}

/** The code of [AskKind.Statement]. */
private const val ASK_STATEMENT = 3

/**
 * One row of `asks`: what the giver lacks and asks the receiver for. [entry] is the id the row
 * names: an entry's for a header or a payload, a statement's for a statement.
 */
data class Ask(
    val kind: AskKind,
    val entry: Id,
)

/**
 * A header that comes with an entry: its bytes and those of
 * the `deviceAdd` it names, which comes with it. [deviceAdd] is null only for a header whose `v`
 * is above 1, which names none: it waits, and is left out with what came beside it.
 */
data class NamedHeader(
    val header: PublicBytes,
    val deviceAdd: PublicBytes?,
)

/**
 * One row of `entries`: the [header], its [payload], the [deviceAdd] of
 * its `dev` where the bundle carries it, and the headers it [named], each with its `deviceAdd`.
 * Each object is its bytes as received, read by its own reader: a row checks only that each is
 * a byte string, and the bundle that each `deviceAdd` is named.
 */
data class BundleEntry(
    val header: PublicBytes,
    val payload: PublicBytes? = null,
    val deviceAdd: PublicBytes? = null,
    val named: List<NamedHeader> = emptyList(),
) {
    /** Part sizing and bundle writing count the same headers, the row's own first. */
    internal fun collectDeviceAdds(destination: MutableSet<PublicBytes>) {
        deviceAdd?.let(destination::add)
        named.mapNotNullTo(destination) { it.deviceAdd }
    }
}

/** What a header of a bundle's `entries` names. */
sealed interface HeaderNames {
    /** A header of format 1 whose `dev` reads: it names the `deviceAdd` whose [id] that is. */
    data class DeviceAdd(val id: Id) : HeaderNames

    /** A header whose `v` is above 1: a build does not read its `dev`, so it names none. */
    data object Later : HeaderNames

    /** A header of format 1 whose `dev` does not read: it names none. */
    data object None : HeaderNames
}

/**
 * What a bundle's layout needs to carry each `deviceAdd` once: the
 * id of a `deviceAdd`, by which `deviceAdds` is ordered, and what a header names. [of] is the
 * format's; a test whose objects are not the format's bytes gives its own.
 */
interface BundleNaming {
    /** `H("id/statement", bytes)` of [deviceAdd], whether or not it reads. */
    fun deviceAddId(deviceAdd: PublicBytes): Id

    /** What [header] names. */
    fun headerNames(header: PublicBytes): HeaderNames

    companion object {
        /** The format's: the ids of [primitives]' hash, and each header's own `v` and `dev`. */
        fun of(primitives: Primitives): BundleNaming = object : BundleNaming {
            private val statements = Statements(primitives)

            override fun deviceAddId(deviceAdd: PublicBytes): Id = statements.idOf(deviceAdd.toByteArray())

            override fun headerNames(header: PublicBytes): HeaderNames = headerNames(header.toByteArray())
        }
    }
}

/**
 * The bundle: what a giver hands a receiver, in a
 * mailbox item or in a session. Every object is kept as the bytes received, which the app stores
 * and hands on as they are; each is read by its own reader, which keeps its own limit of 256 KiB.
 *
 * @property removals for each signer, the ids of its removals that the giver holds, in the
 * order they came, each once. A row with none is left out.
 * @property statements statements, as bytes.
 * @property entries rows of `entries`, each header with the `deviceAdd` it names. The bytes carry
 * each `deviceAdd` once, in `deviceAdds` ([deviceAdds]).
 * @property payloads payloads for headers the receiver holds.
 * @property asks what the giver lacks and asks for.
 * @property names name records.
 * @property icons detached records referenced by the current shared vault icon decision.
 * @property boxes recovery boxes.
 * @property ends what the giver holds; [Ends.None] where the bundle has none.
 */
data class Bundle(
    val removals: Map<Id, List<Id>> = emptyMap(),
    val statements: List<PublicBytes> = emptyList(),
    val entries: List<BundleEntry> = emptyList(),
    val payloads: List<PublicBytes> = emptyList(),
    val asks: List<Ask> = emptyList(),
    val names: List<PublicBytes> = emptyList(),
    val boxes: List<PublicBytes> = emptyList(),
    val ends: Ends = Ends.None,
    val icons: List<PublicBytes> = emptyList(),
) {
    /**
     * `true` where this bundle and the [next] part may be joined: their `ends` do
     * ([Ends.joinsWith]). A session refuses parts that do not.
     */
    fun joinsWith(next: Bundle): Boolean = ends.joinsWith(next.ends)

    /**
     * This bundle and the [next] part joined: the lists of each field, one after the other; a
     * row of `removals` for one person, and a row of `ends` for one person or one chain, that
     * comes in both, with its ids joined, a person's count and digest as [Ends.plus] has
     * them. Each header keeps the `deviceAdd` it came with: one that two parts carried is one
     * `deviceAdd` of the joined bundle.
     */
    operator fun plus(next: Bundle): Bundle = Bundle(
        removals = (removals.keys + next.removals.keys).associateWith {
            (removals[it].orEmpty() + next.removals[it].orEmpty()).distinct()
        },
        statements = statements + next.statements,
        entries = entries + next.entries,
        payloads = payloads + next.payloads,
        asks = asks + next.asks,
        names = names + next.names,
        icons = icons + next.icons,
        boxes = boxes + next.boxes,
        ends = ends + next.ends,
    )

    /** Each `deviceAdd` that comes with a header of [entries], once, in the order first met. */
    internal fun deviceAdds(): List<PublicBytes> {
        val adds = LinkedHashSet<PublicBytes>()
        entries.forEach { it.collectDeviceAdds(adds) }
        return adds.toList()
    }

    /**
     * The fields of the bundle in a body, for writing: an empty one is left out. Each
     * `deviceAdd` goes once in `deviceAdds`, in ascending order of the ids [naming] gives; with
     * no [naming], in the order first met, for a size alone, which the order does not change.
     */
    internal fun toFields(naming: BundleNaming?): List<Pair<Int, CborItem?>> {
        val adds = deviceAdds()
        val sorted = naming?.let {
            adds.map { add -> naming.deviceAddId(add) to add }.sortedBy { it.first }.map { it.second }
        }
        return listOf(
            BUNDLE_REMOVALS to CborList(
                removals.filterValues { it.isNotEmpty() }.map { (person, ids) ->
                    CborList(listOf(person.cbor(), cborIds(ids)))
                },
            ),
            BUNDLE_STATEMENTS to statements.cbor(),
            BUNDLE_ENTRIES to CborList(entries.map { it.toCbor() }),
            BUNDLE_PAYLOADS to payloads.cbor(),
            BUNDLE_ASKS to CborList(asks.map { CborList(listOf(cborUInt(it.kind.code), it.entry.cbor())) }),
            BUNDLE_NAMES to names.cbor(),
            BUNDLE_ICONS to icons.cbor(),
            BUNDLE_BOXES to boxes.cbor(),
            BUNDLE_ENDS to ends.takeUnless { it.isEmpty }?.toCbor(),
            BUNDLE_DEVICE_ADDS to (sorted ?: adds).cbor(),
        )
    }
}

/**
 * Of this bundle, the objects in a format of [formats], the format versions a peer reads (a device
 * hands a peer no object in a format the peer does not list). A statement, a header, a `deviceAdd`
 * and a recovery box are of their own `v`; a payload is of its header's format and a name record
 * of its statement's, which on this build are of the format it holds every object in,
 * [FORMAT_VERSION]. A row goes with its header, and its `deviceAdd` by its own. A header that
 * comes with an entry goes with the `deviceAdd` it names: where either is left out, both are, as
 * such a header without its `deviceAdd` would make the bundle malformed. A `deviceAdd` goes only
 * with a header that names it, so none is left without one. The removals, the asks and the ends
 * are no objects, and stay.
 */
fun Bundle.inFormats(
    formats: Collection<ULong>,
    owners: Map<PublicBytes, ULong> = emptyMap(),
): Bundle {
    val listed = { bytes: PublicBytes -> (formatOf(bytes.toByteArray()) ?: FORMAT_VERSION) in formats }
    val held = { bytes: PublicBytes -> (owners[bytes] ?: FORMAT_VERSION) in formats }
    val entries = entries.filter { listed(it.header) }.map { row ->
        row.copy(
            deviceAdd = row.deviceAdd?.takeIf(listed),
            named = row.named.filter { listed(it.header) && it.deviceAdd?.let(listed) != false },
        )
    }
    return copy(
        statements = statements.filter(listed),
        entries = entries,
        payloads = payloads.filter(held),
        names = names.filter(held),
        icons = icons.filter(held),
        boxes = boxes.filter(listed),
    )
}

private fun List<PublicBytes>.cbor(): CborList = CborList(map { it.cbor() })

private fun BundleEntry.toCbor(): CborMap = cborMap(
    ENTRY_HEADER to header.cbor(),
    ENTRY_PAYLOAD to payload?.cbor(),
    ENTRY_NAMED to CborList(named.map { it.header.cbor() }),
)

/** `ends` of a bundle, or the body of an Ends message without `more`: `{ 1 statements, 2 chains }`. */
internal fun Ends.toCbor(): CborMap = cborMap(ENDS_STATEMENTS to statementRows(), ENDS_CHAINS to chainRows())

/**
 * The bundle in [fields], named [name] in a reason: each header with the
 * `deviceAdd` it names, by [naming] ([readEntries]).
 */
internal fun Findings.readBundle(
    fields: Fields,
    name: String,
    naming: BundleNaming,
): Bundle? {
    // The rows of one signer are gathered in one set that keeps their order, and frozen once:
    // repeated rows cost what they hold, not the list so far again for each.
    val removals = LinkedHashMap<Id, LinkedHashSet<Id>>()
    fields.list(BUNDLE_REMOVALS).forEach { item ->
        val row = row(item, REMOVAL_ROW, "$name: a row of removals") ?: return null
        val person = id(row[0], "$name: a removal's signer") ?: return null
        val ids = ids(row[1], "$name: a row's removals") ?: return null
        removals.getOrPut(person) { LinkedHashSet() } += ids
    }
    return Bundle(
        removals = removals.mapValues { (_, ids) -> ids.toList() },
        statements = objects(fields, BUNDLE_STATEMENTS, "$name: statements") ?: return null,
        entries = readEntries(fields, name, naming) ?: return null,
        payloads = objects(fields, BUNDLE_PAYLOADS, "$name: payloads") ?: return null,
        asks = fields.list(BUNDLE_ASKS).mapNotNull { readAsk(it, name) },
        names = objects(fields, BUNDLE_NAMES, "$name: names") ?: return null,
        icons = objects(fields, BUNDLE_ICONS, "$name: icons") ?: return null,
        boxes = objects(fields, BUNDLE_BOXES, "$name: boxes") ?: return null,
        ends = fields.optionalItem(BUNDLE_ENDS)?.let { readBundleEnds(it, name) ?: return null } ?: Ends.None,
    )
}

/** A list of objects, each a byte string. */
private fun Findings.objects(
    fields: Fields,
    key: Int,
    name: String,
): List<PublicBytes>? = fields.list(key).map { bytes(it, null, name)?.let(::PublicBytes) ?: return null }

/** A row of `entries` as its bytes have it: the header, its payload, and the headers it names. */
private class EntryRow(
    val header: PublicBytes,
    val payload: PublicBytes?,
    val named: List<PublicBytes>,
)

private fun Findings.readEntry(
    item: CborItem,
    name: String,
): EntryRow? {
    val entry = fields(item, "$name: an entry", ENTRY_FIELDS) ?: return null
    return EntryRow(
        header = entry.bytes(ENTRY_HEADER)?.let(::PublicBytes) ?: return null,
        payload = entry.optionalBytes(ENTRY_PAYLOAD)?.let(::PublicBytes),
        named = entry.list(ENTRY_NAMED).map { named ->
            bytes(named, null, "$name: a header an entry names")?.let(::PublicBytes) ?: return null
        },
    )
}

/**
 * `entries`, each header with the `deviceAdd` of `deviceAdds` it names, by [naming]:
 * `deviceAdds` in ascending order of ids, none twice, or the bundle is malformed; a row's own
 * header that names none is a row without its `deviceAdd`; a header of key 4 that names none is
 * malformed, but one whose `v` is above 1, which is kept without one; a `deviceAdd` no header
 * names is malformed, but where a header of `entries` has a `v` above 1: it may be that
 * header's, and is left out with it.
 */
private fun Findings.readEntries(
    fields: Fields,
    name: String,
    naming: BundleNaming,
): List<BundleEntry>? {
    val rows = fields.list(BUNDLE_ENTRIES).map { readEntry(it, name) ?: return null }
    val deviceAdds = objects(fields, BUNDLE_DEVICE_ADDS, "$name: deviceAdds") ?: return null
    val byId = HashMap<Id, PublicBytes>()
    var last: Id? = null
    deviceAdds.forEach { add ->
        val id = naming.deviceAddId(add)
        if (last?.let { it >= id } == true) {
            return malformed("$name: deviceAdds not each once in ascending order of ids")
        }
        byId[id] = add
        last = id
    }
    val placing = Placing(byId, naming)
    val entries = rows.map { row ->
        val named = row.named.map { header ->
            placing.named(header) ?: return malformed("$name: a header an entry names, without its deviceAdd")
        }
        BundleEntry(row.header, row.payload, placing.own(row.header), named)
    }
    return if (placing.allNamed) entries else malformed("$name: a deviceAdd that no header names")
}

/** What [readEntries] finds each header names, of [byId], the bundle's `deviceAdds` by id. */
private class Placing(
    private val byId: Map<Id, PublicBytes>,
    private val naming: BundleNaming,
) {
    private val named = HashSet<Id>()
    private var later = false

    /** Every `deviceAdd` is named, or may be that of a header of a later format, left out with it. */
    val allNamed: Boolean get() = later || named.size == byId.size

    /** The `deviceAdd` a row's own header comes with; null where it names none. */
    fun own(header: PublicBytes): PublicBytes? {
        // Where the bundle carries no deviceAdd, a row's own header names none, whatever it is.
        if (byId.isEmpty()) return null
        return when (val names = naming.headerNames(header)) {
            is HeaderNames.DeviceAdd -> byId[names.id]?.also { named += names.id }
            HeaderNames.Later -> null.also { later = true }
            HeaderNames.None -> null
        }
    }

    /**
     * A header of key 4 with the `deviceAdd` it names, which the bundle must carry; one whose
     * `v` is above 1 names none, and comes without one. Null where it is malformed.
     */
    fun named(header: PublicBytes): NamedHeader? = when (val names = naming.headerNames(header)) {
        is HeaderNames.DeviceAdd -> byId[names.id]?.let { add ->
            named += names.id
            NamedHeader(header, add)
        }

        HeaderNames.Later -> NamedHeader(header, null).also { later = true }

        HeaderNames.None -> null
    }
}

private fun Findings.readAsk(
    item: CborItem,
    name: String,
): Ask? {
    val row = row(item, ASK_ROW, "$name: an ask") ?: return null
    val code = uint(row[0], "$name: what an ask is for") ?: return null
    // Validate the whole row before skipping an unknown kind. Findings retains any layout error.
    val entry = id(row[1], "$name: an ask's id") ?: return null
    val kind = AskKind.entries.firstOrNull { it.code.toULong() == code } ?: return null
    return Ask(kind, entry)
}

/** `ends` of a bundle: a map that names something; one with no key is malformed, as an empty list is. */
private fun Findings.readBundleEnds(
    item: CborItem,
    name: String,
): Ends? {
    val fields = fields(item, "$name: ends", ENDS_FIELDS) ?: return null
    val ends = readEnds(fields, "$name: ends") ?: return null
    return if (ends.isEmpty) malformed("$name: ends that name nothing") else ends
}
