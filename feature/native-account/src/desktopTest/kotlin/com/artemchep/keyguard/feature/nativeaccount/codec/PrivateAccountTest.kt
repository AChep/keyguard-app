package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.EntryOffer
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.takeEntry
import com.artemchep.keyguard.feature.nativeaccount.write.ChangeRequest
import com.artemchep.keyguard.feature.nativeaccount.write.EntryWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Finished
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedEntry
import com.artemchep.keyguard.feature.nativeaccount.write.NewAccountSecrets
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.WriteKey
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlan
import com.artemchep.keyguard.feature.nativeaccount.write.WriteValue
import com.artemchep.keyguard.feature.nativeaccount.write.newPrivateAccount
import com.artemchep.keyguard.feature.nativeaccount.write.planChange
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A whole private account's first objects, as the format has them, with the native library:
 * made by the writer, read back from their bytes, every signature checked and every seal
 * opened, and the typed values fed to the rules. Then what each check must refuse.
 */
class PrivateAccountTest {
    private val crypto = NativeCryptoAdapter
    private val primitives = Primitives(crypto)
    private val statements = Statements(primitives)
    private val entries = Entries(primitives)
    private val keys = CollectionKeys(primitives)
    private val signatures = Signatures(primitives)
    private val kit = RecoveryKit(primitives)
    private val names = NameRecords(primitives)

    private fun random(size: Int = 32) = crypto.randomBytes(size)

    // The person, and the device that makes the account: what the caller draws.
    private val personSeed = random()
    private val person = crypto.personKey(primitives, personSeed)
    private val personSignKey = PublicBytes(crypto.ed25519PublicKey(personSeed))
    private val personPqSignKey = pqSignKeyOf(primitives, personSeed)
    private val personPublicKey = PersonPublicKey(personSignKey, personPqSignKey)
    private val sealingSecret = random()
    private val sealing = SealingKeys.of(primitives, sealingSecret)
    private val code = random()
    private val deviceSeed = random()
    private val device = crypto.signingKey(deviceSeed)
    private val deviceSignKey = PublicBytes(crypto.ed25519PublicKey(deviceSeed))

    // The account's first objects, by the writer.
    private val writer = StatementWriter(primitives)
    private val made = writer.newPrivateAccount(
        name = "Me",
        secrets = NewAccountSecrets(personSeed, sealingSecret, code, deviceSeed, random()),
        person = person,
        device = crypto.deviceKey(primitives, deviceSeed),
    ).done()
    private val nameRecord = made.nameRecord
    private val genesisBytes = made.genesis.bytes
    private val acct = made.account
    private val deviceAddBytes = made.deviceAdd.bytes
    private val dev = made.device
    private val recoveryBoxBytes = made.recoveryBox

    // The collection, its key, and the host's keybox for it.
    private val created = writer.create(
        statements = StatementsHeld(
            account = Account(acct, AccountType.Private),
            person = acct,
            device = dev,
            statements = listOf(made.genesis, made.deviceAdd).associate { it.statement.id to it.statement },
            keptBeside = emptyMap(),
            foundVoid = emptySet(),
        ),
        person = PersonSigner(person, personSignKey, sealing.publicKey, personPqSignKey),
        genesis = genesisBytes,
    ).done()
    private val collectionSecret = created.key.secret
    private val commit = keys.commitment(collectionSecret)
    private val createKeyId = created.key.id
    private val createBytes = created.statement.bytes
    private val collection = created.statement.statement.id
    private val held = StatementsHeld(
        account = Account(acct, AccountType.Private),
        person = acct,
        device = dev,
        statements = listOf(made.genesis, made.deviceAdd, created.statement)
            .associate { it.statement.id to it.statement },
        keptBeside = emptyMap(),
        foundVoid = emptySet(),
    )

    // An entry in the collection, and one in the person's private part: a view of that item.
    private val item = Id.of(random(16))
    private val collectionPlace = EntryPlace(acct, dev, auth = collection, prev = null, gen = createKeyId)
    private val collectionWhat =
        WhatFields(item, 1_794_816_000_000u, listOf("/login/password"), emptyList(), emptyList())
    private val entryWriter = OneEntryWriter(primitives, held, device)
    private val collectionEntry = entryWriter.write(
        ChangeRequest(
            place = WritePlace.Collection(collection),
            item = item,
            time = collectionWhat.time,
            set = listOf(FieldPath("/login/password")),
            deleted = emptyList(),
        ),
        WriteValue(FieldPath("/login/password"), "\"correct horse battery staple\""),
        WriteKey.OfCollection(collectionSecret),
    )

