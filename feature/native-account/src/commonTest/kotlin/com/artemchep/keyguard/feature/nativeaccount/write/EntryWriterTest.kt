package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadMatch
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.WhatFields
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.id
import com.artemchep.keyguard.feature.nativeaccount.codec.itemId
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.codec.sealedPayloadSize
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Finishing a planned change into entries: sealed, signed, and split at the format's limits. */
class EntryWriterTest {
    private val fixture = CodecFixture()
    private val writer = EntryWriter(fixture.primitives)
    private val secret = bytes(9, 32)
    private val collection = id(5)
    private val keyId = fixture.keys.keyId(null, fixture.keys.commitment(secret), emptyList())
    private val working get() = fixture.keys.workingKeys(secret, collection, keyId)

    private fun change(
        paths: List<PlannedPath>,
        prev: Id? = null,
        item: Id = itemId(3),
        signKey: PublicBytes? = fixture.deviceSignKey,
    ) = PlannedChange(
        account = id(1),
        device = id(2),
        deviceSignKey = signKey,
        auth = collection,
        collection = collection,
        key = KeyRef.OfCollection(keyId),
        keyAfter = emptySet(),
        prev = prev,
        item = item,
        time = 5uL,
        paths = paths,
    )

    private fun set(
        path: String,
        names: List<Id> = emptyList(),
    ) = PlannedPath(FieldPath(path), deletes = false, names = names)

    private fun value(
        path: String,
        length: Int,
    ) = WriteValue(FieldPath(path), "\"" + "x".repeat(length - 2) + "\"")

    private fun finish(
        change: PlannedChange,
        values: List<WriteValue>,
        key: WriteKey = WriteKey.OfCollection(secret),
    ): Finished = writer.finish(change, values, key, fixture.device)

    private fun Finished.written(): List<FinishedEntry> = assertIs<Finished.Written>(this).entries

    private fun what(entry: FinishedEntry): WhatFields =
        fixture.entries.openWhat(fixture.entries.read(entry.header).ok(), working).ok()

    private fun payload(entry: FinishedEntry): PayloadFields {
        val header = fixture.entries.read(entry.header).ok()
        val match = fixture.entries.openPayload(header, what(entry), working, entry.payload!!)
        return assertIs<PayloadMatch.Payload>(match).fields
    }

    @Test
    fun `a change is sealed signed and read back with its values in the order of set`() {
        val prev = id(8)
        val names = listOf(id(10), id(9))
        val paths = listOf(
            PlannedPath(FieldPath("/login/totp"), deletes = true, names = emptyList()),
            set("/name", names),
            set("/notes"),
        )
        val entry = finish(change(paths, prev), listOf(value("/notes", 4), value("/name", 3))).written().single()
        val header = fixture.entries.read(entry.header).ok()
        assertTrue(fixture.signatures.checkEntry(header, fixture.deviceSignKey))
        assertEquals(id(2), entry.typed.device)
        assertTrue(entry.typed.signed)
        assertEquals(header.id, entry.typed.id)
        assertEquals(prev, entry.typed.prev)
        val what = what(entry)
        assertEquals(listOf("/name", "/notes"), what.set)
        assertEquals(listOf("/login/totp"), what.deleted)
        assertEquals(names.sorted(), what.replaces)
        assertEquals(listOf("/name", "/notes"), payload(entry).values.map { it.path })
    }

    @Test
    fun `an entry that only deletes has no payload and no size or hash`() {
        val paths = listOf(PlannedPath(FieldPath("/notes"), deletes = true, names = listOf(id(4))))
        val entry = finish(change(paths), emptyList()).written().single()
        assertNull(entry.payload)
        assertNull(fixture.entries.read(entry.header).ok().fields.payloadHash)
        assertEquals(emptySet(), entry.typed.change.set)
        assertEquals(setOf(FieldPath("/notes")), entry.typed.change.deleted)
    }

