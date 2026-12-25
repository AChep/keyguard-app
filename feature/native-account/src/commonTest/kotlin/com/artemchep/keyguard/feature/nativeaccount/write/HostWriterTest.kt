package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.FakeCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GrantFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KeysFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RenameFields
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `personAdd`, `rename`, `grant` with the sealing rule, and `rekey`, made as bytes and taken by the rules. */
class HostWriterTest {
    @Test
    fun `genesis identifies a shareable account and both writers produce identical private account bytes`() {
        val shareable = HostFixture(AccountType.Shareable)
        assertEquals(AccountType.Shareable, (shareable.read(shareable.acct).fields.kind as GenesisFields).type)
        assertTrue(shareable.state().collections.isEmpty(), "made with no collection")

        // The same secrets and keys give the same bytes through both functions.
        val one = HostFixture(AccountType.Private)
        val other = HostFixture(AccountType.Private)
        val codec = one.codec
        val secrets =
            NewAccountSecrets(codec.personSeed, codec.sealingSecret, bytes(3, 32), codec.deviceSeed, bytes(5, 32))
        val deviceKey = codec.deviceKey(codec.deviceSeed)
        val viaPrivate = assertIs<Signed.Done<NewAccount>>(
            one.writer.newPrivateAccount("Me", secrets, one.codec.person, deviceKey),
        ).value
        val viaType = assertIs<Signed.Done<NewAccount>>(
            other.writer.newAccount(AccountType.Private, "Me", secrets, other.codec.person, deviceKey),
        ).value
        assertContentEquals(viaPrivate.genesis.bytes, viaType.genesis.bytes)
        assertContentEquals(viaPrivate.deviceAdd.bytes, viaType.deviceAdd.bytes)
        assertContentEquals(viaPrivate.nameRecord, viaType.nameRecord)
        assertContentEquals(viaPrivate.recoveryBox, viaType.recoveryBox)
    }

    @Test
    fun `a personAdd carries the invitee's keys and a new name record and is taken`() {
        val fixture = HostFixture()
        val sealKey = SealingKeys.of(fixture.primitives, fixture.fresh()).publicKey
        val signKey = PublicBytes(fixture.codec.crypto.ed25519PublicKey(fixture.fresh()))
        val kit = PublicBytes(fixture.fresh())
        val pqSignKey = pqSignKeyOf(fixture.primitives, fixture.fresh())
        val added = assertIs<Signed.Done<Named>>(
            fixture.hosts.personAdd(
                fixture.held,
                Invitee(signKey, sealKey, kit, pqSignKey),
                "Ann",
                fixture.host.signer,
                fixture.genesis,
            ),
        ).value
        val fields = fixture.codec.statements.read(added.statement.bytes).ok().fields.kind
        assertEquals(PersonAddFields(signKey, sealKey, added.nameRecordId, kit, pqSignKey), fields)
        val record = NameRecords(fixture.primitives).read(added.nameRecord).ok()
        assertEquals(added.nameRecordId, record.id)
        assertEquals("Ann", record.fields.name)
        assertIs<PersonAdd>(added.statement.statement)
        fixture.hostTakes(added.statement)
        assertEquals(true, fixture.state().people[added.statement.statement.id])
    }

    @Test
    fun `a rename names a new name record of an active person the host's too`() {
        val fixture = HostFixture()
        val ann = fixture.guest("Ann")
        val rename = fixture.hosts.rename(fixture.held, ann.id, "Anne", fixture.host.signer, fixture.genesis)
        val renamed = assertIs<Signed.Done<Named>>(rename).value
        val fields = fixture.codec.statements.read(renamed.statement.bytes).ok().fields.kind
        assertEquals(RenameFields(ann.id, renamed.nameRecordId), fields)
        assertEquals("Anne", NameRecords(fixture.primitives).read(renamed.nameRecord).ok().fields.name)
        fixture.hostTakes(renamed.statement)
        val own = fixture.hosts.rename(fixture.held, fixture.acct, "Me", fixture.host.signer, fixture.genesis)
        assertIs<Signed.Done<Named>>(own)
    }

