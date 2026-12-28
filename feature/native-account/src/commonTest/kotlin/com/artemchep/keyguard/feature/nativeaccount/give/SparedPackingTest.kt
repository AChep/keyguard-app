package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A spared statement ([HandOver.spared]) reserves space without being sent ([toBundles]):
 * each bundle is the bundle at its place when all statements are packed, less standalone
 * copies of spared statements, and every object the peer lacks ends no later in frames ([endFrames]).
 */
class SparedPackingTest {
    @Test
    fun `a bundle whose rest is above half a mebibyte goes whole`() {
        val objects = Objects()
        val large = List(3) { objects.statement(LARGE) }
        val spared = objects.statement(SMALL)
        val packed = listOf(large[0], spared) + large.drop(1)
        val before = objects.handOver(packed).toBundles(objects)
        val ids = BundledIds()
        assertEquals(before, objects.handOver(packed, spared = setOf(spared)).toBundles(objects, ids))
        assertEquals(packed, ids.statements)
        assertEquals(emptyList(), ids.spared)
        // Two of them are less than half a mebibyte: the spared one stays out.
        val rest = listOf(large[0], spared, large[1])
        val fewer = BundledIds()
        val bundles = objects.handOver(rest, spared = setOf(spared)).toBundles(objects, fewer)
        assertEquals(listOf(large[0], large[1]), fewer.statements)
        assertEquals(listOf(spared), fewer.spared)
        assertEquals(listOf(large[0], large[1]), bundles.single().statements.map(objects::idOf))
    }

    @Test
    fun `the guard counts each signer's row of removals and goes whole a byte above its bound`() {
        for (host in listOf(false, true)) {
            for ((over, spares) in listOf(0 to true, 1 to false)) {
                val objects = Objects()
                val writers = List(GUARD_WRITERS) { objects.statement(SMALL) }
                val payloads = List(GUARD_WRITERS) { objects.payloadAlone(GUARD_PAYLOAD) }
                val hostRow = if (host) mapOf(objects.host to listOf(objects.statement(SMALL))) else emptyMap()
                val removals = writers.associateWith { listOf(objects.statement(SMALL)) } + hostRow
                val owed = objects.statement(GUARD_OWED - (if (host) GUARD_HOST_ROW else 0) + over)
                val spared = objects.statement(SMALL)
                val handOver = objects.handOver(
                    packed = listOf(owed, spared),
                    spared = setOf(spared),
                    payloads = payloads,
                    removals = removals,
                    writers = payloads.zip(writers).toMap(),
                )
                val ids = BundledIds()
                val bundle = handOver.toBundles(objects, ids).single()
                assertEquals(removals.values.flatten(), bundle.removals.values.flatten())
                assertEquals(spares, spared !in bundle.statementIds(objects), "$over byte over, host row: $host")
                assertEquals(if (spares) listOf(spared) else emptyList(), ids.spared)
                // At the bound, one message of at most 512 KiB as padded: the next size up takes 21 frames.
                if (spares) assertTrue(listOf(bundle).endFrames().single() <= HALF_MEBIBYTE_FRAMES)
            }
        }
    }

    @Test
    fun `a spared transition still ends the bundle before it`() {
        val objects = Objects()
        val (first, transition, last) = List(3) { objects.statement(SMALL) }
        val packed = listOf(first, transition, last)
        val before = objects.handOver(packed, transitions = setOf(transition)).toBundles(objects)
        assertEquals(listOf(listOf(first), listOf(transition), listOf(last)), before.map { it.statementIds(objects) })
        val ids = BundledIds()
        val now = objects.handOver(packed, setOf(transition), setOf(transition)).toBundles(objects, ids)
        assertEquals(listOf(listOf(first), listOf(last)), now.map { it.statementIds(objects) })
        assertEquals(listOf(transition), ids.spared)
    }