    @Test
    fun `values that fill one payload fit one entry and one more byte splits the change by path`() {
        val small = value("/name", 3)
        val length = largestFitting(OBJECT_LIMIT) { length ->
            sealedPayloadSize(payloadOf(value("/notes", length), small)) <= OBJECT_LIMIT
        }
        val paths = listOf(set("/name"), set("/notes"))
        val full = finish(change(paths), listOf(value("/notes", length), small)).written().single()
        // The largest padded size below the limit, 229,376 bytes, and the 40 the box adds.
        assertEquals(229_416, full.payload!!.size)

        val split = finish(change(paths), listOf(value("/notes", length + 1), small)).written()
        assertEquals(listOf(listOf("/name"), listOf("/notes")), split.map { what(it).set })
        assertEquals(split[0].typed.id, split[1].typed.prev)
        assertTrue(split.all { it.payload!!.size <= OBJECT_LIMIT })
    }

    @Test
    fun `one value too large for one payload is refused`() {
        val length = largestFitting(OBJECT_LIMIT) { length ->
            sealedPayloadSize(payloadOf(value("/notes", length))) <= OBJECT_LIMIT
        }
        assertIs<Finished.Written>(finish(change(listOf(set("/notes"))), listOf(value("/notes", length))))
        val refused = finish(change(listOf(set("/notes"))), listOf(value("/notes", length + 1)))
        assertEquals(Finished.Refused(FinishRefusal.ValueTooLarge, FieldPath("/notes")), refused)
    }

    @Test
    fun `names that fill one header fit and one more writes the value again naming the first`() {
        val names = List(8_000) { name(it) }
        val values = listOf(value("/notes", 6))
        val count = largestFitting(names.size) { count ->
            finish(change(listOf(set("/notes", names.take(count)))), values).written().size == 1
        }
        val full = finish(change(listOf(set("/notes", names.take(count)))), values).written().single()
        assertTrue(full.header.size <= OBJECT_LIMIT)
        assertTrue(full.header.size > OBJECT_LIMIT - 34, "one more name, 34 bytes, would fit")

        val split = finish(change(listOf(set("/notes", names.take(count + 1)))), values).written()
        assertEquals(2, split.size)
        assertEquals(names.take(count).toSet(), split[0].typed.change.replaces)
        assertEquals(setOf(split[0].typed.id, names[count]), split[1].typed.change.replaces)
        assertEquals(split[0].typed.id, split[1].typed.prev)
        assertEquals(payload(split[0]).values, payload(split[1]).values)
        assertTrue(split.all { it.header.size <= OBJECT_LIMIT })
    }

    @Test
    fun `the winner is named by the first of the entries that split a path's names`() {
        val names = List(12_000) { name(20_000 + it) }
        val split = finish(change(listOf(set("/notes", names))), listOf(value("/notes", 6))).written()
        assertTrue(split.size >= 2)
        assertTrue(names.first() in split.first().typed.change.replaces)
        val named = split.flatMap { it.typed.change.replaces }.toSet() - split.map { it.typed.id }.toSet()
        assertEquals(names.toSet(), named)
        split.zipWithNext { before, after -> assertTrue(before.typed.id in after.typed.change.replaces) }
    }

    @Test
    fun `two paths whose names do not fit one header go into two entries`() {
        val first = List(4_500) { name(40_000 + it) }
        val second = List(4_500) { name(50_000 + it) }
        val paths = listOf(set("/name", first), set("/notes", second))
        val split = finish(change(paths), listOf(value("/name", 3), value("/notes", 3))).written()
        assertEquals(listOf(listOf("/name"), listOf("/notes")), split.map { what(it).set })
        assertEquals(first.toSet(), split[0].typed.change.replaces)
        assertEquals(second.toSet(), split[1].typed.change.replaces)
    }