    private val view = ItemIds(primitives).view(collection, item)
    private val partWhat = WhatFields(view, 1_794_816_000_001u, listOf("/favorite"), emptyList(), emptyList())
    private val partEntry = entryWriter.write(
        ChangeRequest(WritePlace.PrivatePart, view, partWhat.time, listOf(FieldPath("/favorite")), emptyList()),
        WriteValue(FieldPath("/favorite"), "true"),
        WriteKey.OfPrivatePart(sealingSecret),
    )

    /** What a device of the person holds before it takes anything. */
    private val empty = Holdings(
        account = Account(acct, AccountType.Private),
        person = acct,
        device = dev,
        statements = emptyMap(),
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )

    /** The statements as the rules read them, each with what its signatures show. */
    private fun typedStatements(): List<Statement> {
        val genesis = statements.read(genesisBytes).ok()
        val deviceAdd = statements.read(deviceAddBytes).ok()
        val create = statements.read(createBytes).ok()
        return listOf(
            genesis.toStatement(signatures.checkGenesis(genesis)),
            deviceAdd.toStatement(signatures.checkStatement(deviceAdd, personPublicKey)),
            create.toStatement(signatures.checkStatement(create, personPublicKey)),
        )
    }

    @Test
    fun `the first objects are read back, and every signature checks`() {
        val genesis = statements.read(genesisBytes).ok()
        val deviceAdd = statements.read(deviceAddBytes).ok()
        val create = statements.read(createBytes).ok()
        val byPerson = StatementSignatures(person = true, device = false)
        assertEquals(byPerson, signatures.checkGenesis(genesis))
        val both = StatementSignatures(person = true, device = true)
        assertEquals(both, signatures.checkStatement(deviceAdd, personPublicKey))
        assertEquals(byPerson, signatures.checkStatement(create, personPublicKey))
        assertTrue(signatures.hasUsableKeys(genesis))
        assertTrue(signatures.hasUsableKeys(deviceAdd))
        val founding = genesis.fields.kind as GenesisFields
        assertEquals(names.read(nameRecord).ok().id, founding.name)
        assertEquals(kit.commitment(code), founding.kit)
        assertEquals(listOf(createKeyId), create.declaredKeys.map { it.id })

        listOf(collectionEntry, partEntry).forEach { entry ->
            val header = entries.read(entry.header).ok()
            assertTrue(signatures.checkEntry(header, deviceSignKey))
            assertFalse(signatures.checkEntry(header, personSignKey))
        }
        val box = kit.readBox(recoveryBoxBytes).ok()
        assertTrue(signatures.checkRecoveryBox(box, personPublicKey))
        assertFalse(signatures.checkRecoveryBox(box, PersonPublicKey(deviceSignKey, personPqSignKey)))
    }

    @Test
    fun `every seal opens for the person`() {
        val create = statements.read(createBytes).ok()
        val box = (create.fields.kind as CreateFields).keys.boxes.single()
        val opened = keys.openKeybox(acct, box, sealing) { id ->
            create.declaredKeys.firstOrNull { it.id == id }?.commit
        }
        assertEquals(listOf(createKeyId), opened.map { it.id })
        assertContentEquals(collectionSecret, opened.single().secret)

        val header = entries.read(collectionEntry.header).ok()
        assertEquals(KeyRef.OfCollection(createKeyId), header.key)
        val workingKeys = keys.workingKeys(opened.single().secret, collection, createKeyId)
        val what = entries.openWhat(header, workingKeys).ok()
        assertEquals(collectionWhat, what)
        val payload = entries.openPayload(header, what, workingKeys, collectionEntry.payload!!)
        assertIs<PayloadMatch.Payload>(payload)
        assertEquals("\"correct horse battery staple\"", payload.fields.values.single().value)

        val partHeader = entries.read(partEntry.header).ok()
        assertEquals(KeyRef.OfPrivatePart(acct), partHeader.key)
        val partKeys = keys.privatePartKeys(sealingSecret, acct, acct)
        val partWhat = entries.openWhat(partHeader, partKeys).ok()
        assertIs<PayloadMatch.Payload>(entries.openPayload(partHeader, partWhat, partKeys, partEntry.payload!!))
        partKeys.wipe()
        entries.openWhat(partHeader, partKeys).assertMalformed()

        val paper = kit.paper(code)
        val box2 = kit.readBox(recoveryBoxBytes).ok()
        val recovery = kit.recover(kit.codeOf(paper)!!, box2, statements.read(genesisBytes).ok())
        assertIs<Recovery.Recovered>(recovery)
        assertContentEquals(personSeed, recovery.secrets.signingSeed)
        assertContentEquals(sealingSecret, recovery.secrets.sealingSecret)
    }