    @Test
    fun `a hand-over of spared statements alone is one empty bundle and reports none gone`() {
        val objects = Objects()
        val held = objects.statement(SMALL)
        val gone = objects.statement(SMALL, gone = true)
        val handOver = objects.handOver(listOf(held, gone), spared = setOf(held, gone))
        val fitted = handOver.fitBundles(objects, BundleBudget.Session)
        assertEquals(listOf(Bundle()), fitted.bundles.map { it.bundle })
        assertTrue(fitted.gone.isEmpty())
        assertEquals(listOf(held), fitted.spared)
    }

    @Test
    fun `spared statements keep the boundary of a full bundle`() {
        val objects = Objects()
        val packed = List(BEYOND_BUNDLE) { objects.statement(LARGE) }
        val row = EntryRow(objects.header(SMALL), payload = false, deviceAdd = packed.first(), named = emptyList())
        val packing = Packing(objects, packed, packed.filterIndexedTo(HashSet()) { index, _ -> index % 3 == 1 })
        val full = packing.copy(entries = listOf(row))
        assertTrue(full.handOver(emptySet()).toBundles(objects).size >= 2, "The list does not fill a bundle.")
        full.compare("a full bundle")
    }

    /**
     * A bundle exactly at its budget is one bundle, and a byte more makes two: the fit compares
     * with `>`. The spared first statement takes its room, and goes, since the rest is above half
     * a mebibyte. The same with sizes told apart from bytes.
     */
    @Test
    fun `a bundle exactly at its budget is one and a byte more makes two`() {
        for (over in listOf(0, 1)) {
            val objects = Objects()
            val packed = List(AT_LIMIT_STATEMENTS) { objects.statement(LARGE) } +
                objects.statement(AT_LIMIT_LAST + over)
            val handOver = objects.handOver(packed, spared = setOf(packed.first()))
            val expected = if (over == 0) listOf(packed) else listOf(packed.dropLast(1), packed.takeLast(1))
            listOf("bytes" to objects, "sizes apart" to SizesApart(objects)).forEach { (how, sizes) ->
                val ids = BundledIds()
                val bundles = handOver.toBundles(sizes, ids)
                val where = "$over byte over, $how"
                assertEquals(expected, bundles.map { it.statementIds(objects) }, where)
                assertEquals(packed, ids.statements, where)
                assertEquals(emptyList(), ids.spared, where)
            }
        }
    }

    @Test
    fun `spared statements beside an entry split into rows keep every row`() {
        val objects = Objects()
        val packed = List(4) { objects.statement(MIDDLE) }
        val named = List(SPLIT_NAMED) { NamedRow(objects.header(SPLIT_HEADER), objects.statement(SMALL)) }
        val row = EntryRow(objects.header(SMALL), payload = false, deviceAdd = packed[1], named = named)
        val packing = Packing(objects, packed, setOf(packed[1], packed[2]), entries = listOf(row))
        val before = packing.handOver(emptySet()).toBundles(objects)
        assertTrue(before.any { bundle -> bundle.entries.size > 1 }, "The entry is not split.")
        packing.compare("a split row")
    }

    @Test
    fun `a spared statement that is also a row's beside add reaches the peer with the row`() {
        val objects = Objects()
        val packed = List(OVERLAP_STATEMENTS) { objects.statement(LARGE) }
        val add = packed[OVERLAP_ADD]
        val row = EntryRow(objects.header(OVERLAP_HEADER), payload = false, deviceAdd = add, named = emptyList())
        val answers = List(OVERLAP_ANSWERS) { objects.payloadAlone(OVERLAP_PAYLOAD) }
        val spared = packed.take(OVERLAP_STATEMENTS - 1).toSet()
        val (_, ids) = Packing(objects, packed, spared, entries = listOf(row), payloads = answers).compare("an overlap")
        // Left out alone, it goes beside the row: one that went, recorded once.
        assertTrue(add in ids.spared && add in ids.statements)
        val peerHas = PeerHas().also { it.handed(ids) }
        assertTrue(peerHas.hasStatement(add) && !peerHas.wasSpared(add))
        assertEquals((ids.statements + ids.spared).toSet().size, peerHas.size)
    }

