package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntriesTest {
    private val fixture = CodecFixture()
    private val entries = fixture.entries
    private val primitives = fixture.primitives

    private val collection = id(20)
    private val keyId = id(21)
    private val keys = fixture.keys.workingKeys(bytes(30, 32), collection, keyId)
    private val place = EntryPlace(acct = id(1), dev = id(2), auth = collection, prev = id(3), gen = keyId)
    private val what = WhatFields(
        item = itemId(1),
        time = 1_794_816_000_000u,
        set = listOf("/login/password", "/login/uris/0"),
        deleted = listOf("/login/totp"),
        replaces = listOf(id(4)),
    )
    private val payload = PayloadFields(
        values = listOf(
            PayloadValue("/login/password", "\"correct horse\""),
            PayloadValue("/login/uris/0", "{\"uri\":\"https://example.com\"}"),
        ),
        blobs = listOf(BlobRef(id(5), 65_552u)),
    )

    private fun seal(
        what: WhatFields = this.what,
        payload: PayloadFields? = this.payload,
        place: EntryPlace = this.place,
    ): SealedEntry = entries.seal(place, what, payload, keys, fixture.device)

    @Test
    fun `an entry is read back its what opens and its payload matches`() {
        val sealed = seal()
        val header = entries.read(sealed.header).ok()
        assertEquals(sealed.header.size, headerSize(header.fields))
        assertBytes(sealed.header, header.toByteArray())
        assertEquals(primitives.hash("id/entry", sealed.header).toHexString(), header.id.toString())
        assertEquals(place, header.fields.place)
        assertEquals(KeyRef.OfCollection(keyId), header.key)
        val payloadBytes = sealed.payload!!
        val body = item(header.body) as CborMap
        assertFalse(8uL in body.entries)
        val hash = PublicBytes(entries.payloadHash(payloadBytes))
        assertEquals(hash, header.fields.payloadHash)

        val opened = entries.openWhat(header, keys).ok()
        assertEquals(what, opened)
        val match = entries.openPayload(header, opened, keys, payloadBytes)
        assertIs<PayloadMatch.Payload>(match)
        assertEquals(payload, match.fields)

        assertTrue(fixture.signatures.checkEntry(header, fixture.deviceSignKey))
        assertFalse(fixture.signatures.checkEntry(header, fixture.personSignKey))
        val entry = header.toEntryHeader(opened, signed = true)
        assertEquals(id(2), entry.device)
        assertTrue(entry.signed)
        assertEquals(setOf(FieldPath("/login/password"), FieldPath("/login/uris/0")), entry.change.set)
        assertEquals(setOf(FieldPath("/login/totp")), entry.change.deleted)
        assertFalse(header.toEntryHeader(opened, signed = false).signed)
    }

    @Test
    fun `a header read keeps no array of the caller's`() {
        val bytes = seal().header
        val original = bytes.copyOf()
        val expected = entries.read(original.copyOf()).ok()
        val header = entries.read(bytes).ok()
        overwrite(bytes)
        assertContentEquals(original, header.toByteArray())
        assertEquals(entries.idOf(original), header.id)
        assertContentEquals(expected.body, header.body)
        assertEquals(expected.fields, header.fields)
        assertEquals(expected.signature, header.signature)
        assertEquals(expected.key, header.key)
        assertTrue(fixture.signatures.checkEntry(header, fixture.deviceSignKey))
        assertEquals(what, entries.openWhat(header, keys).ok())
        header.toByteArray().fill(0)
        assertContentEquals(original, header.toByteArray())
    }

    @Test
    fun `a payload is matched to the header that names it by its hash alone`() {
        val sealed = seal()
        val header = entries.read(sealed.header).ok()
        val payloadBytes = sealed.payload!!
        assertTrue(entries.namesPayload(header, payloadBytes))
        assertFalse(entries.namesPayload(header, payloadBytes.copyOf().also { it[0] = (it[0] + 1).toByte() }))
        val deleting = entries.read(seal(what = what.copy(set = emptyList()), payload = null).header).ok()
        assertFalse(entries.namesPayload(deleting, payloadBytes))
    }

    @Test
    fun `an entry that only deletes has no payload`() {
        val deleting = what.copy(set = emptyList())
        val sealed = seal(what = deleting, payload = null, place = place.copy(prev = null))
        assertNull(sealed.payload)
        val header = entries.read(sealed.header).ok()
        assertNull(header.fields.payloadHash)
        assertNull(header.fields.place.prev)
        assertEquals(deleting, entries.openWhat(header, keys).ok())
        assertEquals(PayloadMatch.NotThisPayload, entries.openPayload(header, deleting, keys, bytes(1, 296)))
    }

    @Test
    fun `an entry of a private part names its key by a hash of its person`() {
        val person = id(9)
        val partKeys = fixture.keys.privatePartKeys(fixture.sealingSecret, id(1), person)
        val partPlace = place.copy(auth = person, gen = fixture.keys.privatePartKeyId(person))
        val sealed = entries.seal(partPlace, what, payload, partKeys, fixture.device)
        val header = entries.read(sealed.header).ok()
        assertEquals(KeyRef.OfPrivatePart(person), header.key)
        assertEquals(what, entries.openWhat(header, partKeys).ok())
        entries.openWhat(header, keys).assertMalformed()
    }

    @Test
    fun `a malformed header is refused and one with a needed key waits`() {
        val bytes = seal().header
        listOf(
            changeBody(bytes) { it[9uL] = CborBytes(ByteArray(31)) } to "a hash of 31 bytes",
            changeBody(bytes) { it.remove(6uL) } to "no gen",
            changeBody(bytes) { it[7uL] = CborText("what") } to "a what that is text",
            changeBody(bytes) { it[5uL] = CborList(emptyList()) } to "a prev that is a list",
            changeOuter(bytes) { it.add(CborBytes(ByteArray(64))) } to "two signatures",
        ).forEach { (changed, why) -> assertIs<Read.Malformed>(entries.read(changed), why) }
        val missing = entries.read(changeBody(bytes) { it.remove(9uL) }).ok()
        entries.openWhat(missing, keys).assertMalformed()
        entries.read(changeBody(bytes) { it[8uL] = CborUInt(296u) }).assertWaits()
        entries.read(changeBody(bytes) { it[10uL] = CborUInt(1u) }).assertWaits()
        entries.read(changeBody(bytes) { it[1uL] = CborUInt(2u) }).assertWaits()
        val withOdd = changeBody(bytes) { it[11uL] = CborUInt(1u) }
        assertEquals(place, entries.read(withOdd).ok().fields.place)
    }

    @Test
    fun `in a bundle a header names the deviceAdd of its dev by its v and its dev alone`() {
        val header = seal().header
        val names = { bytes: ByteArray -> BundleNaming.of(primitives).headerNames(PublicBytes(bytes)) }
        assertEquals(HeaderNames.DeviceAdd(place.dev), names(header))
        // Malformed elsewhere, or waiting for a needed key of format 1, it names it all the same.
        assertEquals(HeaderNames.DeviceAdd(place.dev), names(changeBody(header) { it.remove(6uL) }))
        assertEquals(HeaderNames.DeviceAdd(place.dev), names(changeBody(header) { it[10uL] = CborUInt(1u) }))
        // A later format's names none: its dev is not read.
        assertEquals(HeaderNames.Later, names(changeBody(header) { it[1uL] = CborUInt(2u) }))
        // A dev that does not read names none.
        assertEquals(HeaderNames.None, names(changeBody(header) { it[3uL] = CborBytes(ByteArray(31)) }))
        assertEquals(HeaderNames.None, names(changeBody(header) { it.remove(3uL) }))
        assertEquals(HeaderNames.None, names(bytes(1, 40)))
        assertEquals(HeaderNames.None, names(changeBody(header) { it[1uL] = CborUInt(0u) }))
    }

    /** A header at [place] whose `what` holds [map] as written, and whose payload is [payload]. */
    private fun headerWith(
        map: CborMap,
        payload: ByteArray? = null,
    ): HeaderObject {
        val context = place.acct.toByteArray() + place.dev.toByteArray() + place.auth.toByteArray()
        val sealedWhat = primitives.box(keys.header, "what", context, encodeCbor(map))
        val fields = HeaderFields(
            place = place,
            what = PublicBytes(sealedWhat),
            payloadHash = payload?.let { PublicBytes(entries.payloadHash(it)) },
        )
        return entries.read(entries.write(fields, fixture.device)).ok()
    }

    @Test
    fun `a what that does not open or does not read is malformed and one with a needed key waits`() {
        val header = entries.read(seal().header).ok()
        entries.openWhat(header, fixture.keys.workingKeys(bytes(31, 32), collection, keyId)).assertMalformed()
        entries.openWhat(header, fixture.keys.workingKeys(bytes(30, 32), id(22), keyId)).assertMalformed()

        val written = what.toCbor()
        val payload = bytes(1, 296)
        fun change(change: (MutableMap<ULong, CborItem>) -> Unit) = CborMap(written.entries.toMutableMap().also(change))
        listOf(
            headerWith(change { it[4uL] = CborList(listOf(CborText("/login/password"))) }, payload) to
                "a path set and deleted",
            headerWith(written, payload = null) to "a set with no payload in the header",
            headerWith(change { it.remove(3uL) }, payload) to "a payload in the header with nothing set",
            headerWith(change { it[1uL] = CborBytes(ByteArray(15)) }, payload) to "an item of 15 bytes",
            headerWith(change { it.remove(2uL) }, payload) to "no time",
            headerWith(change { it[3uL] = CborList(emptyList()) }, payload) to "an empty set",
            headerWith(change { it[3uL] = CborList(listOf(CborUInt(1u))) }, payload) to "a path that is not text",
        ).forEach { (changed, why) -> assertIs<Read.Malformed>(entries.openWhat(changed, keys), why) }
        entries.openWhat(headerWith(change { it[6uL] = CborUInt(1u) }, payload), keys).assertWaits()
        assertEquals(what, entries.openWhat(headerWith(change { it[7uL] = CborUInt(1u) }, payload), keys).ok())
    }

    @Test
    fun `malformed comes before waiting in a what and in a payload`() {
        val written = what.toCbor()
        val payload = bytes(1, 296)
        val what = CborMap(
            written.entries.toMutableMap().also {
                it.remove(2uL)
                it[6uL] = CborUInt(1u)
            },
        )
        entries.openWhat(headerWith(what, payload), keys).assertMalformed()
        val values = this.payload.toCbor()
        val malformed = CborMap(
            values.entries.toMutableMap().also {
                it[1uL] = CborList(listOf(CborList(listOf(CborText("/login/password")))))
                it[4uL] = CborUInt(1u)
            },
        )
        assertIs<PayloadMatch.Unreadable>(matchOf(malformed))
    }

    /** Payload bytes sealed as the format seals them, around [padded]. */
    private fun payloadBytes(padded: ByteArray): ByteArray {
        val context = place.acct.toByteArray() + place.dev.toByteArray() + place.auth.toByteArray()
        return primitives.box(keys.payload, "payload", context, padded)
    }

    private fun matchOf(
        map: CborMap,
        set: List<String> = what.set,
        padded: ByteArray = pad(encodeCbor(map)),
    ): PayloadMatch {
        val bytes = payloadBytes(padded)
        val written = what.copy(set = set)
        val header = headerWith(written.toCbor(), bytes)
        return entries.openPayload(header, entries.openWhat(header, keys).ok(), keys, bytes)
    }

    @Test
    fun `a payload that does not match is refused or read as nobody's`() {
        val sealed = seal()
        val header = entries.read(sealed.header).ok()
        val opened = entries.openWhat(header, keys).ok()
        val other = seal().payload!!
        assertEquals(PayloadMatch.NotThisPayload, entries.openPayload(header, opened, keys, other), "another payload")

        val written = payload.toCbor()
        fun change(change: (MutableMap<ULong, CborItem>) -> Unit) = CborMap(written.entries.toMutableMap().also(change))
        val one = CborList(listOf(CborList(listOf(CborText("/login/password"), CborText("1")))))
        val twice = CborList(one.items + one.items + listOf(CborList(listOf(CborText("/login/uris/0"), CborText("2")))))
        listOf(
            matchOf(change { it[1uL] = one }) to "a path of set missing",
            matchOf(change { it[1uL] = twice }) to "a path named twice",
            matchOf(written, set = what.set.reversed()) to "the paths in another order",
            matchOf(written, padded = pad(encodeCbor(written)).also { it[it.lastIndex] = 1 }) to
                "padding that is not zeros",
            matchOf(written, padded = pad(encodeCbor(written)) + ByteArray(64)) to "padding of the wrong size",
            matchOf(change { it[1uL] = CborList(listOf(CborList(listOf(CborText("/login/password"))))) }) to
                "a value that is not a pair",
            matchOf(change { it[2uL] = CborList(listOf(CborList(listOf(CborBytes(ByteArray(31)), CborUInt(1u))))) }) to
                "a blob id of 31 bytes",
        ).forEach { (match, why) -> assertIs<PayloadMatch.Unreadable>(match, why) }
        assertEquals(PayloadMatch.Waits, matchOf(change { it[4uL] = CborUInt(1u) }))
        assertIs<PayloadMatch.Payload>(matchOf(change { it[3uL] = CborUInt(1u) }))
    }

    @Test
    fun `the actual byte limit applies even to a payload with the right hash`() {
        val atLimit = ByteArray(OBJECT_LIMIT)
        val over = ByteArray(OBJECT_LIMIT + 1)
        assertTrue(entries.namesPayload(headerWith(what.toCbor(), atLimit), atLimit))
        val header = headerWith(what.toCbor(), over)
        assertFalse(entries.namesPayload(header, over))
        assertEquals(PayloadMatch.NotThisPayload, entries.openPayload(header, what, keys, over))
    }

    @Test
    fun `a payload with a needed key it does not know and paths that are not its header's is malformed not waiting`() {
        val written = payload.toCbor()
        fun change(change: (MutableMap<ULong, CborItem>) -> Unit) = CborMap(written.entries.toMutableMap().also(change))
        val one = CborList(listOf(CborList(listOf(CborText("/login/password"), CborText("1")))))
        // Malformed comes before waiting: the paths are part of format 1's layout.
        assertIs<PayloadMatch.Unreadable>(
            matchOf(
                change {
                    it[1uL] = one
                    it[4uL] = CborUInt(1u)
                },
            ),
            "a path missing",
        )
        assertIs<PayloadMatch.Unreadable>(
            matchOf(change { it[4uL] = CborUInt(1u) }, set = what.set.reversed()),
            "the paths in another order",
        )
        // Its paths those of set: it waits.
        assertEquals(PayloadMatch.Waits, matchOf(change { it[4uL] = CborUInt(1u) }))
    }

    @Test
    fun `a path met again in set is skipped and the payload names it once`() {
        val twice = listOf("/login/password", "/login/uris/0", "/login/password")
        val match = matchOf(payload.toCbor(), set = twice)
        assertIs<PayloadMatch.Payload>(match)
    }
}