    @Test
    fun `a grant seals the collection's key to its person alone who opens it to the secret the host keeps`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val first = fixture.openKey(collection)
        val granted = fixture.grant(collection, ann, GrantLevel.View)
        assertEquals(listOf(CollectionKey(collection, first)), granted.sealed)
        assertTrue(granted.leftToRekey.isEmpty() && granted.noSecret.isEmpty())
        val grant = assertIs<Grant>(granted.statement.statement)
        assertEquals(GrantLevel.View, grant.level)
        val opened = fixture.opened(grant.id, ann).single()
        assertEquals(first, opened.id)
        assertContentEquals(fixture.secrets.getValue(CollectionKey(collection, first)), opened.secret)
        assertTrue(fixture.openedByAnyone(grant.id, fixture.host).isEmpty())
        assertTrue(fixture.openedByAnyone(grant.id, fixture.guest("Ben")).isEmpty())
        assertTrue(ann.id in fixture.keys().sealedTo.getValue(first))
    }

    @Test
    fun `the sealing rule each condition alone`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val ben = fixture.guest("Ben")
        val cara = fixture.guest("Cara")
        val first = fixture.openKey(collection)
        fixture.grant(collection, ann)

        // Already sealed to the person by a statement the device holds: a second grant seals nothing,
        // and carries no keys part.
        val again = fixture.grant(collection, ann, GrantLevel.View)
        assertTrue(again.sealed.isEmpty())
        assertEquals(KeysFields.None, (fixture.read(again.statement.statement.id).fields.kind as GrantFields).keys)

        // A removal in the key's `after` that the device lacks: a second host device holds the
        // revoke that declares the key, but not the earlier revoke the key follows.
        val carasGrant = fixture.grant(collection, cara, GrantLevel.View)
        val bensGrant = fixture.grant(collection, ben, GrantLevel.View)
        val earlier = fixture.remove(RemovalTarget.Revoke(carasGrant.statement.statement.id)).statement.statement.id
        val later = fixture.remove(RemovalTarget.Revoke(bensGrant.statement.statement.id))
        val newest = CollectionKey(collection, later.newKeys.single().key.id)
        assertEquals(setOf(earlier), fixture.keys().after.getValue(newest))
        val dan = fixture.guest("Dan")
        val lacking = fixture.secondHostDevice(fixture.holdings.statements.keys - earlier)
        val keys = fixture.keys(lacking)
        assertTrue(newest in keys.held)
        val fromSecond = sealableKeys(StatementsHeld.of(lacking), keys, collection, dan.id)
        assertFalse(newest in fromSecond)
        assertTrue(CollectionKey(collection, first) in fromSecond)
        assertTrue(newest in sealableKeys(fixture.held, fixture.keys(), collection, dan.id))

        // No access once it counts: a removed person, who had a grant, is granted nothing, and a
        // rekey seals nothing to them, not even the keys the removal made, which they lack.
        fixture.grant(collection, dan)
        val danRemoved = fixture.remove(RemovalTarget.PersonRemove(dan.id))
        assertEquals(
            Signed.Refused(StatementRefusal.GivesNothing),
            fixture.tryGrant(collection, dan.id),
        )
        val renewed = CollectionKey(collection, danRemoved.newKeys.single().key.id)
        assertTrue(dan.id !in fixture.keys().sealedTo.getValue(renewed.key))
        assertTrue(renewed in sealableKeys(fixture.held, fixture.keys(), collection, dan.id), "the rule alone")
        assertTrue(planRekey(fixture.held, fixture.secrets.keys).boxes.none { it.person == dan.id })
        // Nor to Ben, revoked, who keeps no other grant.
        assertTrue(planRekey(fixture.held, fixture.secrets.keys).boxes.none { it.person == ben.id })
    }

    @Test
    fun `a grant after a revoke seals the old keys too so a person granted again reads what was written meanwhile`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val first = fixture.openKey(collection)
        val grant = fixture.grant(collection, ann)
        val revoke = fixture.remove(RemovalTarget.Revoke(grant.statement.statement.id))
        val meanwhile = revoke.newKeys.single().key.id
        assertTrue(fixture.opened(revoke.statement.statement.id, ann).isEmpty(), "no box of the new key")
        assertTrue(CollectionKey(collection, first) in fixture.keys().closed)
        // Granted again: the key made while she was out; the one she holds already is not sealed again.
        val again = fixture.grant(collection, ann)
        assertEquals(listOf(CollectionKey(collection, meanwhile)), again.sealed)
        assertEquals(listOf(meanwhile), fixture.opened(again.statement.statement.id, ann).map { it.id })
        // A second revoke and a third grant: both keys made while she was out.
        val revoked = fixture.remove(RemovalTarget.Revoke(again.statement.statement.id)).newKeys.single().key.id
        val other = fixture.guest("Ben")
        val bens = fixture.grant(collection, other)
        assertEquals(
            setOf(first, meanwhile, revoked),
            bens.sealed.map { it.key }.toSet(),
            "a closed key is sealed as well as the open one",
        )
    }

    @Test
    fun `a key whose secret the caller lacks or that does not match is not sealed and the answer says so`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val first = CollectionKey(collection, fixture.openKey(collection))
        fixture.secrets[first] = fixture.fresh()
        val wrong = assertIs<Signed.Done<Granted>>(
            fixture.tryGrant(collection, ann.id),
        ).value
        assertTrue(wrong.sealed.isEmpty())
        assertEquals(listOf(first), wrong.noSecret)
        fixture.secrets.remove(first)
        val none = assertIs<Signed.Done<Granted>>(
            fixture.tryGrant(collection, ann.id),
        ).value
        assertEquals(listOf(first), none.noSecret)
        assertEquals(KeysFields.None, (fixture.kindOf(none.statement.bytes) as GrantFields).keys)
    }

    @Test
    fun `rekey when no key is open declares one sealed to the host and every reader and then has nothing to do`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val cara = fixture.guest("Cara")
        fixture.grant(collection, ann, GrantLevel.View)
        fixture.grant(collection, cara)
        assertFalse(isRekeyNeeded(fixture.held, fixture.secrets.keys))
        assertNull(fixture.rekeyed().statement)

        // A personRemove that left its declaration to a rekey: no key of the collection is open then.
        val removal = fixture.removeLeaving(
            RemovalTarget.PersonRemove(cara.id),
            Leaving(true, setOf(collection), CutLevel.Default),
        )
        val plan = removal.plan
        assertEquals(listOf(collection), plan.leftOut.declarations)
        assertEquals(listOf(ann.id), plan.leftOut.keyboxes, "Ann's keybox goes with the declaration left")
        assertTrue(plan.keys.isEmpty)
        fixture.hostTakes(removal.statement)
        assertTrue(fixture.keys().held.all { it in fixture.keys().closed })
        assertTrue(isRekeyNeeded(fixture.held, fixture.secrets.keys))

        val rekeyed = fixture.rekeyed()
        val finished = assertNotNull(rekeyed.statement)
        val rekey = assertIs<Rekey>(finished.statement)
        val declaration = rekey.keys.declarations.single()
        assertEquals(collection, declaration.collection)
        assertEquals(setOf(removal.statement.statement.id), declaration.after)
        val expected = setOf(Keybox(fixture.acct, setOf(declaration.key)), Keybox(ann.id, setOf(declaration.key)))
        assertEquals(expected, rekey.keys.boxes.toSet())
        fixture.hostTakes(finished)
        fixture.keep(rekeyed.newKeys)
        assertEquals(listOf(declaration.key), fixture.opened(rekey.id, ann).map { it.id })
        assertTrue(fixture.openedByAnyone(rekey.id, cara).isEmpty(), "the removed person opens nothing")
        assertEquals(declaration.key, fixture.openKey(collection))
        assertFalse(isRekeyNeeded(fixture.held, fixture.secrets.keys))
    }

    @Test
    fun `rekey when a reader lacks a key seals it to them and nothing more`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val ben = fixture.guest("Ben")
        fixture.grant(collection, ann)
        val bens = fixture.grant(collection, ben)
        // A revoke that left the other readers' keyboxes to a rekey: Ann lacks the new key.
        val revoke = fixture.removeLeaving(
            RemovalTarget.Revoke(bens.statement.statement.id),
            Leaving(true, emptySet(), CutLevel.Default),
        )
        val plan = revoke.plan
        assertEquals(listOf(fixture.acct), plan.keys.boxes.map { it.person })
        assertEquals(listOf(ann.id), plan.leftOut.keyboxes)
        fixture.hostTakes(revoke.statement)
        fixture.keep(revoke.newKeys)
        val newest = revoke.newKeys.single().key.id
        assertTrue(isRekeyNeeded(fixture.held, fixture.secrets.keys))

        val rekeyed = fixture.rekeyed()
        val finished = assertNotNull(rekeyed.statement)
        val rekey = assertIs<Rekey>(finished.statement)
        assertTrue(rekey.keys.declarations.isEmpty())
        assertEquals(listOf(Keybox(ann.id, setOf(newest))), rekey.keys.boxes)
        assertFalse(rekeyed.more)
        fixture.hostTakes(finished)
        assertEquals(listOf(newest), fixture.opened(rekey.id, ann).map { it.id })
        assertFalse(isRekeyNeeded(fixture.held, fixture.secrets.keys))
    }

    @Test
    fun `rekey after two host devices renew at once declares one key that follows both sealed to those with access`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val ben = fixture.guest("Ben")
        val cara = fixture.guest("Cara")
        fixture.grant(collection, ann)
        val bens = fixture.grant(collection, ben)
        val caras = fixture.grant(collection, cara)
        val second = fixture.secondHostDevice()

        // The first device revokes Ben's grant, the second Cara's, each not knowing of the other.
        val first = fixture.remove(RemovalTarget.Revoke(bens.statement.statement.id))
        val onSecond = assertIs<Signed.Done<SignedRemoval>>(
            fixture.hosts.revoke(
                fixture.questions(second),
                caras.statement.statement.id,
                fixture.host.signer,
                fixture.sources,
            ),
        ).value
        assertEquals(setOf(fixture.acct, ann.id, ben.id), onSecond.plan.keys.boxes.map { it.person }.toSet())
        fixture.keep(onSecond.newKeys)
        fixture.hostTakes(onSecond.statement)
        // Both new keys are held; each is closed by the other's removal; Ann holds both, a reader keeps every key.
        val keys = fixture.keys()
        val both = listOf(first, onSecond).map { CollectionKey(collection, it.newKeys.single().key.id) }
        assertTrue(both.all { it in keys.held && it in keys.closed })
        assertTrue(both.all { ann.id in keys.sealedTo.getValue(it.key) })
        assertTrue(isRekeyNeeded(fixture.held, fixture.secrets.keys))

        val rekeyed = fixture.rekeyed()
        val finished = assertNotNull(rekeyed.statement)
        val rekey = assertIs<Rekey>(finished.statement)
        val declaration = rekey.keys.declarations.single()
        assertEquals(collection, declaration.collection)
        assertEquals(setOf(first.statement.statement.id, onSecond.statement.statement.id), declaration.after)
        // The second device sealed its key to Ben, revoked on the first: he has no access now, and gets nothing.
        val expected = setOf(Keybox(fixture.acct, setOf(declaration.key)), Keybox(ann.id, setOf(declaration.key)))
        assertEquals(expected, rekey.keys.boxes.toSet())
        fixture.hostTakes(finished)
        fixture.keep(rekeyed.newKeys)
        assertTrue(fixture.openedByAnyone(rekey.id, ben).isEmpty() && fixture.openedByAnyone(rekey.id, cara).isEmpty())
        assertEquals(declaration.key, fixture.openKey(collection))
        assertFalse(isRekeyNeeded(fixture.held, fixture.secrets.keys))
    }

    @Test
    fun `refusals of personAdd rename grant and rekey each with its own reason`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val annDevice = fixture.device(ann)
        val held = fixture.held
        val signer = fixture.host.signer
        val sources = fixture.sources
        val codec = fixture.codec
        val invitee = codec.invitee(PublicBytes(fixture.fresh()))
        val genesis = fixture.genesis
        fun grant(
            on: Id,
            to: Id,
            statements: StatementsHeld = held,
            from: SealingSources = sources,
        ) = fixture.hosts.grant(statements, on, to, GrantLevel.View, signer, from)

        assertEquals(Signed.Refused(StatementRefusal.IsHost), grant(collection, fixture.acct))
        assertEquals(Signed.Refused(StatementRefusal.NoSuchPerson), grant(collection, annDevice.id))
        assertEquals(Signed.Refused(StatementRefusal.NoSuchCollection), grant(ann.id, ann.id))
        val long = "é".repeat(129)
        val tooLong = Signed.Refused(StatementRefusal.NameTooLong)
        assertEquals(tooLong, fixture.hosts.personAdd(held, invitee, long, signer, genesis))
        assertEquals(tooLong, fixture.hosts.rename(held, ann.id, long, signer, genesis))
        val noSuchPerson = Signed.Refused(StatementRefusal.NoSuchPerson)
        assertEquals(noSuchPerson, fixture.hosts.rename(held, collection, "X", signer, genesis))
        // Public keys that do not check: all zeros, or of the wrong length.
        val bad = listOf(
            invitee.copy(signKey = PublicBytes(ByteArray(32))),
            invitee.copy(sealKey = PublicBytes(ByteArray(1_600))),
            invitee.copy(sealKey = PublicBytes(ByteArray(1_599) { 1 })),
            invitee.copy(kit = PublicBytes(ByteArray(3) { 1 })),
        )
        for (invited in bad) {
            val refused = fixture.hosts.personAdd(held, invited, "X", signer, genesis)
            assertEquals(Signed.Refused(StatementRefusal.UnusableKey), refused)
        }
        // A sealing key the caller cannot show from the statement that made the person.
        val noBytes = object : SealingSources by sources {
            override fun personStatement(person: Id): ByteArray? = null
        }
        val otherBytes = object : SealingSources by sources {
            override fun personStatement(person: Id): ByteArray? = fixture.bytes.getValue(fixture.acct)
        }
        assertEquals(Signed.Refused(StatementRefusal.PersonKeyUnknown), grant(collection, ann.id, from = noBytes))
        assertEquals(Signed.Refused(StatementRefusal.PersonKeyUnknown), grant(collection, ann.id, from = otherBytes))
        // A deleted collection, or a removed person: it would give nothing.
        val deleted = fixture.create()
        val delete = fixture.writer.collectionDelete(fixture.held, deleted, signer, genesis)
        fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(delete).value)
        assertEquals(Signed.Refused(StatementRefusal.GivesNothing), grant(deleted, ann.id, fixture.held))

        // A guest's device, a viewer's or an editor's, signs none of the host's kinds.
        val annHeld = fixture.held.copy(person = ann.id, device = annDevice.id)
        val notHost = Signed.Refused(StatementRefusal.NotHost)
        assertEquals(notHost, fixture.hosts.personAdd(annHeld, invitee, "X", ann.signer, genesis))
        assertEquals(notHost, fixture.hosts.rename(annHeld, ann.id, "X", ann.signer, genesis))
        assertEquals(notHost, grant(collection, ann.id, annHeld))
        assertEquals(notHost, fixture.hosts.rekey(annHeld, ann.signer, sources))
        assertFalse(isRekeyNeeded(annHeld, fixture.secrets.keys))
        // A device not enrolled, or stopped.
        val unenrolled = fixture.hosts.rekey(held.copy(device = null), signer, sources)
        assertEquals(Signed.Refused(StatementRefusal.NotEnrolled), unenrolled)
        val second = fixture.secondHostDevice().device!!
        val remove = fixture.writer.deviceRemove(fixture.held, second, false, signer)
        fixture.hostTakes(assertIs<Signed.Done<FinishedStatement>>(remove).value)
        val stopped = fixture.hosts.rekey(fixture.held.copy(device = second), signer, sources)
        assertEquals(Signed.Refused(StatementRefusal.Stopped), stopped)
    }

    @Test
    fun `a private account has none of these kinds`() {
        val private = HostFixture(AccountType.Private)
        val codec = private.codec
        val invitee = codec.invitee(PublicBytes(private.fresh()))
        val privateCollection = private.create()
        val p = private.held
        val ps = private.host.signer
        val pg = private.genesis
        val privateAccount = Signed.Refused(StatementRefusal.PrivateAccount)
        assertEquals(privateAccount, private.hosts.personAdd(p, invitee, "X", ps, pg))
        assertEquals(privateAccount, private.hosts.rename(p, private.acct, "X", ps, pg))
        assertEquals(
            Signed.Refused(StatementRefusal.PrivateAccount),
            private.hosts.grant(p, privateCollection, private.acct, GrantLevel.View, ps, private.sources),
        )
        assertEquals(Signed.Refused(StatementRefusal.PrivateAccount), private.hosts.rekey(p, ps, private.sources))
        assertFalse(isRekeyNeeded(p, private.secrets.keys))
    }

    @Test
    fun `only an active device of the host signs and only with the key the account's genesis carries`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val annDevice = fixture.device(ann)
        val signer = fixture.host.signer
        val sources = fixture.sources
        val genesis = fixture.genesis
        val codec = fixture.codec
        val invitee = codec.invitee(PublicBytes(fixture.fresh()))
        val questions = { statements: StatementsHeld ->
            object : GiveQuestions by fixture.questions() {
                override fun statements() = statements
            }
        }

        // The host's person with an active device of a guest's: one check refuses it, here and in the question.
        val mixed = fixture.held.copy(device = annDevice.id)
        val notHost = Signed.Refused(StatementRefusal.NotHost)
        assertEquals(notHost, fixture.hosts.personAdd(mixed, invitee, "X", signer, genesis))
        assertEquals(notHost, fixture.hosts.rename(mixed, ann.id, "X", signer, genesis))
        assertEquals(notHost, fixture.hosts.grant(mixed, collection, ann.id, GrantLevel.View, signer, sources))
        assertEquals(notHost, fixture.hosts.rekey(mixed, signer, sources))
        assertEquals(notHost, fixture.writer.create(mixed, signer, genesis))
        val cut = fixture.hosts.deviceCut(questions(mixed), annDevice.id, signer, sources)
        assertEquals(notHost, cut)
        assertTrue(isRekeyNeeded(fixture.held, emptySet()), "with no secret, the host's own device would make a key")
        assertFalse(isRekeyNeeded(mixed, emptySet()))

        // Another key pair, consistent in itself: what it signed every other device would refuse.
        val seed = fixture.fresh()
        val other = PersonSigner(
            fixture.codec.personKey(seed),
            PublicBytes(fixture.codec.crypto.ed25519PublicKey(seed)),
            fixture.codec.sealing.publicKey,
            pqSignKeyOf(fixture.primitives, seed),
        )
        val held = fixture.held
        val wrong = Signed.Refused(StatementRefusal.SignerNotHost)
        assertEquals(wrong, fixture.hosts.personAdd(held, invitee, "X", other, genesis))
        assertEquals(wrong, fixture.hosts.rename(held, ann.id, "X", other, genesis))
        assertEquals(wrong, fixture.hosts.grant(held, collection, ann.id, GrantLevel.View, other, sources))
        assertEquals(wrong, fixture.hosts.rekey(held, other, sources))
        assertEquals(wrong, fixture.hosts.deviceCut(questions(held), annDevice.id, other, sources))
        assertEquals(wrong, fixture.hosts.personRemove(questions(held), ann.id, other, sources))
        // The one check holds the writer of every account's statements too, for the host's kinds.
        val item = Id.of(ByteArray(16) { 7 })
        assertEquals(wrong, fixture.writer.create(held, other, genesis))
        assertEquals(wrong, fixture.writer.purge(held, collection, listOf(item), other, genesis))
        assertEquals(wrong, fixture.writer.collectionDelete(held, collection, other, genesis))
        // The genesis handed must be the account's.
        val notGenesis = fixture.bytes.getValue(ann.id)
        val unknown = Signed.Refused(StatementRefusal.PersonKeyUnknown)
        assertEquals(unknown, fixture.hosts.personAdd(held, invitee, "X", signer, notGenesis))
        assertEquals(unknown, fixture.hosts.rename(held, ann.id, "X", signer, ByteArray(0)))
        assertEquals(unknown, fixture.writer.create(held, signer, notGenesis))
        assertEquals(unknown, fixture.writer.purge(held, collection, listOf(item), signer, ByteArray(0)))
        assertEquals(unknown, fixture.writer.collectionDelete(held, collection, signer, notGenesis))

        // A create seals the host's keybox to the sealing key in genesis, whatever the signer says.
        val saying = PersonSigner(signer.key, signer.signKey, ann.signer.sealKey, signer.pqSignKey)
        val created = assertIs<Signed.Done<CreatedCollection>>(fixture.writer.create(held, saying, genesis)).value
        fixture.hostTakes(created.statement)
        val id = created.statement.statement.id
        assertContentEquals(created.key.secret, fixture.opened(id, fixture.host).single().secret)
        assertTrue(fixture.openedByAnyone(id, ann).isEmpty())
    }

    @Test
    fun `a secret is copied as it is handed - a caller that wipes or reuses its array asked once`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val ben = fixture.guest("Ben")
        val first = CollectionKey(collection, fixture.openKey(collection))
        val asked = mutableListOf<CollectionKey>()
        // One buffer for every secret, wiped whenever the writer asks for anything else.
        val buffer = ByteArray(32)
        val careless = object : SealingSources {
            override fun personStatement(person: Id): ByteArray? {
                buffer.fill(0)
                return fixture.sources.personStatement(person)
            }

            override fun keysWithSecret(): Set<CollectionKey> = fixture.sources.keysWithSecret()

            override fun keySecret(key: CollectionKey): ByteArray? {
                asked += key
                fixture.secrets[key]?.copyInto(buffer) ?: return null
                return buffer
            }
        }
        val granted = assertIs<Signed.Done<Granted>>(fixture.tryGrant(collection, ann.id, from = careless)).value
        assertEquals(listOf(first), granted.sealed)
        assertEquals(listOf(first), asked)
        fixture.hostTakes(granted.statement)
        val opened = fixture.opened(granted.statement.statement.id, ann).single()
        assertContentEquals(fixture.secrets.getValue(first), opened.secret)

        // A rekey that seals a held key to a reader: asked for it once, and sealed what it handed.
        fixture.grant(collection, ben, GrantLevel.View)
        val revoke = fixture.removeLeaving(
            RemovalTarget.Revoke(granted.statement.statement.id),
            Leaving(true, emptySet(), CutLevel.Default),
        )
        fixture.hostTakes(revoke.statement)
        fixture.keep(revoke.newKeys)
        val newest = CollectionKey(collection, revoke.newKeys.single().key.id)
        asked.clear()
        val rekeyed = assertIs<Signed.Done<Rekeyed>>(fixture.hosts.rekey(fixture.held, fixture.host.signer, careless))
        val finished = assertNotNull(rekeyed.value.statement)
        assertEquals(listOf(newest), asked)
        fixture.hostTakes(finished)
        val bens = fixture.opened(finished.statement.id, ben).single()
        assertContentEquals(fixture.secrets.getValue(newest), bens.secret)
    }

    @Test
    fun `a key whose secret the caller lacks is not held - a rekey makes a new one then has nothing to do`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val first = CollectionKey(collection, fixture.openKey(collection))
        // The device's state says it holds the open key; the caller has lost its secret.
        fixture.secrets.remove(first)
        val granted = fixture.grant(collection, ann, GrantLevel.View)
        assertEquals(listOf(first), granted.noSecret)
        assertTrue(first in fixture.keys().held && first !in fixture.keys().closed)
        assertTrue(isRekeyNeeded(fixture.held, fixture.secrets.keys))

        val rekeyed = fixture.rekeyed()
        val finished = assertNotNull(rekeyed.statement, "a rekey signs where the question says one is needed")
        val rekey = assertIs<Rekey>(finished.statement)
        val declaration = rekey.keys.declarations.single()
        assertEquals(collection, declaration.collection)
        val expected = setOf(Keybox(fixture.acct, setOf(declaration.key)), Keybox(ann.id, setOf(declaration.key)))
        assertEquals(expected, rekey.keys.boxes.toSet())
        assertTrue(rekeyed.noSecret.isEmpty(), "a key the caller says it lacks is not asked for")
        fixture.hostTakes(finished)
        fixture.keep(rekeyed.newKeys)
        assertFalse(isRekeyNeeded(fixture.held, fixture.secrets.keys))
        assertNull(fixture.rekeyed().statement)
    }

    @Test
    fun `a reader who lacks more keys of one collection than one rekey holds gets them over several cut at any key`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        // 4,500 keys of the collection, declared and sealed to the host by a typed rekey of the
        // host's, whose secrets the caller keeps; Ann's grant, typed too, seals none of them.
        val codec = CollectionKeys(fixture.primitives)
        val many = (1..4_500).map { n ->
            val secret = ByteArray(32) { if (it < 4) (n shr (8 * it)).toByte() else 0x5a }
            CollectionKey(collection, codec.keyId(collection, codec.commitment(secret), emptySet())) to secret
        }
        many.forEach { (key, secret) -> fixture.secrets[key] = secret }
        val base = { mark: Byte ->
            StatementBase(Id.of(ByteArray(32) { mark }), fixture.acct, 1uL, emptySet(), personSigned = true)
        }
        val keys = KeysPart(
            declarations = many.map { (key, _) -> KeyDeclaration(collection, key.key, emptySet()) },
            boxes = listOf(Keybox(fixture.acct, many.map { it.first.key }.toSet())),
        )
        val typed = listOf(Rekey(base(1), keys), Grant(base(2), collection, ann.id, GrantLevel.View, KeysPart.Empty))
        fixture.holdings = fixture.holdings.copy(statements = fixture.holdings.statements + typed.associateBy { it.id })
        assertTrue(isRekeyNeeded(fixture.held, fixture.secrets.keys))

        val first = fixture.rekeyed()
        assertTrue(first.more, "one statement does not hold them all")
        val firstBox = assertIs<Rekey>(assertNotNull(first.statement).statement).keys.boxes.single()
        assertEquals(ann.id, firstBox.person)
        assertTrue(firstBox.keys.size < many.size)
        fixture.hostTakes(assertNotNull(first.statement))
        var rounds = 1
        while (isRekeyNeeded(fixture.held, fixture.secrets.keys)) {
            fixture.hostTakes(assertNotNull(fixture.rekeyed().statement))
            rounds += 1
        }
        assertTrue(rounds >= 2)
        val sealed = fixture.keys().sealedTo
        assertTrue(many.all { (key, _) -> ann.id in sealed.getValue(key.key) }, "Ann holds every key")
    }

    @Test
    fun `a key the caller says it has and then cannot give is not held - a rekey makes a new one and says so`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val first = CollectionKey(collection, fixture.openKey(collection))
        // Ann is granted while the caller has lost the open key's secret: she is sealed nothing.
        assertNotNull(fixture.secrets.remove(first))
        assertEquals(listOf(first), fixture.grant(collection, ann, GrantLevel.View).noSecret)
        // The caller's inventory still names the key; asked for it, it gives nothing, or bytes that do not match.
        for (gives in listOf(null, fixture.fresh())) {
            val says = object : SealingSources by fixture.sources {
                override fun keysWithSecret(): Set<CollectionKey> = fixture.secrets.keys + first

                override fun keySecret(key: CollectionKey): ByteArray? =
                    if (key == first) gives else fixture.secrets[key]
            }
            assertTrue(isRekeyNeeded(fixture.held, says.keysWithSecret()))
            val signed = fixture.hosts.rekey(fixture.held, fixture.host.signer, says)
            val rekeyed = assertIs<Signed.Done<Rekeyed>>(signed)
            val finished = assertNotNull(rekeyed.value.statement, "the key counts as not held: a new one is made")
            val declaration = assertIs<Rekey>(finished.statement).keys.declarations.single()
            assertEquals(collection, declaration.collection)
            val boxes = setOf(Keybox(fixture.acct, setOf(declaration.key)), Keybox(ann.id, setOf(declaration.key)))
            assertEquals(boxes, assertIs<Rekey>(finished.statement).keys.boxes.toSet())
            assertEquals(listOf(first), rekeyed.value.noSecret)
            if (gives == null) continue
            fixture.hostTakes(finished)
            fixture.keep(rekeyed.value.newKeys)
        }
        // Once the inventory no longer names the key, nothing is left to do.
        assertFalse(isRekeyNeeded(fixture.held, fixture.secrets.keys))
    }

    /**
     * The fake cryptography, which throws where a test arms it, and records the random bytes the
     * module draws through it.
     */
    private class FailingCrypto(val inner: FakeCrypto = FakeCrypto()) : NativeAccountCrypto by inner {
        var failHash = false
        var failSeal = false
        val drawn = mutableListOf<ByteArray>()

        override fun sha256(data: ByteArray): ByteArray = if (failHash) error("hash") else inner.sha256(data)

        override fun x25519MlKemSeal(
            labelPrefix: String,
            label: String,
            context: ByteArray,
            publicKey: ByteArray,
            plaintext: ByteArray,
        ): ByteArray = if (failSeal) {
            error("seal")
        } else {
            inner.x25519MlKemSeal(labelPrefix, label, context, publicKey, plaintext)
        }

        override fun randomBytes(size: Int): ByteArray = inner.randomBytes(size).also { drawn += it }
    }

    private fun failing(crypto: FailingCrypto) = HostFixture(codec = HostCodec(crypto, crypto.inner::signingKey))

    private val zero = { bytes: ByteArray -> bytes.all { it == 0.toByte() } }

    @Test
    fun `the writer wipes its own copy of a secret the caller's array as it was also where a check throws`() {
        val crypto = FailingCrypto()
        val fixture = failing(crypto)
        val copies = mutableListOf<ByteArray>()
        var failAfterCopy = false
        val hosts = HostStatementWriter(fixture.primitives) { secret ->
            secret.copyOf().also {
                copies += it
                if (failAfterCopy) crypto.failHash = true
            }
        }
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val first = CollectionKey(collection, fixture.openKey(collection))
        val callers = fixture.secrets.mapValues { it.value.copyOf() }
        val grant = {
            hosts.grant(fixture.held, collection, ann.id, GrantLevel.View, fixture.host.signer, fixture.sources)
        }

        val granted = assertIs<Signed.Done<Granted>>(grant()).value
        assertEquals(listOf(first), granted.sealed)
        assertEquals(1, copies.size)
        assertTrue(zero(copies.single()), "the writer's own copy is wiped once sealed")
        assertContentEquals(callers.getValue(first), fixture.secrets.getValue(first), "the caller's array, as it was")

        // The check of the copy throws, right after it is made: the copy is wiped all the same.
        copies.clear()
        failAfterCopy = true
        assertFailsWith<IllegalStateException> { grant() }
        crypto.failHash = false
        assertEquals(1, copies.size)
        assertTrue(zero(copies.single()), "a copy is wiped from the moment it exists")
        assertContentEquals(callers.getValue(first), fixture.secrets.getValue(first))
    }

    @Test
    fun `a new key's secret is wiped where sealing or signing throws`() {
        val crypto = FailingCrypto()
        val fixture = failing(crypto)
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val granted = fixture.grant(collection, ann, GrantLevel.View)
        val host = fixture.host.signer
        val throwing = PersonSigner(PersonSigningKey { error("sign") }, host.signKey, host.sealKey, host.pqSignKey)
        val drawnWiped = { make: () -> Unit ->
            crypto.drawn.clear()
            assertFailsWith<IllegalStateException> { make() }
            val secrets = crypto.drawn.filter { it.size == 32 }
            assertTrue(secrets.isNotEmpty() && secrets.all(zero), "every secret drawn is wiped")
        }
        // A create whose signing throws.
        drawnWiped { fixture.writer.create(fixture.held, throwing, fixture.genesis) }
        // A revoke, which makes a key: its sealing throws, then its signing.
        val revoke = { signer: PersonSigner ->
            fixture.hosts.revoke(fixture.questions(), granted.statement.statement.id, signer, fixture.sources)
        }
        crypto.failSeal = true
        drawnWiped { revoke(fixture.host.signer) }
        crypto.failSeal = false
        drawnWiped { revoke(throwing) }
        // A rekey that makes a key, the caller having lost the open one's secret: the same.
        fixture.secrets.remove(CollectionKey(collection, fixture.openKey(collection)))
        crypto.failSeal = true
        drawnWiped { fixture.hosts.rekey(fixture.held, fixture.host.signer, fixture.sources) }
        crypto.failSeal = false
        drawnWiped { fixture.hosts.rekey(fixture.held, throwing, fixture.sources) }
    }
}
