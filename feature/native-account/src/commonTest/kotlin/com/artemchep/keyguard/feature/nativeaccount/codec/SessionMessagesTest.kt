package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The messages of a session, the bundle, ends, parts and the relay's names. */
class SessionMessagesTest {
    private val fixture = CodecFixture()

    private fun roundTrip(message: SessionMessage): SessionMessage {
        val written = SessionMessages.write(message, naming)
        val read = assertIs<SessionRead.Ok>(SessionMessages.read(written, naming), "$message").message
        assertEquals(message, read)
        assertEquals(written.bytes.toHexString(), SessionMessages.write(read, naming).bytes.toHexString())
        return read
    }

    private fun read(message: MessageBytes): SessionRead = SessionMessages.read(message, naming)

    private fun bundle(field: Pair<Int, CborItem>) = MessageBytes(SessionTypes.BUNDLE, encodeCbor(cborMap(field)))

    private val ends = endsOf(
        statements = mapOf(id(2) to listOf(id(5), id(4), id(5)), id(1) to listOf(id(6))),
        chains = mapOf(ChainId(id(9), id(8)) to listOf(id(3)), ChainId(id(7), id(8)) to listOf(id(1), id(2))),
    )

    private val entry = BundleEntry(
        header = publicBytes(1, 400),
        payload = publicBytes(2, 300),
        deviceAdd = publicBytes(3, 1_890),
        named = listOf(NamedHeader(publicBytes(4, 400), publicBytes(5, 1_890))),
    )

    private val fields: Map<String, Bundle> = mapOf(
        "removals" to Bundle(removals = mapOf(id(1) to listOf(id(2), id(3)))),
        "statements" to Bundle(statements = listOf(publicBytes(6, 1_790), publicBytes(7, 1_890))),
        "entries" to Bundle(entries = listOf(entry, BundleEntry(publicBytes(8, 413)))),
        "payloads" to Bundle(payloads = listOf(publicBytes(9, 296))),
        // Kind 3 requests a statement by id.
        "asks" to Bundle(
            asks = listOf(Ask(AskKind.Header, id(10)), Ask(AskKind.Payload, id(11)), Ask(AskKind.Statement, id(14))),
        ),
        "icons" to Bundle(icons = listOf(publicBytes(15, 76))),
        "names" to Bundle(names = listOf(publicBytes(12, 30))),
        "boxes" to Bundle(boxes = listOf(publicBytes(13, 327))),
        "ends" to Bundle(ends = ends),
    )

    /** The objects here are not the format's bytes: each header names the `deviceAdd` it comes with. */
    private val naming = TableNaming(fixture.primitives).with(fields.getValue("entries"))

    @Test
    fun `a bundle of each field alone and of all together is read back as it was written`() {
        fields.forEach { (name, bundle) ->
            val read = roundTrip(SessionMessage.BundlePart(bundle, more = name == "asks"))
            assertEquals(bundle, (read as SessionMessage.BundlePart).bundle, name)
        }
        val all = fields.values.reduce(Bundle::plus)
        roundTrip(SessionMessage.BundlePart(all, more = false))
        roundTrip(SessionMessage.BundlePart(Bundle(), more = false))
    }

    @Test
    fun `the other messages are read back as they were written`() {
        roundTrip(SessionMessage.Hello(listOf(1uL, 2uL), listOf(1uL), ends.digest(fixture.primitives)))
        roundTrip(SessionMessage.Hello(emptyList(), emptyList(), publicBytes(1, 32)))
        roundTrip(SessionMessage.EndsPart(ends, more = true))
        roundTrip(SessionMessage.EndsPart(Ends.None, more = false))
        roundTrip(SessionMessage.BlobAsk(id(1), publicBytes(2, 16), from = 65_552uL, length = 65_552uL))
        roundTrip(SessionMessage.BlobData(publicBytes(2, 16), from = 0uL, bytes = publicBytes(3, 100_000)))
        roundTrip(SessionMessage.BlobNone(publicBytes(2, 16)))
        roundTrip(SessionMessage.Bye(3uL))
    }