    @Test
    fun `no object of a spared packing ends later over two plans of one connection`() {
        var spared = 0
        var guarded = 0
        for (seed in 0 until CASES) {
            val seen = Generated(Random(seed)).run("seed $seed")
            spared += seen.spared
            guarded += seen.guarded
        }
        println("Measured: $spared statements spared, $guarded plans with a bundle put back whole, of ${CASES * 2}")
        assertTrue(spared > 0 && guarded > 0, "$spared spared, $guarded put back")
    }

    /**
     * The bundles of seeded hand-overs, the ids [toBundles] tells and the rows [SliceBudget] fits,
     * with and without spared statements. The digest fixes the expected packing even when only
     * the size of a spared statement is read.
     */
    @Test
    fun `seeded packings match the expected bundle digest`() {
        assertEquals(PACKINGS_DIGEST, packingsDigest(), "The bundles of the seeded packings changed.")
    }

    /**
     * A spared statement is packed by its size ([ObjectBytes.statementSize]): its bytes are read
     * only where it goes, put back or beside a row. The bundles and the rows fitted are those of
     * bytes read whole, and [SliceBudget] reads the bytes of the statements that go and of the
     * `deviceAdd`s its rows name, of no other spared statement.
     */
    @Test
    fun `a spared statement's bytes are read only where it goes`() {
        var unread = 0
        var packedOnly = 0
        for (seed in 0 until CASES) {
            val packing = Generated(Random(seed)).packing()
            val handOver = packing.handOver(packing.spared)
            val apart = SizesApart(packing.objects)
            PADDED.forEach { padded ->
                val rows = handOver.entries.size
                val whole = SliceBudget(packing.objects, padded).rows(handOver, rows)
                assertEquals(whole, SliceBudget(apart, padded).rows(handOver, rows), "seed $seed: the rows fitted")
            }
            val rowAdds = handOver.entries.flatMapTo(HashSet()) { row ->
                listOfNotNull(row.deviceAdd) + row.named.mapNotNull { it.deviceAdd }
            }
            val notNamed = apart.read.toSet() - rowAdds
            val spared = notNamed.filter { it in packing.spared }
            assertTrue(spared.isEmpty(), "seed $seed: the rows fitted read the spared $spared")
            assertTrue(
                handOver.packed.containsAll(notNamed),
                "seed $seed: the rows fitted read ${notNamed - handOver.packed}",
            )
            packedOnly += handOver.packed.count { it !in rowAdds && packing.objects.statement(it) != null }
            apart.read.clear()
            val bundles = handOver.toBundles(apart)
            assertEquals(handOver.toBundles(packing.objects), bundles, "seed $seed: the bundles")
            val carried = bundles.flatMapTo(HashSet()) { it.carried(packing.objects) }
            val read = apart.read.filter { it in packing.spared }.toSet()
            assertTrue(carried.containsAll(read), "seed $seed: ${read - carried} read and not sent")
            unread += packing.spared.count { it !in read && packing.objects.statement(it) != null }
        }
        assertTrue(unread > 0, "No spared statement was left unread.")
        assertTrue(packedOnly > 0, "No packed statement was apart from the rows.")
    }

    /**
     * A slice fits its rows ([SliceBudget]) and then packs its bundles with one [ObjectBytes], as
     * the app's, which keeps what it read for the slice: each statement goes to the store once,
     * by its bytes where it goes, by its size alone where it is spared.
     */
    @Test
    fun `a slice asks the store once for each statement it fits and packs`() {
        val objects = Objects()
        val adds = List(2) { objects.statement(SMALL) }
        val ordinary = List(SLICE_STATEMENTS) { objects.statement(SMALL) }
        val spared = objects.statement(SMALL)
        val rows = adds.map { EntryRow(objects.header(SMALL), payload = false, deviceAdd = it, named = emptyList()) }
        val handOver = objects.handOver(ordinary + spared, spared = setOf(spared), entries = rows)
        val store = SliceStore(objects)
        assertEquals(rows.size, SliceBudget(store, PADDED.first()).rows(handOver, rows.size))
        val ids = BundledIds()
        handOver.toBundles(store, ids)
        assertEquals(listOf(spared), ids.spared)
        assertEquals((ordinary + adds).toSet(), store.bytesRead.toSet())
        assertEquals(store.bytesRead.distinct(), store.bytesRead, "bytes read twice")
        assertEquals(listOf(spared), store.sizesRead)
    }

