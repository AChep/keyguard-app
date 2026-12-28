package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutReference
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.VaultIconChange
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatementsTest {
    private val fixture = CodecFixture()
    private val statements = fixture.statements

    private val common = StatementCommon(acct = id(1), by = id(1), n = 7u, prev = listOf(id(2), id(3)))
    private val genesisCommon = StatementCommon(acct = null, by = null, n = 1u, prev = emptyList())
    private val box = KeyboxFields(person = id(1), holds = listOf(id(44)), sealed = publicBytes(9, 1_648))
    private val keys = KeysFields(
        after = listOf(id(40)),
        new = listOf(KeyRecord(collection = id(41), commit = publicBytes(10, 32), after = listOf(id(42)))),
        boxes = listOf(box),
    )
    private val cuts = listOf(CutOff(dev = id(50), auth = id(51), entries = listOf(id(52))))

    /** What the signatures show of a statement whose `by` is the account, its host, signed with its key. */
    private val byHost = StatementSignatures(person = true, device = false)

    private val genesis = GenesisFields(
        type = AccountType.Private,
        signKey = fixture.personSignKey,
        sealKey = fixture.sealing.publicKey,
        name = id(60),
        version = 1u,
        kit = publicBytes(11, 32),
        pqSignKey = fixture.personPqSignKey,
    )

    /** One statement of every kind of format 1 but `deviceAdd`, which has its own writer. */
    private val everyKind: List<StatementFields> = listOf(
        StatementFields(genesisCommon, genesis),
        StatementFields(common, SettingsFields(version = 2u)),
        StatementFields(
            common,
            PersonAddFields(
                publicBytes(12, 32),
                publicBytes(13, 1_600),
                id(61),
                publicBytes(14, 32),
                publicBytes(15, 1_952),
            ),
        ),
        StatementFields(common, PersonRemoveFields(person = id(62), last = listOf(id(63)), cuts = cuts, keys = keys)),
        StatementFields(common, RenameFields(person = id(62), name = id(64))),
        StatementFields(
            common,
            CreateFields(
                KeysFields(emptyList(), listOf(KeyRecord(null, publicBytes(15, 32), emptyList())), listOf(box)),
            ),
        ),
        StatementFields(
            common,
            GrantFields(collection = id(65), person = id(62), level = GrantLevel.View, keys = keys),
        ),
        StatementFields(common, RevokeFields(grant = id(66), cuts = cuts, keys = keys)),
        StatementFields(common, RekeyFields(keys)),
        StatementFields(common, PurgeFields(collection = id(65), items = listOf(itemId(1), itemId(2)))),
        StatementFields(common, CollectionDeleteFields(collection = id(65))),
        StatementFields(common, DeviceRemoveFields(device = id(67), lost = true)),
        StatementFields(common, DeviceRemoveFields(device = id(67), lost = false)),
        StatementFields(common, DeviceCutFields(device = id(67), cuts = cuts)),
        StatementFields(common, CutPageFields(CutScope.Person, id(62), 0u, null, listOf(id(50)), cuts)),
        StatementFields(common, CutPageFields(CutScope.Grant, id(66), 1u, id(69), emptyList(), cuts)),
        StatementFields(common, DeviceCutFields(id(67), emptyList(), CutReference(id(68), 1u))),
        StatementFields(common, RevokeFields(id(66), emptyList(), keys, CutReference(id(69), 2u))),
    )

    private fun write(fields: StatementFields): ByteArray = statements.write(fields, fixture.person)

    private fun deviceAddFields(
        label: String? = null,
        platform: String? = null,
    ) = DeviceAddFields(fixture.deviceSignKey, fixture.sessionKey, fixture.devicePqSignKey, label, platform)

    private fun deviceAdd(): ByteArray = statements.writeDeviceAdd(
        common = common,
        fields = DeviceAddFields(fixture.deviceSignKey, fixture.sessionKey, fixture.devicePqSignKey),
        device = fixture.deviceKey,
        person = fixture.person,
    )

    @Test
    fun `every kind is read back into the fields it was written from and keeps its bytes`() {
        everyKind.forEach { fields ->
            val bytes = write(fields)
            assertEquals(bytes.size, statements.size(fields))
            val read = statements.read(bytes).ok()
            assertEquals(fields, read.fields)
            assertBytes(bytes, read.toByteArray())
            val id = fixture.primitives.hash("id/statement", bytes)
            assertEquals(read.id.toByteArray().toHexString(), id.toHexString())
        }
        val deviceAdd = statements.read(deviceAdd()).ok()
        val expected = DeviceAddFields(fixture.deviceSignKey, fixture.sessionKey, fixture.devicePqSignKey)
        assertEquals(expected, deviceAdd.fields.kind)
        assertTrue(deviceAdd.deviceSignature != null)
    }

    /**
     * The reader of statements keeps no array of the caller's: the input overwritten after the
     * read changes nothing the statement shows or exports, and its signatures still verify.
     */
    @Test
    fun `a statement read keeps no array of the caller's`() {
        (everyKind.map(::write) + deviceAdd()).forEach { bytes ->
            val original = bytes.copyOf()
            val expected = statements.read(original.copyOf()).ok()
            val read = statements.read(bytes).ok()
            overwrite(bytes)
            val where = "${read.fields.kind::class.simpleName}"
            assertContentEquals(original, read.toByteArray(), where)
            assertEquals(statements.idOf(original), read.id, where)
            assertContentEquals(expected.body, read.body, where)
            assertEquals(expected.fields, read.fields, where)
            assertEquals(expected.signature, read.signature, where)
            assertEquals(expected.deviceSignature, read.deviceSignature, where)
            assertEquals(checks(expected), checks(read), where)
            read.toByteArray().fill(0)
            assertContentEquals(original, read.toByteArray(), where)
        }
    }

    /** What the signatures of [read] show: a `genesis` under its own key, any other under the fixture's person. */
    private fun checks(read: StatementObject): StatementSignatures = if (read.fields.kind is GenesisFields) {
        fixture.signatures.checkGenesis(read)
    } else {
        fixture.signatures.checkStatement(read, fixture.personPublicKey)
    }

    @Test
    fun `the typed value carries the signers that the checks found and nothing before`() {
        val read = statements.read(deviceAdd()).ok()
        val unchecked = read.toStatement(null)
        assertIs<DeviceAdd>(unchecked)
        assertFalse(unchecked.personSigned)
        assertFalse(unchecked.deviceSigned)

        val checked = read.toStatement(fixture.signatures.checkStatement(read, fixture.personPublicKey)) as DeviceAdd
        assertEquals(id(1), checked.by)
        assertTrue(checked.personSigned)
        assertEquals(read.id, checked.id)
        assertTrue(checked.deviceSigned)
        assertEquals(7uL, checked.base.n)
        assertEquals(setOf(id(2), id(3)), checked.base.prev)
    }

    @Test
    fun `a deviceAdd carries its label and platform as written and one written without them neither`() {
        listOf(
            deviceAddFields("Ann's phone", "android"),
            // The largest of each: 256 and 32 bytes as UTF-8.
            deviceAddFields("é".repeat(128), "x".repeat(32)),
            deviceAddFields(label = "Ann's phone"),
        ).forEach { fields ->
            val bytes = statements.writeDeviceAdd(common, fields, fixture.deviceKey, fixture.person)
            assertEquals(bytes.size, statements.deviceAddSize(common, fields))
            val read = statements.read(bytes).ok()
            assertEquals(fields, read.fields.kind)
            assertBytes(bytes, statements.writeDeviceAdd(read.fields.common, fields, fixture.deviceKey, fixture.person))
            val statement = assertIs<DeviceAdd>(read.toStatement(null))
            assertEquals(fields.label, statement.label)
            assertEquals(fields.platform, statement.platform)
        }
        val old = assertIs<DeviceAdd>(statements.read(deviceAdd()).ok().toStatement(null))
        assertNull(old.label)
        assertNull(old.platform)
    }

    @Test
    fun `a label or a platform it cannot use reads as absent and the deviceAdd is not malformed for it`() {
        val fields = deviceAddFields("Ann's phone", "android")
        val bytes = statements.writeDeviceAdd(common, fields, fixture.deviceKey, fixture.person)
        listOf(
            changeBody(bytes) { it[27uL] = CborBytes(byteArrayOf(1)) } to fields.copy(label = null),
            changeBody(bytes) { it[27uL] = CborText("é".repeat(129)) } to fields.copy(label = null),
            changeBody(bytes) { it[29uL] = CborUInt(1u) } to fields.copy(platform = null),
            changeBody(bytes) { it[29uL] = CborText("x".repeat(33)) } to fields.copy(platform = null),
        ).forEach { (changed, expected) ->
            val read = statements.read(changed).ok()
            assertEquals(expected, read.fields.kind)
            assertBytes(changed, read.toByteArray())
        }
    }

    @Test
    fun `a genesis is its own person`() {
        val read = statements.read(write(everyKind.first())).ok()
        val statement = read.toStatement(fixture.signatures.checkGenesis(read))
        assertIs<Genesis>(statement)
        assertEquals(read.id, statement.by)
        assertTrue(statement.personSigned)
        assertEquals(AccountType.Private, statement.type)
    }

    @Test
    fun `a create declares the key of its first record for itself and reads only the host's box for it`() {
        val first = KeyRecord(collection = id(70), commit = publicBytes(20, 32), after = listOf(id(71)))
        val second = KeyRecord(collection = null, commit = publicBytes(21, 32), after = emptyList())
        val fields = StatementFields(
            common,
            CreateFields(
                KeysFields(
                    after = listOf(id(72)),
                    new = listOf(first, second),
                    boxes = listOf(
                        KeyboxFields(id(5), listOf(id(99)), publicBytes(1, 1_648)),
                        KeyboxFields(id(1), listOf(id(98)), publicBytes(2, 1_648)),
                    ),
                ),
            ),
        )
        val read = statements.read(write(fields)).ok()
        val key = fixture.keys.keyId(null, first.commit, listOf(id(71), id(72)))
        assertEquals(listOf(DeclaredKey(key, read.id, first.commit, setOf(id(71), id(72)))), read.declaredKeys)
        val create = read.toStatement(byHost) as Create
        assertEquals(listOf(KeyDeclaration(read.id, key, setOf(id(71), id(72)))), create.keys.declarations)
        assertEquals(emptyList(), create.keys.boxes, "neither box names the key")

        val withBox = fields.copy(
            kind = CreateFields(
                (fields.kind as CreateFields).keys.copy(
                    boxes = listOf(
                        KeyboxFields(id(5), listOf(key), publicBytes(1, 1_648)),
                        KeyboxFields(id(1), listOf(id(98), key), publicBytes(2, 1_680)),
                        KeyboxFields(id(1), listOf(key), publicBytes(3, 1_648)),
                    ),
                ),
            ),
        )
        val boxes = (statements.read(write(withBox)).ok().toStatement(byHost) as Create).keys.boxes
        assertEquals(listOf(Keybox(id(1), setOf(key))), boxes)
    }

    @Test
    fun `only a statement whose signature by the host's key checked declares keys - none before`() {
        val grant = everyKind[6]
        val read = statements.read(write(grant)).ok()
        val declared = (read.toStatement(byHost) as Grant).keys
        assertEquals(1, declared.declarations.size)
        val none = StatementSignatures(person = false, device = false)
        assertEquals(KeysPart.Empty, (read.toStatement(null) as Grant).keys, "not checked")
        assertEquals(KeysPart.Empty, (read.toStatement(none) as Grant).keys, "a signature that fails")
        // A statement whose `by` is not the account: checked under that person's key, it declares nothing.
        val byGuest = grant.copy(common = common.copy(by = id(9)))
        val guests = statements.read(write(byGuest)).ok()
        assertEquals(KeysPart.Empty, (guests.toStatement(byHost) as Grant).keys)
        // A private account's `create` by its host declares its key.
        val create = statements.read(write(everyKind[5])).ok()
        assertEquals(1, (create.toStatement(byHost) as Create).keys.declarations.size)
    }

    @Test
    fun `what opens a box gets the one the rules read as written and only from the host`() {
        val first = KeyboxFields(id(62), listOf(id(81), id(80)), publicBytes(1, 1_680))
        val second = KeyboxFields(id(62), listOf(id(82)), publicBytes(2, 1_648))
        val grant = GrantFields(id(65), id(62), GrantLevel.Edit, keys.copy(boxes = listOf(first, second)))
        val read = statements.read(write(StatementFields(common, grant))).ok()
        val box = assertNotNull(read.keyboxOf(id(62), byHost))
        // The first of the two, its holds in their order, which its seal is made over.
        assertEquals(first, box.fields)
        assertEquals(setOf(id(81), id(80)), box.keys)
        assertEquals(listOf(Keybox(id(62), box.keys)), (read.toStatement(byHost) as Grant).keys.boxes)
        assertNull(read.keyboxOf(id(63), byHost), "no box for that person")
        assertNull(read.keyboxOf(id(62), null), "not checked")
        assertNull(read.keyboxOf(id(62), StatementSignatures(person = false, device = false)), "a signature that fails")
        val byGuest = statements.read(write(StatementFields(common.copy(by = id(9)), grant))).ok()
        assertNull(byGuest.keyboxOf(id(62), byHost), "by a guest")

        // A `create`: the host's first box that names its key, for that key alone.
        val record = KeyRecord(collection = null, commit = publicBytes(20, 32), after = emptyList())
        val createFields = CreateFields(KeysFields(emptyList(), listOf(record), emptyList()))
        val key = statements.read(write(StatementFields(common, createFields))).ok().declaredKeys.single().id
        val boxes = listOf(
            KeyboxFields(id(5), listOf(key), publicBytes(1, 1_648)),
            KeyboxFields(id(1), listOf(id(98)), publicBytes(2, 1_648)),
            KeyboxFields(id(1), listOf(id(98), key), publicBytes(3, 1_680)),
            KeyboxFields(id(1), listOf(key), publicBytes(4, 1_648)),
        )
        val withBoxes = StatementFields(common, CreateFields(createFields.keys.copy(boxes = boxes)))
        val create = statements.read(write(withBoxes)).ok()
        val hosts = assertNotNull(create.keyboxOf(id(1), byHost))
        assertEquals(boxes[2], hosts.fields)
        assertEquals(setOf(key), hosts.keys)
        assertEquals(listOf(Keybox(id(1), setOf(key))), (create.toStatement(byHost) as Create).keys.boxes)
        assertNull(create.keyboxOf(id(5), byHost), "a box of a create to another than the host")
    }

    @Test
    fun `of two boxes for one person the first is read and two cut-offs of one chain both apply`() {
        val fields = StatementFields(
            common,
            GrantFields(
                collection = id(65),
                person = id(62),
                level = GrantLevel.Edit,
                keys = keys.copy(
                    boxes = listOf(
                        KeyboxFields(id(62), listOf(id(80)), publicBytes(1, 1_648)),
                        KeyboxFields(id(62), listOf(id(81)), publicBytes(2, 1_648)),
                    ),
                ),
            ),
        )
        val grant = statements.read(write(fields)).ok().toStatement(byHost) as Grant
        assertEquals(listOf(Keybox(id(62), setOf(id(80)))), grant.keys.boxes)
        val declared = grant.keys.declarations.single()
        assertEquals(id(41), declared.collection)
        assertEquals(setOf(id(40), id(42)), declared.after)

        val cut = StatementFields(
            common,
            DeviceCutFields(
                device = id(67),
                cuts = listOf(CutOff(id(50), id(51), listOf(id(52))), CutOff(id(50), id(51), listOf(id(53)))),
            ),
        )
        val deviceCut = statements.read(write(cut)).ok().toStatement(null) as DeviceCut
        // Two cut-offs for one chain in one statement both apply: each is kept on its own.
        assertEquals(mapOf(ChainId(id(50), id(51)) to listOf(setOf(id(52)), setOf(id(53)))), deviceCut.cuts)
    }

    @Test
    fun `an odd key the build does not know is ignored and stays in the bytes at every depth`() {
        val grant = write(everyKind[6])
        listOf(emptyList(), listOf(19), listOf(19, 2, 0), listOf(19, 3, 0)).forEach { at ->
            val bytes = changeBody(grant) { body ->
                val changed = changeAt(CborMap(body), at) { it[99uL] = CborText("later") } as CborMap
                body.putAll(changed.entries)
            }
            val read = statements.read(bytes).ok()
            assertEquals(everyKind[6], read.fields, "at $at")
            assertBytes(bytes, read.toByteArray())
        }
        val cut = changeBody(write(everyKind[13])) { body ->
            body.putAll((changeAt(CborMap(body), listOf(18, 0)) { it[7uL] = CborUInt(1u) } as CborMap).entries)
        }
        assertEquals(everyKind[13], statements.read(cut).ok().fields)
    }

    @Test
    fun `an even key the build does not know makes the statement wait at every depth`() {
        val grant = write(everyKind[6])
        listOf(emptyList(), listOf(19), listOf(19, 2, 0), listOf(19, 3, 0)).forEach { at ->
            val bytes = changeBody(grant) { body ->
                body.putAll((changeAt(CborMap(body), at) { it[98uL] = CborText("needed") } as CborMap).entries)
            }
            statements.read(bytes).assertWaits()
        }
        val cut = changeBody(write(everyKind[13])) { body ->
            body.putAll((changeAt(CborMap(body), listOf(18, 0)) { it[8uL] = CborUInt(1u) } as CborMap).entries)
        }
        statements.read(cut).assertWaits()
    }

    @Test
    fun `optional icon decisions never invalidate settings and writers require a full record id`() {
        val settings = write(everyKind[1])
        val short = ByteArray(16)
        assertFailsWith<IllegalArgumentException> { SettingsFields(1uL, VaultIconChange(Id.of(short))) }
        for (invalid in listOf(CborBytes(short), CborText("invalid"))) {
            val bytes = changeBody(settings) { it[31uL] = invalid }
            val read = statements.read(bytes).ok()
            assertEquals(everyKind[1], read.fields)
            assertContentEquals(bytes, read.toByteArray())
        }
        for (reference in listOf(id(1).toByteArray(), byteArrayOf())) {
            val bytes = changeBody(settings) { it[31uL] = CborBytes(reference) }
            val read = statements.read(bytes).ok()
            val change = assertIs<SettingsFields>(read.fields.kind)
            assertEquals((everyKind[1].kind as SettingsFields).version, change.version)
            assertEquals(id(1).takeIf { reference.isNotEmpty() }, assertNotNull(change.icon).record)
            assertContentEquals(bytes, read.toByteArray())
        }
    }

    @Test
    fun `a key of another kind is a key the build does not know there`() {
        val settings = write(everyKind[1])
        statements.read(changeBody(settings) { it[20uL] = id(1).cbor() }).assertWaits()
        assertEquals(everyKind[1], statements.read(changeBody(settings) { it[13uL] = id(1).cbor() }).ok().fields)

        val genesis = write(everyKind[0])
        statements.read(changeBody(genesis) { it[4uL] = id(1).cbor() }).assertWaits()
        statements.read(changeBody(genesis) { it[6uL] = cborIds(listOf(id(1))) }).assertWaits()
        assertEquals(everyKind[0], statements.read(changeBody(genesis) { it[3uL] = id(1).cbor() }).ok().fields)
    }

    @Test
    fun `a statement of a later format waits whatever else it holds`() {
        val bytes = write(everyKind[1])
        statements.read(changeBody(bytes) { it[1uL] = CborUInt(2u) }).assertWaits()
        val later = hex("82" + "45" + "a20102" + "0220" + "40")
        statements.read(later).assertWaits()
        statements.read(changeBody(bytes) { it[1uL] = CborUInt(0u) }).assertMalformed()
        statements.read(changeBody(bytes) { it.remove(1uL) }).assertMalformed()
    }

    @Test
    fun `no object above the limit waits whatever its format`() {
        val large = changeBody(write(everyKind[1])) {
            it[1uL] = CborUInt(2u)
            it[97uL] = CborBytes(ByteArray(OBJECT_LIMIT))
        }
        statements.read(large).assertMalformed()
    }

    @Test
    fun `a keys part that holds nothing is left out`() {
        val grant = everyKind[6]
        val bare = StatementFields(grant.common, (grant.kind as GrantFields).copy(keys = KeysFields.None))
        // Written as an empty map it would not read back: that is malformed.
        val read = statements.read(write(bare)).ok()
        assertEquals(bare, read.fields)
        assertEquals(KeysPart.Empty, (read.toStatement(null) as Grant).keys)
        assertEquals(bare, statements.read(changeBody(write(grant)) { it.remove(19uL) }).ok().fields)
    }

    @Test
    fun `a removal requires one unambiguous source of evidence and a page requires its own links`() {
        val page = CutPageFields(CutScope.Device, id(67), 0u, null, emptyList(), cuts)
        val removal = DeviceCutFields(id(67), emptyList(), CutReference(id(68), 1u))
        val root = write(StatementFields(common, removal))
        val malformed = listOf(
            changeBody(root) { it.remove(32uL) },
            changeBody(root) { it.remove(34uL) },
            write(StatementFields(common, removal.copy(cuts = cuts))),
            write(StatementFields(common, removal.copy(pages = CutReference(id(68), 0u)))),
            write(StatementFields(common, page.copy(index = 1u))),
            write(StatementFields(common, page.copy(previous = id(68)))),
            write(StatementFields(common, page.copy(last = listOf(id(50))))),
            write(StatementFields(common, page.copy(cuts = emptyList()))),
        )
        malformed.forEach { assertIs<Read.Malformed>(statements.read(it)) }
    }

    @Test
    fun `a malformed statement is refused`() {
        val genesis = write(everyKind[0])
        val settings = write(everyKind[1])
        val create = write(everyKind[5])
        val grant = write(everyKind[6])
        val removal = write(everyKind[11])
        listOf(
            changeBody(settings) { it[2uL] = CborUInt(15u) } to "the reserved kind checkpoint",
            changeBody(settings) { it[2uL] = CborUInt(0u) } to "kind 0",
            changeBody(settings) { it.remove(2uL) } to "no kind",
            changeBody(settings) { it[2uL] = CborText("settings") } to "a kind that is not an integer",
            changeBody(genesis) { it[11uL] = CborText("key") } to "a signKey that is text",
            changeBody(genesis) { it[11uL] = CborBytes(ByteArray(31)) } to "a signKey of 31 bytes",
            changeBody(genesis) { it[12uL] = CborBytes(ByteArray(1_599)) } to "a sealKey of 1,599 bytes",
            changeBody(genesis) { it[10uL] = CborUInt(3u) } to "a type that is not one",
            changeBody(genesis) { it[5uL] = CborUInt(2u) } to "a genesis whose n is not 1",
            changeBody(genesis) { it.remove(15uL) } to "a genesis without kit",
            changeBody(settings) { it.remove(5uL) } to "no n",
            changeBody(settings) { it.remove(3uL) } to "no acct",
            changeBody(settings) { it.remove(4uL) } to "no by",
            changeBody(settings) { it[3uL] = CborBytes(ByteArray(16)) } to "an acct of 16 bytes",
            changeBody(settings) { it[6uL] = CborList(emptyList()) } to "an empty prev",
            changeBody(settings) { it[6uL] = CborBytes(ByteArray(32)) } to "a prev that is not a list",
            changeBody(create) { it[19uL] = CborMap(emptyMap()) } to "a keys part that is present and empty",
            changeBody(grant) { it[21uL] = CborUInt(3u) } to "a level that is not one",
            changeBody(grant) { body ->
                val keys = changeAt(CborMap(body), listOf(19)) { it[1uL] = CborList(emptyList()) } as CborMap
                body.putAll(keys.entries)
            } to "an empty after",
            changeBody(grant) { body ->
                body.putAll((changeAt(CborMap(body), listOf(19, 2, 0)) { it.remove(1uL) } as CborMap).entries)
            } to "a record of a grant without its collection",
            changeBody(grant) { body ->
                val keys = changeAt(CborMap(body), listOf(19, 3, 0)) { it[3uL] = CborText("sealed") } as CborMap
                body.putAll(keys.entries)
            } to "a box whose sealed is text",
            changeBody(removal) { it[25uL] = CborBool(false) } to "lost written false",
            changeBody(write(everyKind[13])) { body ->
                body.putAll((changeAt(CborMap(body), listOf(18, 0)) { it.remove(2uL) } as CborMap).entries)
            } to "a cut-off without auth",
            changeOuter(settings) { it.add(CborBytes(ByteArray(64))) } to "two signatures on a settings",
            changeOuter(deviceAdd()) { it.removeAt(1) } to "one signature on a deviceAdd",
            changeBody(deviceAdd()) { it.remove(30uL) } to "a deviceAdd without pqSignKey",
            changeBody(deviceAdd()) { it[30uL] = CborBytes(ByteArray(1_951)) } to "a device's pqSignKey of 1,951 bytes",
            changeOuter(deviceAdd()) { it[1] = CborBytes(ByteArray(64)) } to "a deviceSig of Ed25519 alone",
            changeOuter(settings) { it[1] = CborBytes(ByteArray(63)) } to "a signature of 63 bytes",
            changeOuter(settings) { it[0] = CborText("body") } to "a body that is text",
            encodeCbor(CborMap(mapOf(1uL to CborUInt(1u)))) to "a map, not a list",
            encodeCbor(CborList(listOf(CborBytes(encodeCbor(CborUInt(1u))), CborBytes(ByteArray(64))))) to
                "a body that is not a map",
            settings + byteArrayOf(0) to "bytes after the statement",
            changeBody(settings) { it[97uL] = CborBytes(ByteArray(OBJECT_LIMIT)) } to "more than 262,144 bytes",
        ).forEach { (bytes, why) -> assertIs<Read.Malformed>(statements.read(bytes), why) }
    }

    @Test
    fun `a value met again in a list is skipped not refused`() {
        val bytes = changeBody(write(everyKind[1])) { it[6uL] = cborIds(listOf(id(2), id(3), id(2))) }
        val statement = statements.read(bytes).ok()
        assertEquals(listOf(id(2), id(3), id(2)), statement.fields.common.prev)
        assertEquals(setOf(id(2), id(3)), statement.toStatement(null).base.prev)
    }

    @Test
    fun `a statement's signatures are checked under its keys and labels only`() {
        val signatures = fixture.signatures
        val genesis = statements.read(write(everyKind[0])).ok()
        assertEquals(StatementSignatures(person = true, device = false), signatures.checkGenesis(genesis))
        val none = StatementSignatures(person = false, device = false)
        assertEquals(none, signatures.checkStatement(genesis, fixture.personPublicKey))

        val settings = statements.read(write(everyKind[1])).ok()
        assertTrue(signatures.checkStatement(settings, fixture.personPublicKey).person)
        val deviceKey = PersonPublicKey(fixture.deviceSignKey, fixture.personPqSignKey)
        assertFalse(signatures.checkStatement(settings, deviceKey).person)
        assertFalse(signatures.checkGenesis(settings).person)

        val underEntryLabel = changeOuter(write(everyKind[1])) { outer ->
            val body = (outer[0] as CborBytes).value
            outer[1] = CborBytes(fixture.primitives.signPerson(fixture.person, "sig/entry", body))
        }
        assertFalse(signatures.checkStatement(statements.read(underEntryLabel).ok(), fixture.personPublicKey).person)

        val deviceAdd = statements.read(deviceAdd()).ok()
        val both = StatementSignatures(person = true, device = true)
        assertEquals(both, signatures.checkStatement(deviceAdd, fixture.personPublicKey))
        // Both are PSign, of one size: swapped, they read, and neither checks.
        val swapped = statements.read(changeOuter(deviceAdd()) { it.add(1, it.removeAt(2)) }).ok()
        assertEquals(none, signatures.checkStatement(swapped, fixture.personPublicKey))
        // The device signs with both of its own keys: an ML-DSA-65 half by another key does not
        // check, even where the person signed over it.
        val body = deviceAdd.body
        val halves = personSigningKey(fixture.primitives, fixture.personSeed, fixture.device)
        val deviceSig = fixture.primitives.signPerson(halves, "sig/device-add", body)
        val ed25519 = checkNotNull(deviceAdd.deviceSignature).toByteArray().copyOf(64)
        assertContentEquals(ed25519, deviceSig.copyOf(64))
        val personSig = fixture.primitives.signPerson(fixture.person, "sig/device-add-person", body + deviceSig)
        val mixed = encodeCbor(CborList(listOf(CborBytes(body), CborBytes(deviceSig), CborBytes(personSig))))
        assertEquals(
            StatementSignatures(person = true, device = false),
            signatures.checkStatement(statements.read(mixed).ok(), fixture.personPublicKey),
        )
    }

    @Test
    fun `a genesis a personAdd and a deviceAdd have the sizes the format quotes`() {
        // As in `sizes.py`, `n` of 7 and one id in `prev`, but in a genesis.
        val common = StatementCommon(id(1), id(2), 7uL, listOf(id(3)))
        val genesis = GenesisFields(
            type = AccountType.Shareable,
            signKey = publicBytes(4, 32),
            sealKey = publicBytes(5, 1_600),
            name = id(6),
            version = 1u,
            kit = publicBytes(7, 32),
            pqSignKey = publicBytes(8, 1_952),
        )
        assertEquals(7_057, statements.size(StatementFields(genesisCommon, genesis)))
        val personAdd = PersonAddFields(
            signKey = publicBytes(4, 32),
            sealKey = publicBytes(5, 1_600),
            name = id(6),
            kit = publicBytes(7, 32),
            pqSignKey = publicBytes(8, 1_952),
        )
        assertEquals(7_159, statements.size(StatementFields(common, personAdd)))
        // The largest label and platform: 256 and 32 bytes as UTF-8.
        val largest = DeviceAddFields(
            signKey = publicBytes(4, 32),
            sessionKey = publicBytes(5, 1_600),
            pqSignKey = publicBytes(8, 1_952),
            label = "é".repeat(128),
            platform = "x".repeat(32),
        )
        assertEquals(10_763, statements.deviceAddSize(common, largest))
        assertEquals(10_466, statements.deviceAddSize(common, largest.copy(label = null, platform = null)))
    }

    @Test
    fun `public keys that are not usable are found`() {
        val signatures = fixture.signatures
        assertTrue(signatures.hasUsableKeys(statements.read(write(everyKind[0])).ok()))
        assertTrue(signatures.hasUsableKeys(statements.read(deviceAdd()).ok()))
        assertTrue(signatures.hasUsableKeys(statements.read(write(everyKind[1])).ok()))
        val zeroSignKey = changeBody(write(everyKind[0])) { it[11uL] = CborBytes(ByteArray(32)) }
        assertFalse(signatures.hasUsableKeys(statements.read(zeroSignKey).ok()))
        val zeroX25519 = changeBody(deviceAdd()) {
            it[26uL] = CborBytes(ByteArray(32) + fixture.sessionKey.toByteArray().copyOfRange(32, 1_600))
        }
        assertFalse(signatures.hasUsableKeys(statements.read(zeroX25519).ok()))
    }
}