    @Test
    fun `session profiles are optional bounded and ignorable`() {
        val hello = SessionMessage.Hello(listOf(1uL), listOf(1uL), publicBytes(1, 32))
        roundTrip(hello.copy(profiles = listOf(2, 254)))
        val original = SessionMessages.write(hello, naming)
        val base = (decodeCbor(original.bytes, MESSAGE_LIMIT) as Decoded.Item).item as CborMap
        assertTrue(5uL !in base.entries)
        val two = CborUInt(2uL)
        val invalid = listOf(
            two,
            CborList(emptyList()),
            CborList(listOf(two, two)),
            CborList(listOf(CborUInt(256uL))),
            CborList(List(9) { CborUInt((it + 1).toULong()) }),
        )
        invalid.forEach { value ->
            val wire = encodeCbor(CborMap(base.entries + (5uL to value)))
            assertEquals(hello, assertIs<SessionRead.Ok>(read(MessageBytes(SessionTypes.HELLO, wire))).message)
        }
    }

    @Test
    fun `Hello lists each version once and two builds use the highest both speak`() {
        val versions = CborList(listOf(CborUInt(1uL), CborUInt(2uL), CborUInt(1uL)))
        val bytes = encodeCbor(cborMap(1 to versions, 3 to publicBytes(1, 32).cbor()))
        val hello = assertIs<SessionRead.Ok>(read(MessageBytes(SessionTypes.HELLO, bytes))).message
        hello as SessionMessage.Hello
        assertEquals(listOf(1uL, 2uL), hello.transports)
        assertEquals(2uL, hello.sharedTransport(listOf(1uL, 2uL, 3uL)))
        assertEquals(1uL, hello.sharedTransport(listOf(1uL)))
        assertNull(hello.sharedTransport(listOf(4uL)))
    }

    @Test
    fun `an unknown ask is skipped without losing known asks on either side`() {
        fun ask(
            kind: ULong,
            n: Int,
        ) = CborList(listOf(CborUInt(kind), id(n).cbor()))
        val rows = CborList(listOf(ask(3u, 1), ask(4u, 2), ask(2u, 3)))
        val part = assertIs<SessionMessage.BundlePart>(assertIs<SessionRead.Ok>(read(bundle(9 to rows))).message)
        assertEquals(listOf(Ask(AskKind.Statement, id(1)), Ask(AskKind.Payload, id(3))), part.bundle.asks)
        val unknown = CborList(listOf(ask(ULong.MAX_VALUE, 2)))
        val only = assertIs<SessionRead.Ok>(read(bundle(9 to unknown))).message
        assertEquals(SessionMessage.BundlePart(Bundle(), more = false), only)
    }

    @Test
    fun `a type this build does not know is skipped whole and a message that breaks its layout is refused`() {
        assertEquals(SessionRead.Skipped(0x08), read(MessageBytes(0x08, byteArrayOf(1, 2, 3))))
        assertEquals(SessionRead.Skipped(0x44), read(MessageBytes(0x44, ByteArray(0))))
        val refused = listOf(
            MessageBytes(SessionTypes.BYE, byteArrayOf(0x18)),
            MessageBytes(SessionTypes.BYE, encodeCbor(cborMap(1 to CborUInt(1uL), 2 to CborUInt(1uL)))),
            MessageBytes(SessionTypes.BLOB_NONE, encodeCbor(cborMap(1 to publicBytes(1, 15).cbor()))),
            MessageBytes(SessionTypes.ENDS, encodeCbor(cborMap(3 to CborBool(false)))),
            MessageBytes(SessionTypes.BUNDLE, encodeCbor(cborMap(4 to id(1).cbor()))),
            MessageBytes(SessionTypes.BUNDLE, encodeCbor(CborMap(mapOf(6uL to CborList(emptyList()))))),
            // Every ask still needs an unsigned kind and a 32-byte id.
            bundle(9 to CborList(listOf(CborList(listOf(CborUInt(4uL)))))),
            bundle(9 to CborList(listOf(CborList(listOf(CborText("4"), id(1).cbor()))))),
            bundle(9 to CborList(listOf(CborList(listOf(CborUInt(4uL), publicBytes(1, 31).cbor()))))),
            bundle(9 to CborList(listOf(CborList(listOf(CborUInt(3uL), publicBytes(1, 31).cbor()))))),
            MessageBytes(SessionTypes.BUNDLE, encodeCbor(cborMap(12 to CborMap(emptyMap())))),
            bundle(5 to CborList(listOf(CborList(listOf(id(1).cbor(), CborList(emptyList())))))),
        )
        refused.forEach { assertIs<SessionRead.Refused>(read(it), "$it") }
        val icons = bundle(15 to CborList(listOf(publicBytes(1, 76).cbor())))
        assertIs<SessionRead.Ok>(read(icons))
        // An odd key no build knows is ignored, as in any map.
        val odd = encodeCbor(cborMap(1 to CborUInt(1uL), 3 to CborUInt(9uL)))
        assertEquals(SessionRead.Ok(SessionMessage.Bye(1uL)), read(MessageBytes(SessionTypes.BYE, odd)))
    }