    /** [PACKINGS_DIGEST] as the packing makes it now. */
    private fun packingsDigest(): String {
        val out = StringBuilder()
        for (seed in 0 until CASES) {
            val packing = Generated(Random(seed)).packing()
            listOf(emptySet(), packing.spared).forEach { spared ->
                val handOver = packing.handOver(spared)
                val ids = BundledIds()
                val bundles = handOver.toBundles(packing.objects, ids)
                out.append(seed).append(bundles.map { it.describe(packing.objects) })
                out.append(listOf(ids.statements, ids.entries, ids.named, ids.payloads, ids.spared))
                PADDED.forEach { padded ->
                    out.append(SliceBudget(packing.objects, padded).rows(handOver, handOver.entries.size))
                }
                out.append('\n')
            }
        }
        return fnv(out.toString().encodeToByteArray())
    }

    private companion object {
        const val CASES = 300
        const val SMALL = 1_000
        const val MIDDLE = 40_000
        const val LARGE = 255 * 1024

        // Ten payloads of ten writers, one removal each: 411,120 bytes as the guard counts them beside the owed one.
        const val GUARD_WRITERS = 10
        const val GUARD_PAYLOAD = 41_000
        const val GUARD_OWED = 113_168

        // The host's row of one removal, as the guard counts it: the removal and the row.
        const val GUARD_HOST_ROW = 48 + 40
        const val HALF_MEBIBYTE_FRAMES = 17

        // More than the 7,332,836 bytes of one bundle.
        const val BEYOND_BUNDLE = 32

        // Named headers of more than one part's room in all.
        const val SPLIT_NAMED = 6
        const val SPLIT_HEADER = 200_000

        // Astra's case: 28 statements, the 27 first spared, the row's add among them, then 30 large answers.
        const val OVERLAP_STATEMENTS = 28
        const val OVERLAP_ADD = 5
        const val OVERLAP_HEADER = 409
        const val OVERLAP_ANSWERS = 30
        const val OVERLAP_PAYLOAD = 229_416

        // 28 statements of 255 KiB and one of 21,012 bytes, each with 16 bytes beside it: 7,332,836
        // bytes, the budget of one bundle.
        const val AT_LIMIT_STATEMENTS = 28
        const val AT_LIMIT_LAST = 21_012

        // Ordinary statements of a slice beside its two rows.
        const val SLICE_STATEMENTS = 5

        /** Padded sizes of a message that [SliceBudget] fits rows to: a small one, and the most. */
        val PADDED = listOf(64 * 1024, 1024 * 1024)

        /** [packingsDigest] of the packing before spared statements were sized apart from their bytes. */
        const val PACKINGS_DIGEST = "ea65daf6a6eb87e5"
    }
}

