package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.CreateFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceRemoveFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PurgeFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Recovery
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.itemId
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.codec.personSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.publicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The statements a private account's one device signs, read back by the codec and taken by the rules. */
class StatementWriterTest {
    private val fixture = CodecFixture()
    private val writer = StatementWriter(fixture.primitives)
    private val code = bytes(5, 32)
    private val secrets =
        NewAccountSecrets(fixture.personSeed, fixture.sealingSecret, code, fixture.deviceSeed, bytes(4, 32))
    private val made =
        assertIs<Signed.Done<NewAccount>>(
            writer.newPrivateAccount("Me", secrets, fixture.person, fixture.deviceKey),
        ).value
    private val acct = made.account
    private val signer = PersonSigner(
        fixture.person,
        fixture.personSignKey,
        fixture.sealing.publicKey,
        fixture.personPqSignKey,
    )
    private val genesis = made.genesis.bytes

    private fun signCreate(held: StatementsHeld) = writer.create(held, signer, genesis)

    private fun signPurge(
        held: StatementsHeld,
        collection: Id,
        items: List<Id>,
    ) = writer.purge(held, collection, items, signer, genesis)

    private fun taken(
        holdings: Holdings,
        statement: Statement,
    ): Holdings {
        val result = takeStatement(holdings, statement)
        assertEquals(StatementAnswer.Take, result.answer, statement::class.simpleName)
        return result.holdings
    }

    private val empty = Holdings(
        account = Account(acct, AccountType.Private),
        person = acct,
        device = made.device,
        statements = emptyMap(),
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )
    private val account = taken(taken(empty, made.genesis.statement), made.deviceAdd.statement)