    @Test
    fun `ends have one order whatever order they are given in and the digest follows it`() {
        val other = endsOf(
            statements = mapOf(id(1) to listOf(id(6), id(6)), id(2) to listOf(id(4), id(5))),
            chains = mapOf(
                ChainId(id(7), id(8)) to setOf(id(2), id(1)),
                ChainId(id(9), id(8)) to listOf(id(3)),
                ChainId(id(1), id(1)) to emptyList(),
            ),
        )
        assertEquals(ends, other)
        assertEquals(ends.digest(fixture.primitives), other.digest(fixture.primitives))
        assertEquals(listOf(id(1), id(2)), ends.statements.keys.toList())
        assertEquals(listOf(ChainId(id(7), id(8)), ChainId(id(9), id(8))), ends.chains.keys.toList())
        assertNotEquals(ends.digest(fixture.primitives), Ends.None.digest(fixture.primitives))
    }

    @Test
    fun `parts of ends and of a bundle each fit their limit and join into the whole`() {
        // Persons of their own: a person's row in the joined bundle is one device's, count and digest.
        val many = endsOf(
            statements = (11..50).associate { id(it) to (100..130).map(::id) },
            chains = (1..30).associate { ChainId(id(it), id(it + 1)) to (200..260).map(::id) },
        )
        val endsParts = Parts.ends(many, limit = 4_096)
        assertTrue(endsParts.size > 10)
        endsParts.forEachIndexed { index, part ->
            assertEquals(index < endsParts.lastIndex, part.more)
            assertTrue(SessionMessages.write(part, naming).bytes.size <= 4_096)
            roundTrip(part)
        }
        assertEquals(many, endsParts.map { it.ends }.reduce(Ends::plus))

        val bundle = fields.values.reduce(Bundle::plus) + Bundle(
            removals = (1..20).associate { id(it) to (300..340).map(::id) },
            statements = (1..30).map { publicBytes(it, 1_890) },
            ends = many,
        )
        val parts = Parts.bundle(bundle, limit = 8_192)
        assertTrue(parts.size > 10)
        parts.forEachIndexed { index, part ->
            assertEquals(index < parts.lastIndex, part.more)
            assertTrue(SessionMessages.write(part, naming).bytes.size <= 8_192, "part $index")
            roundTrip(part)
        }
        assertEquals(bundle, parts.map { it.bundle }.reduce(Bundle::plus))
        assertEquals(listOf(SessionMessage.BundlePart(Bundle(), more = false)), Parts.bundle(Bundle()))
    }

    @Test
    fun `the nested ends allowance reduces the room for a row and its deviceAdds`() {
        // The full row costs 4,924 bytes with both adds. The base is 51 bytes without ends.
        val plain = Bundle(entries = listOf(entry))
        val limit = 4_924 + 51
        assertEquals(plain, Parts.bundle(plain, limit).single().bundle)
        val mixed = plain.copy(ends = endsOf(mapOf(id(1) to listOf(id(2)))))
        assertEquals(listOf(entry), Parts.bundle(mixed, limit + 14).first().bundle.entries)
        val parts = Parts.bundle(mixed, limit + 13)
        assertEquals(2, parts.size)
        parts.forEach {
            assertTrue(SessionMessages.write(it, naming).bytes.size <= limit + 13)
            roundTrip(it)
        }
        val split = listOf(entry.copy(named = emptyList()), BundleEntry(entry.header, named = entry.named))
        assertEquals(mixed.copy(entries = split), parts.map { it.bundle }.reduce(Bundle::plus))
    }