/** 64-bit FNV-1a of [bytes], in hexadecimal. */
private fun fnv(bytes: ByteArray): String {
    var hash = -0x340d631b7bdddcdbL
    bytes.forEach { byte ->
        hash = (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
    }
    return hash.toULong().toString(16)
}

/** What [this] bundle carries, by [objects]: each object by id, in order. */
private fun Bundle.describe(objects: Objects): String = listOf(
    statements.map(objects::idOf),
    entries.map { row ->
        listOf(
            objects.idOf(row.header),
            row.payload?.let(objects::idOf),
            row.deviceAdd?.let(objects::idOf),
            row.named.map { listOf(objects.idOf(it.header), it.deviceAdd?.let(objects::idOf)) },
        )
    },
    payloads.map(objects::idOf),
    removals,
).toString()

/** What [Generated.run] saw: the statements left out, and the plans with a bundle put back whole. */
private class Seen(
    val spared: Int,
    val guarded: Int,
)

/** One hand-over, packed as the previous selection and with [spared] left out ([compare]). */
private data class Packing(
    val objects: Objects,
    val packed: List<Id>,
    val spared: Set<Id>,
    val transitions: Set<Id> = emptySet(),
    val entries: List<EntryRow> = emptyList(),
    val payloads: List<Id> = emptyList(),
    val removals: Map<Id, List<Id>> = emptyMap(),
    val writers: Map<Id, Id> = emptyMap(),
) {
    fun handOver(spared: Set<Id>) = objects.handOver(packed, spared, transitions, entries, payloads, removals, writers)

    /**
     * Packs both ways and checks, by [where]: the previous packing carries every object of the
     * hand-over; each bundle now is the one at its place before, less standalone copies of spared
     * statements, and a bundle of those alone is not made; each object the peer lacks first ends no
     * later; the ids tell what went and what was spared. The ids of each side, before and now.
     */
    fun compare(where: String): Pair<BundledIds, BundledIds> {
        val beforeIds = BundledIds()
        val before = handOver(emptySet()).toBundles(objects, beforeIds)
        val nowIds = BundledIds()
        val now = handOver(spared).toBundles(objects, nowIds)
        assertCarriesAll(where, before)
        assertRemovals("$where, before", before)
        assertRemovals("$where, now", now)
        assertCorresponds(where, before, now)
        assertNoLater(where, before, now)
        assertEquals(now.flatMap { it.carried(objects) }, nowIds.statements, "$where: the ids are not what went")
        val sent = now.flatMapTo(HashSet()) { it.statementIds(objects) }
        val left = packed.filter { it in spared && objects.statement(it) != null && it !in sent }
        assertEquals(left, nowIds.spared, "$where: the spared ids are not what was left out")
        assertTrue(beforeIds.spared.isEmpty(), "$where: the previous packing spared")
        val fitted = handOver(spared).fitBundles(objects, BundleBudget.Session)
        assertTrue(fitted.gone.none { it in spared }, "$where: a spared statement reported gone")
        return beforeIds to nowIds
    }

    /** Every statement, row, named header, beside add and payload of the hand-over that has bytes. */
    private fun assertCarriesAll(
        where: String,
        before: List<Bundle>,
    ) {
        val carried = before.flatMapTo(HashSet()) { it.objects(objects) }
        val rows = entries.flatMap { row ->
            listOfNotNull(row.entry, row.deviceAdd) + row.named.flatMap { listOfNotNull(it.header, it.deviceAdd) }
        }
        val bodies = (entries.filter { it.payload }.map { it.entry } + payloads).map(objects::payloadId)
        val expected = packed.filter { objects.statement(it) != null } + rows + bodies
        assertTrue(carried.containsAll(expected), "$where: ${expected - carried} not carried before")
    }

    /**
     * Each bundle with rows or payloads names the removals of the host and of the writers of its
     * rows, the headers that come with them and its payloads, as the taking rule asks, worked out
     * here apart from the fitter; a bundle of neither names none.
     */
    private fun assertRemovals(
        where: String,
        bundles: List<Bundle>,
    ) = bundles.forEachIndexed { index, bundle ->
        val headers = bundle.entries.flatMap { row -> listOf(row.header) + row.named.map { it.header } }
        val objectIds = headers.map(objects::idOf) + bundle.payloads.map { objects.entryOf(objects.idOf(it)) }
        val signers = objectIds.mapNotNullTo(hashSetOf(objects.host)) { writers[it] }
        val expected = if (objectIds.isEmpty()) emptyMap() else removals.filterKeys { it in signers }
        assertEquals(expected, bundle.removals, "$where, bundle $index: the removals")
    }

    /** Each bundle now is the one at its place before, less standalone copies of spared statements. */
    private fun assertCorresponds(
        where: String,
        before: List<Bundle>,
        now: List<Bundle>,
    ) {
        var at = 0
        before.forEachIndexed { index, old ->
            val ids = old.statementIds(objects)
            val others = old.copy(statements = emptyList())
            if (others == Bundle() && ids.all { it in spared }) return@forEachIndexed
            val new = now.getOrNull(at++) ?: error("$where: bundle $index is not made")
            val place = "$where, bundle $index"
            assertEquals(others, new.copy(statements = emptyList()), "$place: other than before")
            val kept = new.statementIds(objects)
            val keeps = kept.toHashSet()
            assertEquals(ids.filter { it in keeps }, kept, "$place: statements other than before")
            assertTrue(ids.all { it in keeps || it in spared }, "$place: a statement the peer lacks left out")
        }
        val rest = now.drop(at)
        assertTrue(rest.isEmpty() || (at == 0 && rest == listOf(Bundle())), "$where: ${rest.size} bundles more")
    }

    /** Each object the peer lacks, all but the spared statements, first ends no later than before. */
    private fun assertNoLater(
        where: String,
        before: List<Bundle>,
        now: List<Bundle>,
    ) {
        val was = firstFrames(before)
        val goes = firstFrames(now)
        was.forEach { (id, then) ->
            if (id in spared) return@forEach
            val frame = goes[id]
            assertTrue(frame != null, "$where: $id went before and does not now")
            assertTrue(frame <= then, "$where: $id ends at frame $frame, against $then before")
        }
    }

    /** Per object, the frame the first bundle of [bundles] that carries it ends at. */
    private fun firstFrames(bundles: List<Bundle>): Map<Id, Int> {
        val ends = bundles.endFrames()
        val out = HashMap<Id, Int>()
        bundles.forEachIndexed { index, bundle -> bundle.objects(objects).forEach { out.getOrPut(it) { ends[index] } } }
        return out
    }
}

/**
 * Two plans of one connection, generated: the first, then a change of state that brings more
 * statements and rows; each sender keeps its own [PeerHas], fed from its own bundles.
 */
private class Generated(private val random: Random) {
    private val objects = Objects()
    private val adds = List(ADDS) { objects.statement(random.nextInt(ADD_MIN, ADD_MAX)) }
    private val people = List(PEOPLE) { objects.statement(TINY_MIN) }
    private val removals = (people + objects.host).filter { random.nextBoolean() }.associateWith {
        List(random.nextInt(1, REMOVALS_MAX)) { objects.statement(TINY_MIN) }
    }

    /** One packing as [run] makes its first, without the checks. */
    fun packing(): Packing {
        val large = random.nextInt(LARGE_ONE_IN) == 0
        return packing(statements(if (large) random.nextInt(LARGE_MIN, LARGE_MAX) else random.nextInt(SMALL_MAX)))
    }

    fun run(where: String): Seen {
        val large = random.nextInt(LARGE_ONE_IN) == 0
        val first = packing(statements(if (large) random.nextInt(LARGE_MIN, LARGE_MAX) else random.nextInt(SMALL_MAX)))
        val (beforeIds, nowIds) = first.compare("$where, plan 1")
        val before = PeerHas().also { it.handed(beforeIds) }
        val now = PeerHas().also { it.handed(nowIds) }
        // The state changes: more statements; each sender lists again what the list before would list.
        val listed = first.packed + statements(random.nextInt(ADDED_MAX))
        val listedBefore = listed.filter { !before.hasStatement(it) }
        val listedNow = listed.filter { !now.hasStatement(it) && !now.wasSpared(it) }
        assertEquals(listedBefore, listedNow, "$where: the second lists differ")
        val second = packing(listedNow)
        val (_, secondIds) = second.compare("$where, plan 2")
        val guarded = listOf(first to nowIds, second to secondIds).count { (packing, ids) ->
            ids.statements.any { it in packing.spared }
        }
        return Seen(nowIds.spared.size + secondIds.spared.size, guarded)
    }

    private fun statements(count: Int): List<Id> = List(count) {
        objects.statement(size(), gone = random.nextInt(GONE_ONE_IN) == 0)
    }

    private fun packing(packed: List<Id>): Packing {
        val share = random.nextDouble()
        val entries = List(random.nextInt(ENTRIES_MAX)) { row() }
        val payloads = List(random.nextInt(PAYLOADS_MAX)) { objects.payloadAlone(size()) }
        val headers = entries.flatMap { row -> listOf(row.entry) + row.named.map { it.header } }
        val writers = (headers + payloads).associateWith { people.random(random) }
        return Packing(
            objects = objects,
            packed = packed,
            spared = packed.filterTo(HashSet()) { random.nextDouble() < share },
            transitions = packed.filterTo(HashSet()) { random.nextInt(TRANSITION_ONE_IN) == 0 },
            entries = entries,
            payloads = payloads,
            removals = removals,
            writers = writers,
        )
    }

    /** An object's size: tiny, middling or near the limit of 256 KiB. */
    private fun size(): Int = when (random.nextInt(SIZE_KINDS)) {
        0 -> random.nextInt(TINY_MIN, TINY_MAX)
        1 -> random.nextInt(TINY_MAX, MIDDLE_MAX)
        else -> random.nextInt(MIDDLE_MAX, NEAR_LIMIT)
    }

    private fun row(): EntryRow {
        val entry = objects.header(size())
        val payload = random.nextBoolean()
        if (payload) objects.payload(entry, size())
        val named = List(random.nextInt(NAMED_MAX)) { NamedRow(objects.header(size()), adds.random(random)) }
        return EntryRow(entry, payload, adds.random(random), named)
    }

    private companion object {
        const val LARGE_ONE_IN = 6
        const val LARGE_MIN = 26
        const val LARGE_MAX = 34
        const val SMALL_MAX = 18
        const val ADDED_MAX = 12
        const val ADDS = 3
        const val ADD_MIN = 9_000
        const val ADD_MAX = 12_000
        const val PEOPLE = 3
        const val REMOVALS_MAX = 3
        const val GONE_ONE_IN = 25
        const val TRANSITION_ONE_IN = 12
        const val ENTRIES_MAX = 7
        const val PAYLOADS_MAX = 3
        const val NAMED_MAX = 3
        const val SIZE_KINDS = 3
        const val TINY_MIN = 32
        const val TINY_MAX = 1_024
        const val MIDDLE_MAX = 64 * 1024
        const val NEAR_LIMIT = 262_000
    }
}

/** The statement ids [this] bundle carries, by [objects]. */
private fun Bundle.statementIds(objects: Objects): List<Id> = statements.map(objects::idOf)

/** The statement ids [this] bundle carries in the order [BundledIds.statements] tells them. */
private fun Bundle.carried(objects: Objects): List<Id> = statementIds(objects) + entries.flatMap { row ->
    listOfNotNull(row.deviceAdd) + row.named.mapNotNull { it.deviceAdd }
}.map(objects::idOf)

/** Every object [this] bundle carries, by [objects]: payloads apart from their headers. */
private fun Bundle.objects(objects: Objects): List<Id> = carried(objects) + entries.flatMap { row ->
    listOf(row.header) + listOfNotNull(row.payload) + row.named.map { it.header }
}.map(objects::idOf) + payloads.map(objects::idOf)

/** [objects], with each statement's size told apart from its bytes; [read] tells whose bytes were read, in order. */
private class SizesApart(private val objects: Objects) : ObjectBytes by objects {
    val read = mutableListOf<Id>()

    override fun statement(id: Id): PublicBytes? = objects.statement(id).also { read += id }

    override fun statementSize(id: Id): Int? = objects.statementSizeOf(id)
}

/**
 * [objects] as the app reads them for one slice: the bytes of each statement read once and kept,
 * the size of one whose bytes were not read asked apart, once. [bytesRead] and [sizesRead] tell
 * what went to the store, in order.
 */
private class SliceStore(private val objects: Objects) : ObjectBytes by objects {
    private val statements = HashMap<Id, PublicBytes?>()
    private val sizes = HashMap<Id, Int?>()
    val bytesRead = mutableListOf<Id>()
    val sizesRead = mutableListOf<Id>()

    override fun statement(id: Id): PublicBytes? = statements.getOrPut(id) {
        bytesRead += id
        objects.statement(id)
    }

    override fun statementSize(id: Id): Int? = statements[id]?.size ?: sizes.getOrPut(id) {
        sizesRead += id
        objects.statementSizeOf(id)
    }
}

/**
 * The objects of one generated hand-over, by id of [ID_SIZE] bytes: each object's bytes are
 * unique, so a bundle tells which it carries ([idOf]). A payload is known by an id of its own,
 * apart from its entry ([payloadId]).
 */
private class Objects : ObjectBytes {
    private var drawn = 0L
    private val statements = HashMap<Id, Int>()
    private val headers = HashMap<Id, Int>()
    private val payloads = HashMap<Id, Pair<Id, Int>>()
    private val made = HashMap<PublicBytes, Id>()
    val gone = HashSet<Id>()
    val host = next()

    private fun next(): Id {
        val n = ++drawn
        return Id.of(ByteArray(ID_SIZE) { index -> (n shr (Byte.SIZE_BITS * (ID_SIZE - 1 - index))).toByte() })
    }

    fun statement(
        size: Int,
        gone: Boolean = false,
    ): Id = next().also { id ->
        statements[id] = size
        if (gone) this.gone += id
    }

    fun header(size: Int): Id = next().also { headers[it] = size }

    /** Gives the entry [entry] a payload of [size] bytes, known by an id of its own. */
    fun payload(
        entry: Id,
        size: Int,
    ) {
        payloads[entry] = next() to size
    }

    /** A payload of [size] bytes that goes alone: of an entry the receiver holds. */
    fun payloadAlone(size: Int): Id = next().also { payload(it, size) }

    /** The entry of the payload known by [payload]. */
    fun entryOf(payload: Id): Id = payloads.entries.first { it.value.first == payload }.key

    /** The id the payload of [entry] is known by. */
    fun payloadId(entry: Id): Id = payloads.getValue(entry).first

    fun idOf(bytes: PublicBytes): Id = made.getValue(bytes)

    override fun statement(id: Id): PublicBytes? = statements[id]?.takeIf { id !in gone }?.let { bytesOf(id, it) }

    /** The size of [statement]'s bytes, without making them. */
    fun statementSizeOf(id: Id): Int? = statements[id]?.takeIf { id !in gone }?.let { maxOf(it, ID_SIZE) }

    override fun header(id: Id): PublicBytes? = headers[id]?.let { bytesOf(id, it) }

    override fun payload(id: Id): PublicBytes? = payloads[id]?.let { (payload, size) -> bytesOf(payload, size) }

    private fun bytesOf(
        id: Id,
        size: Int,
    ): PublicBytes {
        val head = id.toByteArray()
        return PublicBytes(head.copyOf(maxOf(size, head.size))).also { made[it] = id }
    }

    @Suppress("LongParameterList") // The parts of a hand-over a case varies.
    fun handOver(
        packed: List<Id>,
        spared: Set<Id> = emptySet(),
        transitions: Set<Id> = emptySet(),
        entries: List<EntryRow> = emptyList(),
        payloads: List<Id> = emptyList(),
        removals: Map<Id, List<Id>> = emptyMap(),
        writers: Map<Id, Id> = emptyMap(),
    ) = HandOver(
        basis = Basis(emptySet(), emptySet()),
        host = host,
        statements = packed.filter { it !in spared },
        entries = entries,
        payloads = payloads,
        asks = emptyList(),
        writers = writers,
        removals = removals,
        transitions = transitions,
        packed = packed,
        spared = spared,
    )

    companion object {
        /** Ids of the format's size, so that removals and rows cost what they would. */
        const val ID_SIZE = 32
    }
}
