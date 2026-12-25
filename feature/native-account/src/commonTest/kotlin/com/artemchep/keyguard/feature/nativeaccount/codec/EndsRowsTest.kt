package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A person's row of ends, `[person, [id], count, digest]`. Its count and digest
 * are what a device holds of that person's statements, so that two devices with the same tips over
 * different statements show they differ.
 */
class EndsRowsTest {
    private val primitives = CodecFixture().primitives
    private val naming = BundleNaming.of(primitives)

    /** Two of the person's statements behind its two tips. */
    private val held = listOf(id(9), id(4), id(1), id(5))
    private val row = StatementRow.of(tips = listOf(id(5), id(4)), held = held, primitives = primitives)
    private val ends = Ends.of(
        statements = mapOf(id(2) to row, id(3) to StatementRow.of(listOf(id(6)), listOf(id(6)), primitives)),
        chains = mapOf(ChainId(id(7), id(8)) to listOf(id(1))),
    )

    private fun endsMessage(vararg rows: CborItem): MessageBytes =
        MessageBytes(SessionTypes.ENDS, encodeCbor(cborMap(ENDS_STATEMENTS to CborList(rows.toList()))))

    private fun cborRow(
        person: Id,
        tips: List<Id>,
        count: CborItem,
        digest: CborItem,
    ): CborList = CborList(listOf(person.cbor(), cborIds(tips), count, digest))

    @Test
    fun `a row holds the tips how many statements the device holds and their digest and is read back`() {
        assertEquals(listOf(id(4), id(5)), row.tips)
        assertEquals(4uL, row.count)
        val joined = held.sorted().fold(ByteArray(0)) { bytes, id -> bytes + id.toByteArray() }
        assertEquals(PublicBytes(primitives.hash(Labels.PERSON_STATEMENTS, joined)), row.digest)
        // The same statements in another order, or one twice, make the same row.
        assertEquals(row, StatementRow.of(listOf(id(4), id(5), id(5)), held.reversed() + id(1), primitives))

        val written = SessionMessages.write(SessionMessage.EndsPart(ends, more = false), naming)
        val first = (decodeCbor(written.bytes, OBJECT_LIMIT) as Decoded.Item).item
            .let { (it as CborMap).entries.getValue(1uL) as CborList }.items.first() as CborList
        assertEquals(listOf(id(2).cbor(), cborIds(row.tips), CborUInt(4uL), row.digest.cbor()), first.items)
        val read = assertIs<SessionRead.Ok>(SessionMessages.read(written, naming)).message
        assertEquals(SessionMessage.EndsPart(ends, more = false), read)
        val bundle = Bundle(ends = ends)
        val bundleBytes = SessionMessages.write(SessionMessage.BundlePart(bundle, more = false), naming)
        val inBundle = SessionMessages.read(bundleBytes, naming)
        assertEquals(bundle, (assertIs<SessionRead.Ok>(inBundle).message as SessionMessage.BundlePart).bundle)
    }

    @Test
    fun `the digest of ends covers each person's count and digest`() {
        val counted = Ends.of(ends.statements + (id(2) to row.copy(count = 5uL)), ends.chains)
        val digested = Ends.of(ends.statements + (id(2) to row.copy(digest = PublicBytes(ByteArray(32)))), ends.chains)
        assertEquals(row.tips, counted.statements.getValue(id(2)).tips)
        assertNotEquals(ends, counted)
        assertNotEquals(ends.digest(primitives), counted.digest(primitives))
        assertNotEquals(ends.digest(primitives), digested.digest(primitives))
        assertNotEquals(counted.digest(primitives), digested.digest(primitives))
    }