    /** Two devices' `deviceAdd`s, in ascending order of their ids; rows of their headers; and the naming of both. */
    private inner class TwoDevices {
        val adds = listOf(publicBytes(30, 1_890), publicBytes(31, 1_890))
            .sortedBy(BundleNaming.of(fixture.primitives)::deviceAddId)
        val headers = (40..44).map { publicBytes(it, 413) }

        /** Headers 0, 1 and 3 by the first device, 2 by the second; 4 has a `v` above 1. */
        val naming = TableNaming(
            primitives = fixture.primitives,
            names = mapOf(headers[0] to adds[0], headers[1] to adds[0], headers[2] to adds[1], headers[3] to adds[0]),
            later = setOf(headers[4]),
        )

        /** A Bundle message of [entries] and [deviceAdds] as given, a row a map of its keys; an empty list is kept. */
        fun message(
            entries: List<Map<Int, CborItem>>,
            deviceAdds: List<PublicBytes>,
        ): MessageBytes {
            val rows = CborList(entries.map { row -> CborMap(row.mapKeys { (key, _) -> key.toULong() }) })
            val adds = CborList(deviceAdds.map { it.cbor() })
            val map = CborMap(mapOf(BUNDLE_ENTRIES.toULong() to rows, BUNDLE_DEVICE_ADDS.toULong() to adds))
            return MessageBytes(SessionTypes.BUNDLE, encodeCbor(map))
        }

        fun row(
            header: Int,
            vararg named: Int,
        ): Map<Int, CborItem> = mapOf(1 to headers[header].cbor()) +
            (if (named.isEmpty()) emptyMap() else mapOf(4 to CborList(named.map { headers[it].cbor() })))
    }

    @Test
    fun `a bundle carries each deviceAdd once in the order of ids and each header comes with the one it names`() {
        val two = TwoDevices()
        val named = NamedHeader(two.headers[2], two.adds[1])
        val bundle = Bundle(
            entries = listOf(
                BundleEntry(two.headers[0], deviceAdd = two.adds[0], named = listOf(named)),
                BundleEntry(two.headers[1], deviceAdd = two.adds[0]),
            ),
        )
        val written = SessionMessages.write(SessionMessage.BundlePart(bundle, more = false), two.naming)
        val expected = two.message(listOf(two.row(0, 2), two.row(1)), two.adds)
        assertEquals(expected.bytes.toHexString(), written.bytes.toHexString())
        val read = assertIs<SessionRead.Ok>(SessionMessages.read(written, two.naming)).message
        assertEquals(SessionMessage.BundlePart(bundle, more = false), read)
        // A row written without its deviceAdd, whose header names one the bundle carries, is read with it.
        val without = bundle.copy(entries = listOf(bundle.entries[0], bundle.entries[1].copy(deviceAdd = null)))
        val again = SessionMessages.write(SessionMessage.BundlePart(without, more = false), two.naming)
        assertEquals(written.bytes.toHexString(), again.bytes.toHexString())
    }

    @Test
    fun `deviceAdds out of order twice or named by no header and a named header without one are refused`() {
        val two = TwoDevices()
        val pair = CborList(listOf(two.headers[2].cbor(), two.adds[1].cbor()))
        val refused = mapOf(
            "out of the order of their ids" to two.message(listOf(two.row(0, 2)), two.adds.reversed()),
            "twice" to two.message(listOf(two.row(0, 2)), listOf(two.adds[0]) + two.adds),
            "named by no header" to two.message(listOf(two.row(0)), two.adds),
            "an empty list" to two.message(listOf(two.row(0)), emptyList()),
            "a header in key 4 whose deviceAdd it lacks" to two.message(listOf(two.row(0, 2)), two.adds.take(1)),
            "a header in key 4 that names none" to two.message(
                listOf(two.row(0) + (4 to CborList(listOf(publicBytes(50, 413).cbor())))),
                two.adds.take(1),
            ),
            "a header and deviceAdd pair in key 4" to two.message(
                listOf(two.row(0) + (4 to CborList(listOf(pair)))),
                two.adds,
            ),
        )
        refused.forEach { (why, message) ->
            assertIs<SessionRead.Refused>(SessionMessages.read(message, two.naming), why)
        }
    }