    @Test
    fun `what does not match the plan is refused`() {
        val paths = listOf(set("/notes"))
        assertEquals(Finished.Refused(FinishRefusal.ValuesDoNotMatch), finish(change(paths), emptyList()))
        val other = listOf(value("/name", 3))
        assertEquals(Finished.Refused(FinishRefusal.ValuesDoNotMatch), finish(change(paths), other))
        val longItem = change(paths, item = id(3))
        assertEquals(Finished.Refused(FinishRefusal.ItemId), finish(longItem, listOf(value("/notes", 3))))
        listOf("notes", "/a//b", "/a~2").forEach { path ->
            val refused = finish(change(listOf(set(path))), listOf(value(path, 3)))
            assertEquals(Finished.Refused(FinishRefusal.NotAPath, FieldPath(path)), refused)
        }
        val wrongSecret = WriteKey.OfCollection(bytes(10, 32))
        val refused = finish(change(paths), listOf(value("/notes", 3)), wrongSecret)
        assertEquals(Finished.Refused(FinishRefusal.KeyDoesNotMatch), refused)
        val privateKey = WriteKey.OfPrivatePart(fixture.sealingSecret)
        val mixed = finish(change(paths), listOf(value("/notes", 3)), privateKey)
        assertEquals(Finished.Refused(FinishRefusal.KeyDoesNotMatch), mixed)
    }

    @Test
    fun `a header the plan's device would not count is refused`() {
        val paths = listOf(set("/notes"))
        val values = listOf(value("/notes", 3))
        val another = PublicBytes(fixture.crypto.ed25519PublicKey(bytes(11, 32)))
        assertEquals(Finished.Refused(FinishRefusal.NotTheDevice), finish(change(paths, signKey = another), values))
        assertEquals(Finished.Refused(FinishRefusal.NotTheDevice), finish(change(paths, signKey = null), values))
        assertIs<Finished.Written>(finish(change(paths), values))
    }

    @Test
    fun `a blob whose id is not 32 bytes is refused`() {
        val path = FieldPath("/attachments/a")
        val short = WriteValue(path, "{}", listOf(BlobRef(Id.of(ByteArray(16) { 1 }), 3uL)))
        assertEquals(
            Finished.Refused(FinishRefusal.BlobId, path),
            finish(change(listOf(set(path.value))), listOf(short)),
        )
        val whole = WriteValue(path, "{}", listOf(BlobRef(Id.of(ByteArray(32) { 1 }), 3uL)))
        assertIs<Finished.Written>(finish(change(listOf(set(path.value))), listOf(whole)))
    }

    @Test
    fun `a path too large for one header that names nothing is refused`() {
        val path = "/" + "x".repeat(OBJECT_LIMIT)
        val deletion = PlannedPath(FieldPath(path), deletes = true, names = emptyList())
        assertEquals(
            Finished.Refused(FinishRefusal.PathTooLarge, FieldPath(path)),
            finish(change(listOf(deletion)), emptyList()),
        )
    }

    @Test
    fun `a private part's change is sealed under the person's derived key`() {
        val person = id(6)
        val change = change(listOf(set("/favorite")))
            .copy(auth = person, collection = person, key = KeyRef.OfPrivatePart(person))
        val value = WriteValue(FieldPath("/favorite"), "true")
        val entry = finish(change, listOf(value), WriteKey.OfPrivatePart(fixture.sealingSecret))
            .written()
            .single()
        val header = fixture.entries.read(entry.header).ok()
        assertEquals(KeyRef.OfPrivatePart(person), header.key)
        val keys = fixture.keys.privatePartKeys(fixture.sealingSecret, id(1), person)
        assertEquals(listOf("/favorite"), fixture.entries.openWhat(header, keys).ok().set)
    }

    /** An entry's id, one for each [n]. */
    private fun name(n: Int): Id = Id.of(ByteArray(32) { if (it < 4) (n shr (8 * (3 - it))).toByte() else 0x5a })

    private fun payloadOf(vararg values: WriteValue) =
        PayloadFields(values.sortedBy { it.path.value }.map { PayloadValue(it.path.value, it.json) }, emptyList())
}