    @Test
    fun `a deviceAdd signed in two places is the bytes the new device signed and reads like any other`() {
        val deviceSeed = bytes(9, 32)
        val device = fixture.crypto.deviceKey(fixture.primitives, deviceSeed)
        val signKey = PublicBytes(fixture.crypto.ed25519PublicKey(deviceSeed))
        val pqSignKey = devicePqSignKeyOf(fixture.primitives, deviceSeed)
        val basis = StatementBasis(acct, 3uL, listOf(made.device))
        val sessionKey = fixture.sessionKey
        val half = checkNotNull(
            writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, signKey, sessionKey, pqSignKey, device, minimum = 1uL,
            ),
        )
        val finished = assertIs<FinishedStatement>(writer.finishDeviceAdd(half, signer, minimum = 1uL))
        val whole = fixture.statements.writeDeviceAdd(
            StatementCommon(acct, acct, 3uL, listOf(made.device)),
            DeviceAddFields(signKey, fixture.sessionKey, pqSignKey),
            device,
            fixture.person,
        )
        assertContentEquals(whole, finished.bytes)
        val read = fixture.statements.read(finished.bytes).ok()
        assertContentEquals(half.body, read.body)
        assertEquals(half.deviceSignature, read.deviceSignature)
        val statement = assertIs<DeviceAdd>(finished.statement)
        assertTrue(statement.deviceSigned)
        taken(account, statement)
        // A half whose device signature is not the device's is not finished: neither one of 3,373
        // bytes that is no signature, nor one of Ed25519 alone, nor one whose ML-DSA-65 half is
        // another key's.
        val forged = DeviceAddHalf(half.body, publicBytes(1, 3_373))
        assertEquals(null, writer.finishDeviceAdd(forged, signer, minimum = 1uL))
        val ed25519 = half.deviceSignature.toByteArray().copyOf(64)
        val alone = DeviceAddHalf(half.body, PublicBytes(ed25519))
        assertEquals(null, writer.finishDeviceAdd(alone, signer, minimum = 1uL))
        val halves = personSigningKey(fixture.primitives, fixture.personSeed, fixture.crypto.signingKey(deviceSeed))
        val otherHalf = fixture.primitives.signPerson(halves, "sig/device-add", half.body)
        assertContentEquals(ed25519, otherHalf.copyOf(64))
        val mixed = DeviceAddHalf(half.body, PublicBytes(otherHalf))
        assertEquals(null, writer.finishDeviceAdd(mixed, signer, minimum = 1uL))
    }

    @Test
    fun `a person removes a device of theirs lost or not and a removal fits a mailbox item`() {
        val deviceSeed = bytes(9, 32)
        val signKey = PublicBytes(fixture.crypto.ed25519PublicKey(deviceSeed))
        val basis = statementBasis(StatementsHeld.of(account))
        val half = checkNotNull(
            writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, signKey, fixture.sessionKey,
                devicePqSignKeyOf(fixture.primitives, deviceSeed),
                fixture.crypto.deviceKey(
                    fixture.primitives,
                    deviceSeed,
                ),
                minimum = 1uL,
            ),
        )
        val finished = assertIs<FinishedStatement>(writer.finishDeviceAdd(half, signer, minimum = 1uL))
        val second = assertIs<DeviceAdd>(finished.statement)
        val two = taken(account, second)

        // The other device, reported lost: read back, it is a deviceRemove of the person, with no cut-off.
        val lost = assertIs<Signed.Done<FinishedStatement>>(
            writer.deviceRemove(StatementsHeld.of(two), second.id, true, signer),
        )
        val read = fixture.statements.read(lost.value.bytes).ok()
        assertEquals(DeviceRemoveFields(second.id, lost = true), read.fields.kind)
        val removal = assertIs<DeviceRemove>(lost.value.statement)
        assertEquals(acct, removal.by)
        assertTrue(removal.personSigned)
        val after = taken(two, removal)
        assertTrue(!AccountState.of(after).isActive(second.id))
        assertTrue(AccountState.of(after).isActive(made.device))

        // A device removes itself without saying it is lost; then it has stopped and signs nothing.
        val itself = writer.deviceRemove(StatementsHeld.of(two), made.device, true, signer)
        assertEquals(Signed.Refused(StatementRefusal.LostOnItself), itself)
        val self = assertIs<Signed.Done<FinishedStatement>>(
            writer.deviceRemove(StatementsHeld.of(two), made.device, false, signer),
        )
        val stopped = taken(two, self.value.statement)
        assertEquals(
            Signed.Refused(StatementRefusal.Stopped),
            writer.deviceRemove(StatementsHeld.of(stopped), second.id, false, signer),
        )
        // A device that is removed already, or not a device of the person, is not removed again.
        assertEquals(
            Signed.Refused(StatementRefusal.NoSuchDevice),
            writer.deviceRemove(StatementsHeld.of(after), second.id, false, signer),
        )
        assertEquals(
            Signed.Refused(StatementRefusal.NoSuchDevice),
            writer.deviceRemove(StatementsHeld.of(two), acct, false, signer),
        )

        assertRemovalFits(two, second.id)
    }

    private fun assertRemovalFits(
        holdings: Holdings,
        device: Id,
    ) {
        // With more ids in `prev` than fit 225,500 bytes it names fewer.
        val many = (1..7_000).map { n ->
            val id = Id.of(ByteArray(32) { if (it < Int.SIZE_BYTES) (n shr (Byte.SIZE_BITS * it)).toByte() else 1 })
            DeviceAdd(
                StatementBase(id, acct, 1uL, emptySet(), personSigned = true),
                true,
                null,
                null,
                null,
            )
        }
        val crowded = holdings.copy(statements = holdings.statements + many.associateBy { it.id })
        val fits = assertIs<Signed.Done<FinishedStatement>>(
            writer.deviceRemove(StatementsHeld.of(crowded), device, false, signer),
        )
        assertTrue(fits.value.bytes.size <= REMOVAL_LIMIT, "${fits.value.bytes.size} bytes")
        assertTrue(fits.value.statement.base.prev.size < many.size)
        assertTrue(fits.value.bytes.size > REMOVAL_LIMIT - 100, "it names as many as fit")
    }

    @Test
    fun `a new private account is made whole and read back`() {
        val genesis = fixture.statements.read(made.genesis.bytes).ok()
        assertEquals(acct, genesis.id)
        val fields = genesis.fields.kind as GenesisFields
        assertEquals(AccountType.Private, fields.type)
        assertEquals(fixture.personSignKey, fields.signKey)
        assertEquals(fixture.sealing.publicKey, fields.sealKey)
        assertEquals(made.nameRecordId, fields.name)
        assertEquals(RecoveryKit(fixture.primitives).commitment(code), fields.kit)
        assertEquals("Me", NameRecords(fixture.primitives).read(made.nameRecord).ok().fields.name)

        val deviceAdd = fixture.statements.read(made.deviceAdd.bytes).ok()
        assertEquals(made.device, deviceAdd.id)
        assertEquals(fixture.deviceSignKey, (deviceAdd.fields.kind as DeviceAddFields).signKey)
        val typed = assertIs<DeviceAdd>(made.deviceAdd.statement)
        assertEquals(2uL, typed.base.n)
        assertEquals(setOf(acct), typed.base.prev)
        assertEquals(made.device, typed.id)
        assertTrue(typed.deviceSigned)
        assertEquals(acct, typed.by)
        assertTrue(typed.personSigned)

        val kit = RecoveryKit(fixture.primitives)
        val box = kit.readBox(made.recoveryBox).ok()
        assertTrue(fixture.signatures.checkRecoveryBox(box, fixture.personPublicKey))
        val recovered = kit.recover(code, box, genesis)
        assertContentEquals(fixture.personSeed, assertIs<Recovery.Recovered>(recovered).secrets.signingSeed)
    }

    @Test
    fun `a name longer than 256 bytes and a signing key not of its seed are refused`() {
        val long = writer.newPrivateAccount("é".repeat(129), secrets, fixture.person, fixture.deviceKey)
        assertEquals(Signed.Refused(StatementRefusal.NameTooLong), long)
        val other = fixture.crypto.deviceKey(fixture.primitives, bytes(7, 32))
        val otherPerson = fixture.crypto.personKey(fixture.primitives, bytes(7, 32))
        assertFailsWith<IllegalArgumentException> {
            writer.newPrivateAccount("Me", secrets, otherPerson, fixture.deviceKey)
        }
        assertFailsWith<IllegalArgumentException> { writer.newPrivateAccount("Me", secrets, fixture.person, other) }
        // A device key whose ML-DSA-65 half is not of the device's seed: the person's label, say.
        val personHalf = personSigningKey(fixture.primitives, fixture.deviceSeed, fixture.device)
        assertFailsWith<IllegalArgumentException> {
            writer.newPrivateAccount("Me", secrets, fixture.person, personHalf)
        }
    }

    @Test
    fun `a new account's deviceAdd carries its device's label and platform and either over its limit is refused`() {
        fun newAccount(
            label: String?,
            platform: String?,
        ) = writer.newAccount(AccountType.Private, "Me", secrets, fixture.person, fixture.deviceKey, label, platform)

        val labelled = assertIs<Signed.Done<NewAccount>>(newAccount("Ann's laptop", "macos")).value
        val statement = assertIs<DeviceAdd>(labelled.deviceAdd.statement)
        assertEquals("Ann's laptop" to "macos", statement.label to statement.platform)
        val fields = assertIs<DeviceAddFields>(fixture.statements.read(labelled.deviceAdd.bytes).ok().fields.kind)
        assertEquals("Ann's laptop" to "macos", fields.label to fields.platform)
        // The largest of each: 256 and 32 bytes as UTF-8. One byte more is refused.
        assertIs<Signed.Done<NewAccount>>(newAccount("é".repeat(128), "x".repeat(32)))
        assertEquals(Signed.Refused(StatementRefusal.LabelTooLong), newAccount("é".repeat(128) + "x", null))
        assertEquals(Signed.Refused(StatementRefusal.LabelTooLong), newAccount(null, "x".repeat(33)))
        // The device label and platform are optional.
        val bare = assertIs<DeviceAdd>(made.deviceAdd.statement)
        assertEquals(null to null, bare.label to bare.platform)
    }

    @Test
    fun `a new device's half carries its label and platform and is not signed with either over its limit`() {
        val deviceSeed = bytes(9, 32)
        val device = fixture.crypto.deviceKey(fixture.primitives, deviceSeed)
        val signKey = PublicBytes(fixture.crypto.ed25519PublicKey(deviceSeed))
        val pqSignKey = devicePqSignKeyOf(fixture.primitives, deviceSeed)
        val basis = statementBasis(StatementsHeld.of(account))
        val sessionKey = fixture.sessionKey
        fun fits(
            label: String?,
            platform: String?,
        ) = writer.deviceAddFits(acct, basis.by, basis.n, basis.prev, signKey, sessionKey, pqSignKey, label, platform)
        fun half(
            label: String?,
            platform: String?,
        ) = writer.deviceAddHalf(
            acct, basis.by, basis.n, basis.prev, signKey, sessionKey, pqSignKey, device, 1uL, label, platform,
        )

        assertTrue(fits("é".repeat(128), "x".repeat(32)))
        assertFalse(fits("é".repeat(128) + "x", null))
        assertFalse(fits(null, "x".repeat(33)))
        assertFailsWith<IllegalArgumentException> { half("é".repeat(128) + "x", null) }
        assertFailsWith<IllegalArgumentException> { half(null, "x".repeat(33)) }

        val labelled = checkNotNull(half("Ann's phone", "android"))
        val finished = assertIs<FinishedStatement>(writer.finishDeviceAdd(labelled, signer, minimum = 1uL))
        val statement = assertIs<DeviceAdd>(finished.statement)
        assertEquals("Ann's phone" to "android", statement.label to statement.platform)
        taken(account, statement)
    }

    @Test
    fun `a create declares one key whose secret is handed back and sealed to the host`() {
        val created = assertIs<Signed.Done<CreatedCollection>>(signCreate(StatementsHeld.of(account))).value
        val create = assertIs<Create>(created.statement.statement)
        assertEquals(3uL, create.base.n)
        assertEquals(setOf(made.device), create.base.prev)
        val declaration = create.keys.declarations.single()
        assertEquals(create.id, declaration.collection)
        assertEquals(created.key.id, declaration.key)
        assertEquals(listOf(Keybox(acct, setOf(created.key.id))), create.keys.boxes)
        val read = fixture.statements.read(created.statement.bytes).ok()
        val box = (read.fields.kind as CreateFields).keys.boxes.single()
        val opened = fixture.keys.openKeybox(acct, box, fixture.sealing) { id ->
            read.declaredKeys.single { it.id == id }.commit
        }
        assertContentEquals(created.key.secret, opened.single().secret)
        taken(account, create)
    }

    @Test
    fun `a purge names each item once sorted and a collection delete names its collection`() {
        val create = assertIs<Signed.Done<CreatedCollection>>(signCreate(StatementsHeld.of(account))).value
        val withCollection = taken(account, create.statement.statement)
        val held = StatementsHeld.of(withCollection)
        val collection = create.statement.statement.id
        val items = listOf(itemId(9), itemId(2), itemId(9))
        val purge = assertIs<Signed.Done<FinishedStatement>>(signPurge(held, collection, items)).value
        val fields = fixture.statements.read(purge.bytes).ok().fields.kind as PurgeFields
        assertEquals(listOf(itemId(2), itemId(9)), fields.items)
        assertEquals(setOf(itemId(2), itemId(9)), assertIs<Purge>(purge.statement).items)
        val afterPurge = taken(withCollection, purge.statement)

        val delete = writer.collectionDelete(StatementsHeld.of(afterPurge), collection, signer, genesis)
        val deleted = assertIs<CollectionDelete>(assertIs<Signed.Done<FinishedStatement>>(delete).value.statement)
        assertEquals(5uL, deleted.base.n)
        assertEquals(setOf(purge.statement.id), deleted.base.prev)
        val gone = StatementsHeld.of(taken(afterPurge, deleted))
        val noCollection = Signed.Refused(StatementRefusal.NoSuchCollection)
        assertEquals(noCollection, writer.collectionDelete(gone, collection, signer, genesis))
        assertEquals(noCollection, writer.purge(gone, collection, items, signer, genesis))
    }

    @Test
    fun `a purge of nothing or of ids that are not items is refused`() {
        val create = assertIs<Signed.Done<CreatedCollection>>(signCreate(StatementsHeld.of(account))).value
        val held = StatementsHeld.of(taken(account, create.statement.statement))
        val collection = create.statement.statement.id
        assertEquals(Signed.Refused(StatementRefusal.Empty), signPurge(held, collection, emptyList()))
        assertEquals(Signed.Refused(StatementRefusal.ItemId), signPurge(held, collection, listOf(acct)))
        // The collection's own item, which holds its name, is never deleted for good: the whole purge is refused.
        assertEquals(
            Signed.Refused(StatementRefusal.CollectionItem),
            writer.purge(held, collection, listOf(itemId(2), ItemIds.CollectionItem), signer, genesis),
        )
    }

    @Test
    fun `only an active device of the host signs the host's kinds`() {
        val held = StatementsHeld.of(account)
        assertEquals(Signed.Refused(StatementRefusal.NotEnrolled), signCreate(held.copy(device = null)))
        assertEquals(Signed.Refused(StatementRefusal.NotHost), signCreate(held.copy(person = made.device)))
        val removal = DeviceRemove(
            StatementBase(Id.of(bytes(11, 32)), acct, 3uL, setOf(made.device), personSigned = true),
            device = made.device,
            lost = false,
        )
        val stopped = held.copy(statements = held.statements + (removal.id to removal))
        assertEquals(Signed.Refused(StatementRefusal.Stopped), writer.create(stopped, signer, genesis))
    }

    @Test
    fun `n is one more than the person's highest and prev the ones no other names`() {
        val one = statement(n = 4uL, prev = emptySet())
        val two = statement(n = 6uL, prev = setOf(one.id))
        val three = statement(n = 5uL, prev = emptySet())
        val held = StatementsHeld.of(account).let { held ->
            held.copy(statements = held.statements + listOf(one, two, three).associateBy { it.id })
        }
        val basis = statementBasis(held)
        assertEquals(acct, basis.by)
        assertEquals(7uL, basis.n)
        assertEquals(listOf(made.device, two.id, three.id).sorted(), basis.prev)
    }

    private var drawn = 20

    private fun statement(
        n: ULong,
        prev: Set<Id>,
    ): Statement = Purge(StatementBase(Id.of(bytes(drawn++, 32)), acct, n, prev, personSigned = true), acct, emptySet())
}
