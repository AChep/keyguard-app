package com.artemchep.keyguard.feature.nativeaccount.codec

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * An object of a later format waits; an even key the build does not know makes it wait; an odd
 * one is ignored and stays in the bytes; malformed comes before waiting; and nothing above the
 * size limit waits, whatever its `v`. What `StatementsTest`, `EntriesTest`, `RecoveryKitTest`
 * and `SmallLayoutsTest` already had of this is not repeated here.
 */
class WaitingObjectsTest {
    private val fixture = CodecFixture()
    private val statements = fixture.statements
    private val entries = fixture.entries
    private val kit = RecoveryKit(fixture.primitives)
    private val records = NameRecords(fixture.primitives)

    private val settings = statements.write(
        StatementFields(StatementCommon(id(1), id(1), 2u, listOf(id(2))), SettingsFields(1u)),
        fixture.person,
    )
    private val grant = statements.write(
        StatementFields(
            StatementCommon(id(1), id(1), 3u, emptyList()),
            GrantFields(
                collection = id(3),
                person = id(4),
                level = com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel.View,
                keys = KeysFields(
                    after = listOf(id(5)),
                    new = listOf(KeyRecord(id(3), publicBytes(1, 32), listOf(id(6)))),
                    boxes = listOf(KeyboxFields(id(4), listOf(id(7)), publicBytes(2, 1_648))),
                ),
            ),
        ),
        fixture.person,
    )
    private val cut = statements.write(
        StatementFields(
            StatementCommon(id(1), id(1), 4u, emptyList()),
            DeviceCutFields(device = id(8), cuts = listOf(CutOff(dev = id(8), auth = id(3), entries = listOf(id(9))))),
        ),
        fixture.person,
    )
    private val header = entries.seal(
        EntryPlace(acct = id(1), dev = id(2), auth = id(3), prev = null, gen = id(4)),
        WhatFields(item = itemId(1), time = 1u, set = emptyList(), deleted = listOf("/name"), replaces = emptyList()),
        null,
        fixture.keys.workingKeys(bytes(30, 32), id(3), id(4)),
        fixture.device,
    ).header
    private val box = kit.writeBox(
        id(1),
        id(1),
        bytes(7, 32),
        PersonSecrets(fixture.personSeed.copyOf(), fixture.sealingSecret.copyOf()),
        fixture.person,
    )
    private val name = records.write(NameRecordFields(publicBytes(1, 16), "Name"))

    /** [bytes] with the map at [at] in its body changed by [change]. */
    private fun at(
        bytes: ByteArray,
        at: List<Int>,
        change: (MutableMap<ULong, CborItem>) -> Unit,
    ): ByteArray = changeBody(bytes) { body -> body.putAll((changeAt(CborMap(body), at, change) as CborMap).entries) }

    @Test
    fun `malformed comes before waiting in every map of a statement`() {
        // A field of the wrong type beside an even key no build knows: refused, not kept to wait.
        listOf(
            at(settings, emptyList()) {
                it[14uL] = CborText("one")
                it[98uL] = CborUInt(1u)
            } to "the body",
            at(grant, listOf(19)) {
                it[1uL] = CborText("after")
                it[98uL] = CborUInt(1u)
            } to "the keys part",
            at(grant, listOf(19, 2, 0)) {
                it[2uL] = CborText("commit")
                it[98uL] = CborUInt(1u)
            } to "a key's record",
            at(grant, listOf(19, 3, 0)) {
                it[3uL] = CborText("sealed")
                it[98uL] = CborUInt(1u)
            } to "a keybox",
            at(cut, listOf(18, 0)) {
                it.remove(2uL)
                it[8uL] = CborUInt(1u)
            } to "a cut-off",
            // The malformation in one map, the even key in another.
            at(at(grant, listOf(19, 3, 0)) { it[98uL] = CborUInt(1u) }, emptyList()) { it[21uL] = CborUInt(9u) } to
                "a level that is not one beside a box with a needed key",
        ).forEach { (bytes, why) -> assertIs<Read.Malformed>(statements.read(bytes), why) }
        // An odd key in each of those maps is ignored and stays in the bytes.
        listOf(emptyList(), listOf(19), listOf(19, 2, 0), listOf(19, 3, 0)).forEach { path ->
            val bytes = at(grant, path) { it[99uL] = CborUInt(1u) }
            assertBytes(bytes, statements.read(bytes).ok().toByteArray())
        }
        val odd = at(cut, listOf(18, 0)) { it[7uL] = CborUInt(1u) }
        assertBytes(odd, statements.read(odd).ok().toByteArray())
    }

    @Test
    fun `a kind or a type that format 1 does not have is malformed in format 1 and waits in a later one`() {
        statements.read(changeBody(settings) { it[2uL] = CborUInt(16u) }).assertMalformed()
        statements.read(changeBody(settings) { it[2uL] = CborUInt(15u) }).assertMalformed()
        statements.read(
            changeBody(settings) {
                it[1uL] = CborUInt(2u)
                it[2uL] = CborUInt(16u)
            },
        ).assertWaits()
    }

    @Test
    fun `a header - malformed before waiting an odd key kept nothing too large waits`() {
        entries.read(
            changeBody(header) {
                it.remove(6uL)
                it[10uL] = CborUInt(1u)
            },
        ).assertMalformed()
        val odd = changeBody(header) { it[11uL] = CborUInt(1u) }
        assertBytes(odd, entries.read(odd).ok().toByteArray())
        entries.read(
            changeBody(header) {
                it[1uL] = CborUInt(2u)
                it[97uL] = CborBytes(ByteArray(OBJECT_LIMIT))
            },
        ).assertMalformed()
        assertEquals(entries.read(header).ok().id, entries.idOf(header))
        assertEquals(statements.read(settings).ok().id, statements.idOf(settings))
    }

    @Test
    fun `a recovery box - malformed before waiting an odd key kept nothing too large waits`() {
        kit.readBox(
            changeBody(box) {
                it.remove(4uL)
                it[6uL] = CborUInt(1u)
            },
        ).assertMalformed()
        val odd = changeBody(box) { it[5uL] = CborUInt(1u) }
        assertBytes(odd, kit.readBox(odd).ok().toByteArray())
        kit.readBox(
            changeBody(box) {
                it[1uL] = CborUInt(2u)
                it[97uL] = CborBytes(ByteArray(OBJECT_LIMIT))
            },
        ).assertMalformed()
    }

    @Test
    fun `a name record - malformed before waiting an odd key kept nothing too large waits`() {
        val map = item(name) as CborMap
        records.read(encodeCbor(CborMap(map.entries + (1uL to CborBytes(ByteArray(15))) + (4uL to CborUInt(1u)))))
            .assertMalformed()
        val odd = encodeCbor(CborMap(map.entries + (3uL to CborUInt(1u))))
        assertBytes(odd, records.read(odd).ok().toByteArray())
        records.read(encodeCbor(CborMap(map.entries + (4uL to CborBytes(ByteArray(OBJECT_LIMIT)))))).assertMalformed()
    }
}