    @Test
    fun `a header that names none and what a header of a later format may own are read without a deviceAdd`() {
        val two = TwoDevices()
        fun bundleOf(message: MessageBytes): Bundle {
            val read = assertIs<SessionRead.Ok>(SessionMessages.read(message, two.naming))
            return assertIs<SessionMessage.BundlePart>(read.message).bundle
        }

        // A row's own header that names none is a row without its deviceAdd.
        val other = publicBytes(51, 413)
        val alone = bundleOf(two.message(listOf(two.row(0), mapOf(1 to other.cbor())), two.adds.take(1)))
        assertEquals(listOf(two.adds[0], null), alone.entries.map { it.deviceAdd })
        // A header of a later format names none: in key 4 it is kept without one, and a deviceAdd
        // no header names may be its, left out with it.
        val later = bundleOf(two.message(listOf(two.row(0, 4)), two.adds))
        assertEquals(two.adds[0], later.entries.single().deviceAdd)
        assertEquals(listOf(NamedHeader(two.headers[4], null)), later.entries.single().named)
        assertEquals(listOf(two.adds[0]), later.deviceAdds())
        val ownLater = bundleOf(two.message(listOf(two.row(4), two.row(1)), two.adds))
        assertEquals(listOf(null, two.adds[0]), ownLater.entries.map { it.deviceAdd })
        // Ignore unassigned odd keys such as row key 3.
        val keyThree = bundleOf(two.message(listOf(two.row(1) + (3 to two.adds[0].cbor())), two.adds.take(1)))
        assertEquals(two.adds[0], keyThree.entries.single().deviceAdd)
    }

    @Test
    fun `a part carries the deviceAdds its own rows name and the parts join into one bundle`() {
        val two = TwoDevices()
        val bundle = Bundle(
            entries = listOf(
                BundleEntry(two.headers[0], payload = publicBytes(60, 3_000), deviceAdd = two.adds[0]),
                BundleEntry(two.headers[1], payload = publicBytes(61, 3_000), deviceAdd = two.adds[0]),
                BundleEntry(two.headers[2], payload = publicBytes(62, 3_000), deviceAdd = two.adds[1]),
            ),
        )
        val parts = Parts.bundle(bundle, limit = 6_000)
        assertEquals(3, parts.size)
        val written = parts.map { SessionMessages.write(it, two.naming) }
        written.forEach { assertTrue(it.bytes.size <= 6_000) }
        // Each part is a bundle for the rules, and carries the deviceAdd of its own row alone.
        val read = written.map { message ->
            val ok = assertIs<SessionRead.Ok>(SessionMessages.read(message, two.naming))
            assertIs<SessionMessage.BundlePart>(ok.message)
        }
        val carried = read.map { it.bundle.deviceAdds() }
        assertEquals(listOf(listOf(two.adds[0]), listOf(two.adds[0]), listOf(two.adds[1])), carried)
        assertEquals(bundle, read.map { it.bundle }.reduce(Bundle::plus))
        assertEquals(two.adds.toSet(), bundle.deviceAdds().toSet())
    }

    @Test
    fun `two devices work out the same names for the relay and opposite slots`() {
        val primitives = fixture.primitives
        val a = SealingKeys.of(primitives, bytes(1, 32))
        val b = SealingKeys.of(primitives, bytes(2, 32))
        val ofA = RelayNames.of(primitives, a, b.publicKey, id(1), me = id(3), peer = id(4))!!
        val ofB = RelayNames.of(primitives, b, a.publicKey, id(1), me = id(4), peer = id(3))!!
        assertEquals(ofA.room, ofB.room)
        assertEquals(ofA.signalKey.toHexString(), ofB.signalKey.toHexString())
        assertEquals(64, ofA.signalKey.size)
        assertEquals(ofA.toPeer, ofB.fromPeer)
        assertEquals(ofA.fromPeer, ofB.toPeer)
        assertNotEquals(ofA.toPeer, ofA.fromPeer)
        assertEquals(0 to 1, ofA.signalName to ofB.signalName)
        val otherAccount = RelayNames.of(primitives, a, b.publicKey, id(2), me = id(3), peer = id(4))!!
        assertNotEquals(ofA.room, otherAccount.room)
        assertTrue("signal" !in ofA.toString() || ofA.signalKey.toHexString() !in ofA.toString())
    }
}