    @Test
    fun `a row of another shape a short digest a count below its ids or two rows that differ is refused`() {
        val tips = listOf(id(4), id(5))
        val refused = mapOf(
            "two elements" to endsMessage(CborList(listOf(id(2).cbor(), cborIds(tips)))),
            "five elements" to endsMessage(
                CborList(listOf(id(2).cbor(), cborIds(tips), CborUInt(4uL), row.digest.cbor(), CborUInt(0uL))),
            ),
            "a digest of 31 bytes" to endsMessage(cborRow(id(2), tips, CborUInt(4uL), publicBytes(1, 31).cbor())),
            "a digest of 33 bytes" to endsMessage(cborRow(id(2), tips, CborUInt(4uL), publicBytes(1, 33).cbor())),
            "a count of text" to endsMessage(cborRow(id(2), tips, CborText("4"), row.digest.cbor())),
            "a count below its ids" to endsMessage(cborRow(id(2), tips, CborUInt(1uL), row.digest.cbor())),
            "a count of zero" to endsMessage(cborRow(id(2), tips.take(1), CborUInt(0uL), row.digest.cbor())),
            "two rows whose ids pass the count" to endsMessage(
                cborRow(id(2), tips.take(1), CborUInt(1uL), row.digest.cbor()),
                cborRow(id(2), tips.drop(1), CborUInt(1uL), row.digest.cbor()),
            ),
            "two rows with two counts" to endsMessage(
                cborRow(id(2), tips.take(1), CborUInt(4uL), row.digest.cbor()),
                cborRow(id(2), tips.drop(1), CborUInt(5uL), row.digest.cbor()),
            ),
            "two rows with two digests" to endsMessage(
                cborRow(id(2), tips.take(1), CborUInt(4uL), row.digest.cbor()),
                cborRow(id(2), tips.drop(1), CborUInt(4uL), publicBytes(1, 32).cbor()),
            ),
        )
        refused.forEach { (why, message) -> assertIs<SessionRead.Refused>(SessionMessages.read(message, naming), why) }
        // Two rows of one person that agree are one row.
        val twice = endsMessage(
            cborRow(id(2), tips.take(1), CborUInt(4uL), row.digest.cbor()),
            cborRow(id(2), tips.drop(1), CborUInt(4uL), row.digest.cbor()),
        )
        val read = assertIs<SessionRead.Ok>(SessionMessages.read(twice, naming)).message
        assertEquals(Ends.of(mapOf(id(2) to row), emptyMap()), (read as SessionMessage.EndsPart).ends)
    }

    @Test
    fun `a row cut over parts carries its count and digest in each and parts that differ there do not join`() {
        val many = (100..400).map(::id)
        val big = Ends.of(mapOf(id(2) to StatementRow.of(many, many + id(1), primitives)), emptyMap())
        val parts = Parts.ends(big, limit = 2_048)
        assertTrue(parts.size > 3)
        parts.forEach { part ->
            val one = part.ends.statements.getValue(id(2))
            assertEquals(big.statements.getValue(id(2)).copy(tips = one.tips), one)
            assertTrue(SessionMessages.write(part, naming).bytes.size <= 2_048)
        }
        val ends = parts.map { it.ends }
        assertTrue(ends.zipWithNext().all { (a, b) -> a.joinsWith(b) })
        assertEquals(big, ends.reduce(Ends::plus))

        val one = Ends.of(mapOf(id(2) to row.copy(tips = listOf(id(4)))), emptyMap())
        val other = Ends.of(mapOf(id(3) to row), emptyMap())
        assertTrue(one.joinsWith(other))
        assertFalse(one.joinsWith(Ends.of(mapOf(id(2) to row.copy(tips = listOf(id(5)), count = 5uL)), emptyMap())))
        val digest = PublicBytes(ByteArray(32))
        assertFalse(one.joinsWith(Ends.of(mapOf(id(2) to row.copy(tips = listOf(id(5)), digest = digest)), emptyMap())))
        // Tips joined past the count.
        val small = row.copy(tips = listOf(id(4)), count = 1uL)
        assertFalse(
            Ends.of(mapOf(id(2) to small), emptyMap())
                .joinsWith(Ends.of(mapOf(id(2) to small.copy(tips = listOf(id(5)))), emptyMap())),
        )
        val counted = Ends.of(mapOf(id(2) to row.copy(count = 5uL)), emptyMap())
        assertFalse(Bundle(ends = one).joinsWith(Bundle(ends = counted)))
    }
}