    private fun typedEntry(
        bytes: ByteArray,
        workingKeys: WorkingKeys,
    ): EntryHeader {
        val header = entries.read(bytes).ok()
        val what = entries.openWhat(header, workingKeys).ok()
        return header.toEntryHeader(what, signatures.checkEntry(header, deviceSignKey))
    }

    @Test
    fun `the rules take the statements and the entries, and the entries win their fields`() {
        val taken = typedStatements().fold(empty) { holdings, statement ->
            val result = takeStatement(holdings, statement)
            assertEquals(StatementAnswer.Take, result.answer, "${statement::class.simpleName}")
            result.holdings
        }
        assertEquals(setOf(acct, dev, collection), DeviceAnswers.of(taken).state.counting.keys)

        val collectionKeys = keys.workingKeys(collectionSecret, collection, createKeyId)
        val collectionHeader = typedEntry(collectionEntry.header, collectionKeys)
        val partHeader = typedEntry(partEntry.header, keys.privatePartKeys(sealingSecret, acct, acct))
        val holdings = listOf(collectionHeader, partHeader).fold(taken) { holdings, header ->
            val offer = EntryOffer(header, withPayload = true, byId = false)
            val result = takeEntry(holdings, DeviceAnswers.of(holdings), offer)
            assertEquals(EntryAnswer.Take, result.answer)
            result.holdings
        }
        val fields = DeviceAnswers.of(holdings).fields.fields
        val password = FieldKey(ItemKey(collection, item), FieldPath("/login/password"))
        assertEquals(collectionHeader.id, fields.getValue(password).winner)
        assertEquals(partHeader.id, fields.getValue(FieldKey(ItemKey(acct, view), FieldPath("/favorite"))).winner)
    }

    @Test
    fun `a signature under another label, or two signatures swapped, checks nothing`() {
        val underEntryLabel = changeOuter(createBytes) { outer ->
            outer[1] = CborBytes(primitives.signPerson(person, "sig/entry", (outer[0] as CborBytes).value))
        }
        val create = statements.read(underEntryLabel).ok()
        val check = signatures.checkStatement(create, personPublicKey)
        assertFalse(check.person)

        // The device's signature and the person's are both PSign, of one size: swapped, they read,
        // and neither checks.
        val swapped = statements.read(changeOuter(deviceAddBytes) { it.add(1, it.removeAt(2)) }).ok()
        val neither = StatementSignatures(person = false, device = false)
        assertEquals(neither, signatures.checkStatement(swapped, personPublicKey))

        val genesis = typedStatements().first()
        val holdings = takeStatement(empty, genesis).holdings
        assertEquals(StatementAnswer.Refuse, takeStatement(holdings, create.toStatement(check)).answer)
    }

    @Test
    fun `a keybox opens for no other person or account, and a what under another key is no entry`() {
        val create = statements.read(createBytes).ok()
        val box = (create.fields.kind as CreateFields).keys.boxes.single()
        val commitOf = { id: Id -> create.declaredKeys.firstOrNull { it.id == id }?.commit }
        assertTrue(keys.openKeybox(collection, box, sealing, commitOf).isEmpty(), "another account")
        assertTrue(keys.openKeybox(acct, box.copy(person = dev), sealing, commitOf).isEmpty(), "another person")
        val otherKeys = SealingKeys.of(primitives, random())
        assertTrue(keys.openKeybox(acct, box, otherKeys, commitOf).isEmpty(), "another person's keys")

        val header = entries.read(collectionEntry.header).ok()
        entries.openWhat(header, keys.workingKeys(random(), collection, createKeyId)).assertMalformed()
        entries.openWhat(header, keys.privatePartKeys(sealingSecret, acct, acct)).assertMalformed()
    }

    @Test
    fun `a payload whose hash or paths do not match is refused or unreadable`() {
        val workingKeys = keys.workingKeys(collectionSecret, collection, createKeyId)
        val header = entries.read(collectionEntry.header).ok()
        val what = entries.openWhat(header, workingKeys).ok()
        assertEquals(PayloadMatch.NotThisPayload, entries.openPayload(header, what, workingKeys, random(296)))
        val flipped = collectionEntry.payload!!.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() }
        assertEquals(PayloadMatch.NotThisPayload, entries.openPayload(header, what, workingKeys, flipped))

