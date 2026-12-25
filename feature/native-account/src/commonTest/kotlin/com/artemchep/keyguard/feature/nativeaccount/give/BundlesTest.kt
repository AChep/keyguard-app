package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.Parts
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.endsOf
import com.artemchep.keyguard.feature.nativeaccount.codec.id
import com.artemchep.keyguard.feature.nativeaccount.codec.publicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a hand-over is sent as: bundles of at most 16 parts. */
class BundlesTest {
    /** Every object is [size] bytes, its first bytes its id. */
    private fun objects(size: Int) = object : ObjectBytes {
        private fun of(id: Id) = PublicBytes(id.toByteArray() + ByteArray(size - id.toByteArray().size))

        override fun statement(id: Id) = of(id)

        override fun header(id: Id) = of(id)

        override fun payload(id: Id) = of(id)
    }

    private fun handOver(
        statements: List<Id> = emptyList(),
        entries: List<EntryRow> = emptyList(),
        removals: Map<Id, List<Id>> = emptyMap(),
        writers: Map<Id, Id?> = emptyMap(),
        payloads: List<Id> = emptyList(),
    ) = HandOver(
        basis = Basis(emptySet(), emptySet()),
        host = id(0),
        statements = statements,
        entries = entries,
        payloads = payloads,
        asks = emptyList(),
        writers = writers,
        removals = removals,
    )

    private fun PublicBytes.id(): Id = Id.of(toByteArray().copyOf(32))

    @Test
    fun `only accepted payloads add their signers and removal rows keep source order`() {
        val host = id(0)
        val first = id(1)
        val second = id(2)
        val dropped = id(3)
        val plan = handOver(
            payloads = listOf(id(10), id(11), id(12), id(13)),
            writers = mapOf(id(10) to first, id(11) to second, id(12) to dropped, id(13) to second),
            removals = linkedMapOf(
                second to listOf(id(20)),
                host to listOf(id(21)),
                first to listOf(id(22)),
                dropped to List(10) { id(30 + it) },
            ),
        )
        val budget = BundleBudget(
            bundle = 300,
            entry = 300,
            removalRow = 0,
            dropsWhatDoesNotFit = true,
            deviceAddCopies = 1,
        )
        val fitted = plan.fitBundles(objects(32), budget)
        assertEquals(listOf(id(12)), fitted.dropped)
        val signers = fitted.bundles.map { it.bundle.removals.keys.toList() }
        assertEquals(listOf(listOf(second, host, first), listOf(second, host)), signers)
    }

    @Test
    fun `a mixed bundle reserves ends even in the parts with only statements`() {
        // With 231 bytes a plain part holds two 90-byte statements. Reserving ends leaves
        // room for one. The final person's row needs a part of its own.
        val plain = Bundle(statements = List(BUNDLE_PARTS_LIMIT - 1) { publicBytes(it, 85) })
        assertEquals(8, Parts.bundle(plain, limit = 231).size)
        val mixed = plain.copy(ends = endsOf(mapOf(id(1) to listOf(id(2)))))
        val parts = Parts.bundle(mixed, limit = 231)
        assertEquals(BUNDLE_PARTS_LIMIT, parts.size)
        assertEquals(mixed, parts.map { it.bundle }.reduce(Bundle::plus))
    }

    @Test
    fun `statements that need more than 16 parts go in several bundles in their order`() {
        val removal = id(1)
        val ids = listOf(removal) + (2 until 100).map(::id)
        val entries = listOf(EntryRow(id(500), true, null, emptyList()))
        val plan = handOver(statements = ids, entries = entries, removals = mapOf(id(0) to listOf(removal)))
        val bundles = plan.toBundles(objects(OBJECT_LIMIT))
        assertTrue(bundles.size > 1)
        bundles.forEach { assertTrue(Parts.bundle(it).size <= BUNDLE_PARTS_LIMIT, "${Parts.bundle(it).size} parts") }
        assertEquals(ids, bundles.flatMap { it.statements }.map { it.id() })
        // The removal a bundle of entries names was sent in it or before it.
        val named = bundles.indexOfFirst { it.removals.isNotEmpty() }
        assertEquals(mapOf(id(0) to listOf(removal)), bundles[named].removals)
        assertTrue(bundles.take(named + 1).flatMap { it.statements }.any { it.id() == removal })
    }

    @Test
    fun `an entry whose headers do not fit one part is sent in several rows never thrown`() {
        val named = (10 until 30).map { NamedRow(id(it), deviceAdd = id(1000 + it)) }
        val row = EntryRow(id(5), payload = true, deviceAdd = id(6), named = named)
        val bundles = handOver(entries = listOf(row)).toBundles(objects(OBJECT_LIMIT))
        bundles.forEach { bundle ->
            val parts = Parts.bundle(bundle)
            assertTrue(parts.size <= BUNDLE_PARTS_LIMIT)
            // Every row of the entry is of that entry; the first carries its payload.
            assertTrue(bundle.entries.all { it.header.id() == id(5) })
            assertTrue(bundle.entries.first().payload != null)
        }
        val sent = bundles.flatMap { it.entries }.flatMap { it.named }.map { it.header.id() }
        // What is sent is named in its order, so each header comes after the one that names it.
        assertEquals(named.map { it.header }.take(sent.size), sent)
        assertTrue(sent.isNotEmpty())
    }
}