        val otherPaths = entries.seal(
            collectionPlace,
            collectionWhat,
            PayloadFields(listOf(PayloadValue("/login/username", "\"me\"")), emptyList()),
            workingKeys,
            device,
        )
        val otherHeader = entries.read(otherPaths.header).ok()
        val otherWhat = entries.openWhat(otherHeader, workingKeys).ok()
        val match = entries.openPayload(otherHeader, otherWhat, workingKeys, otherPaths.payload!!)
        assertIs<PayloadMatch.Unreadable>(match)
    }

    @Test
    fun `a kit code with one character wrong fails its check`() {
        val paper = kit.paper(code)
        val at = paper.indexOfFirst { it != '-' } + 10
        val typo = paper.copyOf().also { it[at] = if (it[at] == 'Q') 'R' else 'Q' }
        assertNull(kit.codeOf(typo))
        assertContentEquals(code, kit.codeOf(paper))
    }

    @Test
    fun `nothing made under one label prefix checks under another`() {
        val other = Primitives(crypto, TEST_PREFIX)
        val otherStatements = Statements(other)
        val otherSignatures = Signatures(other)
        val otherEntries = Entries(other)
        val otherKeys = CollectionKeys(other)

        val genesis = otherStatements.read(genesisBytes).ok()
        assertNotEquals(acct, genesis.id)
        assertFalse(otherSignatures.checkGenesis(genesis).person)
        val deviceAdd = otherStatements.read(deviceAddBytes).ok()
        val none = StatementSignatures(person = false, device = false)
        assertEquals(none, otherSignatures.checkStatement(deviceAdd, personPublicKey))
        val create = otherStatements.read(createBytes).ok()
        assertFalse(otherSignatures.checkStatement(create, personPublicKey).person)
        assertNotEquals(createKeyId, create.declaredKeys.single().id)
        val box = (create.fields.kind as CreateFields).keys.boxes.single()
        val otherSealing = SealingKeys.of(other, sealingSecret)
        assertNotEquals(sealing.publicKey, otherSealing.publicKey)
        assertTrue(otherKeys.openKeybox(acct, box, otherSealing) { commit }.isEmpty())

        val header = otherEntries.read(collectionEntry.header).ok()
        assertFalse(otherSignatures.checkEntry(header, deviceSignKey))
        val otherWorkingKeys = otherKeys.workingKeys(collectionSecret, collection, createKeyId)
        otherEntries.openWhat(header, otherWorkingKeys).assertMalformed()
        val partHeader = otherEntries.read(partEntry.header).ok()
        assertEquals(KeyRef.OfCollection(keys.privatePartKeyId(acct)), partHeader.key)
        otherEntries.openWhat(partHeader, otherKeys.privatePartKeys(sealingSecret, acct, acct)).assertMalformed()

        val otherKit = RecoveryKit(other)
        assertNotEquals(kit.commitment(code), otherKit.commitment(code))
        assertNull(otherKit.codeOf(kit.paper(code)))
        val recoveryBox = otherKit.readBox(recoveryBoxBytes).ok()
        assertFalse(otherSignatures.checkRecoveryBox(recoveryBox, personPublicKey))
        assertIs<Recovery.Refused>(otherKit.recover(code, recoveryBox, statements.read(genesisBytes).ok()))
        assertNotEquals(names.read(nameRecord).ok().id, NameRecords(other).read(nameRecord).ok().id)
    }
}

private fun <T> Signed<T>.done(): T = assertIs<Signed.Done<T>>(this).value

/** Writes one entry with the writer, on a device that holds [held] and nothing of the item. */
private class OneEntryWriter(
    private val primitives: Primitives,
    private val held: StatementsHeld,
    private val device: SigningKey,
) {
    fun write(
        request: ChangeRequest,
        value: WriteValue,
        key: WriteKey,
    ): FinishedEntry {
        val plan = planChange(held, request, fieldsOf = { emptyMap() }, lastWritten = { null })
        val change = assertIs<WritePlan.Planned>(plan).change
        val finished = EntryWriter(primitives).finish(change, listOf(value), key, device)
        return assertIs<Finished.Written>(finished).entries.single()
    }
}
