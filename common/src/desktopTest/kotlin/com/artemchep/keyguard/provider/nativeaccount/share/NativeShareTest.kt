package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.PersonInCollection
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.SignedRemoval
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSealingSources
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingOptions
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingPlan
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingSubject
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSigned
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.PairingChecksCrypto
import com.artemchep.keyguard.provider.nativeaccount.pairing.count
import com.artemchep.keyguard.provider.nativeaccount.pairing.holds
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.pairing.statementIds
import com.artemchep.keyguard.provider.nativeaccount.pairing.testWrapping
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * A shareable account: made with no collection and one `organization` row; the host's commands
 * signed under the lock; guests invited through flow 2 in memory, and handed the host's
 * statements through the arrival path.
 */
@Suppress("TooManyFunctions") // One function per scenario.
class NativeShareTest {
    private fun SyncDevice.submit(plan: NativeSharingPlan) = signed { signer, database, seed, now ->
        signer.share(database, accountId, plan.name, plan.reviewed.subject, plan.selected, seed, now, {}, plan)
    }

    @Test
    fun `one creation gives different levels to two guests with the same name`() = runBlocking {
        val host = shareableHost()
        val ann = inviteGuest(host, "Alex")
        val ben = inviteGuest(host, "Alex")
        val options = checkNotNull(host.host().sharingOptions(host.accountId, null).bind())
        val plan = options.plan("Family", mapOf(ann.person to GrantLevel.View, ben.person to GrantLevel.Edit))
        assertIs<NativeHostAnswer.Signed>(host.submit(plan))
        val family = host.state().collections.single()
        assertEquals(AccessLevel.View, host.state().accessOf(ann.person, family))
        assertEquals(AccessLevel.Edit, host.state().accessOf(ben.person, family))
        assertEquals("Family", host.database.collectionQueries.getByAccountId(host.accountId).executeAsOne().data_.name)
        for (guest in listOf(ann, ben)) {
            handOver(host, guest)
            assertEquals(host.storedKeys(), guest.storedKeys())
        }
    }

    @Test
    fun `one grant decision covers multiple collections and cannot be replayed or silently downgraded`() = runBlocking {
        val host = shareableHost()
        val ann = inviteGuest(host, "Ann")
        val family = host.createCollection("Family")
        val work = host.createCollection("Work")
        suspend fun options() = checkNotNull(host.host().sharingOptions(host.accountId, ann.person).bind())
        val plan = options().plan(null, mapOf(family to GrantLevel.Edit, work to GrantLevel.View))
        assertIs<NativeHostAnswer.Signed>(host.submit(plan))
        assertEquals(NativeHostAnswer.PlanChanged, host.submit(plan))
        assertFails { options().plan(null, mapOf(family to GrantLevel.View)) }
        assertFails { options().plan(null, mapOf(work to GrantLevel.View)) }
        assertIs<NativeHostAnswer.Signed>(host.submit(options().plan(null, mapOf(work to GrantLevel.Edit))))
        handOver(host, ann)
        assertEquals(host.storedKeys(), ann.storedKeys())
        assertEquals(AccessLevel.Edit, ann.state().accessOf(ann.person, work))
    }

    @Test
    fun `one approval gives several guests an existing collection, each at a level of their own`() = runBlocking {
        val host = shareableHost()
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        val cid = inviteGuest(host, "Cid")
        val family = host.createCollection("Family")
        host.createCollection("Work")
        val view = host.granted(family, ann.person, GrantLevel.View)
        val subject = NativeSharingSubject.Collection(family)
        val options = checkNotNull(host.host().sharingOptions(host.accountId, subject).bind())
        assertEquals("Family", options.subjectName)
        assertNull(options.guest)
        assertEquals(listOf(ann.person, ben.person, cid.person).sorted(), options.rows.map { it.id })
        val rows = options.rows.associateBy { it.id }
        assertEquals(NativeSharingOptions.Row(ann.person, "Ann", AccessLevel.View, setOf(view)), rows[ann.person])
        assertEquals(NativeSharingOptions.Row(ben.person, "Ben"), rows[ben.person])
        // The collection has its name, somebody must be picked, and access is only added.
        assertFails { options.plan("Family", mapOf(ben.person to GrantLevel.View)) }
        assertFails { options.plan(null, emptyMap()) }
        assertFails { options.plan(null, mapOf(ann.person to GrantLevel.View)) }

        val plan = options.plan(null, mapOf(ann.person to GrantLevel.Edit, ben.person to GrantLevel.View))
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(host.submit(plan)).statements.size)
        assertEquals(NativeHostAnswer.PlanChanged, host.submit(plan))
        assertEquals(AccessLevel.Edit, host.state().accessOf(ann.person, family))
        assertEquals(AccessLevel.View, host.state().accessOf(ben.person, family))
        assertNull(host.state().accessOf(cid.person, family))
        val keys = host.storedKeys().filter { it.collection == family }.toSet()
        listOf(ann, ben, cid).forEach { handOver(host, it) }
        assertEquals(listOf(keys, keys, emptySet()), listOf(ann, ben, cid).map { it.storedKeys() })
        assertEquals(1, ben.database.collectionQueries.getByAccountId(ben.accountId).executeAsList().size)
    }

    @Test
    fun `a plan for an existing collection signs nothing once it is renamed, granted, or gone`() = runBlocking {
        val host = shareableHost()
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        val family = host.createCollection("Family")
        val subject = NativeSharingSubject.Collection(family)
        suspend fun options() = host.host().sharingOptions(host.accountId, subject).bind()
        suspend fun plan() = checkNotNull(options()).plan(null, mapOf(ben.person to GrantLevel.Edit))
        val statements = { host.locked { host.store().statements().statements.keys } }

        val named = plan()
        host.saved(NativeChange.CollectionName(family.toString(), "Relatives"))
        assertEquals(NativeHostAnswer.PlanChanged, host.submit(named))
        // What another guest is given changes nothing of this plan; what Ben is given does.
        val granted = plan()
        host.granted(family, ann.person, GrantLevel.View)
        assertTrue(checkNotNull(options()).rows.any { it.access == AccessLevel.View })
        host.granted(family, ben.person, GrantLevel.View)
        var before = statements()
        assertEquals(NativeHostAnswer.PlanChanged, host.submit(granted))
        assertEquals(before, statements())

        // A grant that is refused takes the ones before it back.
        val selected = mapOf(ann.person to GrantLevel.Edit, host.person to GrantLevel.Edit)
        val refused = host.signed { signer, db, seed, now ->
            signer.share(db, host.accountId, null, subject, selected, seed, now, {})
        }
        assertEquals(NativeHostAnswer.Refused(StatementRefusal.IsHost), refused)
        assertEquals(before, statements())
        assertEquals(AccessLevel.View, host.state().accessOf(ann.person, family))

        val late = plan()
        host.hostDelete(family)
        before = statements()
        assertEquals(NativeHostAnswer.PlanChanged, host.submit(late))
        assertEquals(before, statements())
        assertNull(options())
        assertNull(host.host().sharingOptions(host.accountId, NativeSharingSubject.Collection(ann.person)).bind())
        assertNull(ann.host().sharingOptions(ann.accountId, subject).bind())
    }

    @Test
    fun `a renamed recipient invalidates review and an invalid grant rolls back the creation and key`() = runBlocking {
        val host = shareableHost()
        val ann = inviteGuest(host, "Ann")
        val options = checkNotNull(host.host().sharingOptions(host.accountId, null).bind())
        val plan = options.plan("Family", mapOf(ann.person to GrantLevel.Edit))
        assertIs<NativeHostAnswer.Signed>(host.rename(ann.person, "Alex"))
        assertEquals(NativeHostAnswer.PlanChanged, host.submit(plan))
        val answer = host.signed { signer, db, seed, now ->
            val toHost = mapOf(host.person to GrantLevel.Edit)
            signer.share(db, host.accountId, "Family", NativeSharingSubject.NewCollection, toHost, seed, now, {})
        }
        assertIs<NativeHostAnswer.Refused>(answer)
        assertTrue(host.state().collections.isEmpty())
        assertTrue(host.storedKeys().isEmpty())
        assertTrue(host.database.collectionQueries.getByAccountId(host.accountId).executeAsList().isEmpty())
    }

    @Test
    fun `a shareable account is made with its genesis, one organization row and no collection`() {
        val host = shareableHost()
        assertEquals(NativeAccountToken.Type.Shareable, host.token.type)
        val kinds = host.rows("SELECT kind FROM nativeStatement WHERE accountId = ? ORDER BY kind", 1)
        assertEquals(listOf("deviceAdd", "genesis"), kinds)
        val genesis = host.locked { host.store().statementBytes(host.person) }
        val fields = (Statements(host.primitives).read(checkNotNull(genesis)) as Read.Ok).value.fields.kind
        assertEquals(AccountType.Shareable, assertIs<GenesisFields>(fields).type)

        val organization = host.database.organizationQueries.getByAccountId(host.accountId).executeAsList().single()
        assertEquals(host.token.account, organization.organizationId)
        assertEquals(HOST_NAME, organization.data_.name)
        assertEquals(emptyList(), host.database.collectionQueries.getByAccountId(host.accountId).executeAsList())
        assertEquals(emptySet(), host.storedKeys())
        host.checkAgainstRebuild()
    }

    @Test
    fun `a private account has no organization row, and its collection and items name none`() {
        val device = firstDevice()
        assertEquals(NativeAccountToken.Type.Private, device.token.type)
        assertEquals(emptyList(), device.database.organizationQueries.getByAccountId(device.accountId).executeAsList())
        val kinds = device.rows("SELECT kind FROM nativeStatement WHERE accountId = ? ORDER BY kind", 1)
        assertEquals(listOf("create", "deviceAdd", "genesis"), kinds)
        val row = noteRow("Mine")
        device.saved(NativeChange.NewItem(row))
        assertNull(checkNotNull(device.cipher(row.cipherId)).data_.organizationId)
        val collection = device.database.collectionQueries.getByAccountId(device.accountId).executeAsList().single()
        assertNull(collection.data_.organizationId)
        assertFalse(collection.data_.readOnly)
        device.assertHoldsWhatKeyStateSays()
    }

    @Test
    fun `the host makes two collections, names them, and writes an item into each`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val work = host.createCollection("Work")
        val rows = host.database.collectionQueries.getByAccountId(host.accountId).executeAsList()
            .associateBy { it.collectionId }
        assertEquals(setOf(family.toString(), work.toString()), rows.keys)
        assertEquals("Family", rows.getValue(family.toString()).data_.name)
        assertEquals("Work", rows.getValue(work.toString()).data_.name)
        rows.values.forEach { row ->
            assertFalse(row.data_.readOnly)
            assertEquals(host.token.account, row.data_.organizationId)
        }
        // The first key of each, sealed to the host in its `create`, is stored as the statement is taken.
        assertEquals(setOf(family, work), host.storedKeys().map { it.collection }.toSet())
        host.assertHoldsWhatKeyStateSays()

        val one = noteRow("In the family")
        val two = noteRow("At work")
        host.saved(NativeChange.NewItem(one, family.toString()))
        host.saved(NativeChange.NewItem(two, work.toString()))
        val first = checkNotNull(host.cipher(one.cipherId)).data_
        assertEquals(setOf(family.toString()), first.collectionIds)
        assertEquals(host.token.account, first.organizationId)
        assertEquals(setOf(work.toString()), checkNotNull(host.cipher(two.cipherId)).data_.collectionIds)
        // A new item that names no collection, where two may be written to, is refused.
        assertEquals(
            NativeSaveAnswer.Refused(NativeRefusal.CollectionNotNamed),
            host.save(NativeChange.NewItem(noteRow("Where?"))),
        )
        host.checkAgainstRebuild()
    }

    @Test
    fun `a grant of edit counts, opens for the guest and for nobody else, and the host holds what KeyState says`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        val granted = assertIs<NativeHostAnswer.Signed>(host.grant(family, ann.person, GrantLevel.Edit))
        val grant = assertIs<Grant>(host.state().counting[granted.statements.single()])
        assertEquals(ann.person, grant.person)
        assertEquals(AccessLevel.Edit, host.state().access[PersonInCollection(ann.person, family)])
        val key = host.storedKeys().single()
        assertEquals(setOf(key.key), grant.keys.boxes.single { it.person == ann.person }.keys)
        assertEquals(listOf(ann.person), grant.keys.boxes.map { it.person })
        host.assertHoldsWhatKeyStateSays()

        handOver(host, ann)
        handOver(host, ben)
        assertEquals(setOf(key), ann.storedKeys())
        ann.assertHoldsWhatKeyStateSays()
        // Ben has no access: nothing of the collection opens on his device, and it has no row.
        assertEquals(emptySet(), ben.storedKeys())
        assertEquals(emptyList(), ben.database.collectionQueries.getByAccountId(ben.accountId).executeAsList())
    }

    @Test
    fun `on a guest's device edit is writable and an entry under the grant, view is read-only and refused whole`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        val edit = host.granted(family, ann.person, GrantLevel.Edit)
        assertIs<NativeHostAnswer.Signed>(host.grant(family, ben.person, GrantLevel.View))
        handOver(host, ann)
        handOver(host, ben)

        val annRow = ann.database.collectionQueries.getByAccountId(ann.accountId).executeAsList().single()
        assertEquals(family.toString(), annRow.collectionId)
        assertFalse(annRow.data_.readOnly)
        assertEquals(host.token.account, annRow.data_.organizationId)
        val benRow = ben.database.collectionQueries.getByAccountId(ben.accountId).executeAsList().single()
        assertTrue(benRow.data_.readOnly)

        val row = noteRow("From Ann")
        val saved = ann.saved(NativeChange.NewItem(row, family.toString()))
        val headers = ann.locked { ann.store().heldHeaders() }.filter { it.header.id in saved.entries }
        assertTrue(headers.isNotEmpty())
        headers.filter { it.header.change.item != ann.person }.forEach { held ->
            assertEquals(edit, held.header.auth, "An entry of a guest is under their grant.")
            assertEquals(ann.device, held.header.device)
        }
        handOver(ann, host)
        assertEquals("From Ann", checkNotNull(host.cipher(row.cipherId)).data_.name)

        val entries = ben.rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1)
        val byBen = ben.save(NativeChange.NewItem(noteRow("From Ben"), family.toString()))
        val refused = assertIs<NativeSaveAnswer.Refused>(byBen)
        assertEquals(NativeRefusal.NoEdit, refused.reason)
        assertEquals(entries, ben.rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1))
    }

    @Test
    fun `a guest's device signs none of the host's commands`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        assertIs<NativeHostAnswer.Signed>(host.grant(family, ann.person, GrantLevel.Edit))
        handOver(host, ann)
        val before = ann.rows("SELECT hex(statementId) FROM nativeStatement WHERE accountId = ? ORDER BY 1", 1)
        val notHost = NativeHostAnswer.Refused(StatementRefusal.NotHost)
        val created = ann.signed { s, db, seed, now -> s.createCollection(db, ann.accountId, "Mine", seed, now) }
        assertEquals(notHost, created)
        assertEquals(notHost, ann.grant(family, ben.person, GrantLevel.View))
        assertEquals(notHost, ann.rename(ben.person, "Benjamin"))
        assertEquals(notHost, ann.rekey())
        assertFalse(ann.isRekeyNeeded())
        assertEquals(before, ann.rows("SELECT hex(statementId) FROM nativeStatement WHERE accountId = ? ORDER BY 1", 1))
        // The private account of a device signs none of a shareable account's kinds.
        val private = firstDevice()
        assertEquals(
            NativeHostAnswer.Refused(StatementRefusal.PrivateAccount),
            private.rename(private.person, "Me again"),
        )
    }

    @Test
    fun `a grant after a revoke seals the older keys too`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        val first = host.storedKeys().single()
        val grant = host.granted(family, ann.person, GrantLevel.Edit)
        // The host revokes Ann's grant: the `revoke` declares a new key, and the first one closes.
        host.signByModule { store, sources ->
            val writer = HostStatementWriter(host.primitives)
            val removal = signedRemoval(writer.remove(store, RemovalTarget.Revoke(grant), host.signer(), sources))
            NativeSigned(removal.statement, removal.newKeys)
        }
        val keys = host.storedKeys()
        assertEquals(2, keys.size)
        host.assertHoldsWhatKeyStateSays()

        val granted = assertIs<NativeHostAnswer.Signed>(host.grant(family, ben.person, GrantLevel.View))
        val toBen = assertIs<Grant>(host.state().counting[granted.statements.single()])
        assertEquals(keys.map { it.key }.toSet(), toBen.keys.boxes.single().keys)
        assertTrue(first.key in toBen.keys.boxes.single().keys)
        handOver(host, ben)
        assertEquals(keys, ben.storedKeys())
        ben.assertHoldsWhatKeyStateSays()
    }

    @Test
    fun `a collection a removal left with no open key is renewed by a rekey, and a later grant seals both keys`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val work = host.createCollection("Work")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        val cid = inviteGuest(host, "Cid")
        assertIs<NativeHostAnswer.Signed>(host.grant(work, ann.person, GrantLevel.Edit))
        val workFirst = host.storedKeys().single { it.collection == work }
        removeWithoutKnowing(host, removed = ben.person, unknown = work)
        // The removal closed Work's first key and declared none for it: the module asks for a rekey.
        assertTrue(host.isRekeyNeeded())
        host.assertHoldsWhatKeyStateSays()

        val rekeyed = assertIs<NativeHostAnswer.Signed>(host.rekey())
        assertTrue(rekeyed.statements.isNotEmpty())
        rekeyed.statements.forEach { assertIs<Rekey>(host.state().counting[it]) }
        assertFalse(host.isRekeyNeeded())
        // The new key of Work, declared by the rekey and sealed to the host, is stored as it is taken.
        val workKeys = host.storedKeys().filter { it.collection == work }.toSet()
        assertEquals(2, workKeys.size)
        host.assertHoldsWhatKeyStateSays()
        // Nothing more to do: a rekey signs nothing.
        assertEquals(0, assertIs<NativeHostAnswer.Signed>(host.rekey()).statements.size)

        val granted = assertIs<NativeHostAnswer.Signed>(host.grant(work, cid.person, GrantLevel.View))
        val toCid = assertIs<Grant>(host.state().counting[granted.statements.single()])
        val sealed = toCid.keys.boxes.single().keys
        assertEquals(workKeys.map { it.key }.toSet(), sealed)
        assertTrue(workFirst.key in sealed)
        handOver(host, ann)
        handOver(host, cid)
        assertEquals(workKeys, ann.storedKeys().filter { it.collection == work }.toSet())
        assertEquals(workKeys, cid.storedKeys())
        listOf(ann, cid).forEach { it.assertHoldsWhatKeyStateSays() }
        assertTrue(family !in cid.storedKeys().map { it.collection })
    }

    @Test
    fun `a grant signs, after it, the rekey statements the module asks for`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val work = host.createCollection("Work")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        removeWithoutKnowing(host, removed = ben.person, unknown = work)
        assertTrue(host.isRekeyNeeded())

        val granted = assertIs<NativeHostAnswer.Signed>(host.grant(family, ann.person, GrantLevel.Edit))
        assertIs<Grant>(host.state().counting[granted.statements.first()])
        val after = granted.statements.drop(1)
        assertTrue(after.isNotEmpty(), "The grant signs the rekey statements after it.")
        after.forEach { assertIs<Rekey>(host.state().counting[it]) }
        assertFalse(host.isRekeyNeeded())
        host.assertHoldsWhatKeyStateSays()
    }

    @Test
    fun `a grant whose rekey statements do not end within the bound is refused and signs nothing`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val work = host.createCollection("Work")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        removeWithoutKnowing(host, removed = ben.person, unknown = work)
        assertTrue(host.isRekeyNeeded())
        val before = host.statementIds()
        val keys = host.storedKeys()
        // A bound of none: the module's first ask for a rekey is past it.
        val bounded = NativeHostSigner(testNativeCrypto, rekeyLimit = 0)
        val answer = host.signed { _, database, seed, now ->
            bounded.grant(database, host.accountId, family, ann.person, GrantLevel.Edit, seed, now)
        }
        assertEquals(NativeHostAnswer.Refused(null), answer)
        // Rolled back as a refusal is: no grant, no rekey, no key.
        assertEquals(before, host.statementIds())
        assertEquals(keys, host.storedKeys())
        assertTrue(host.isRekeyNeeded())
        // With room for the one rekey it needs, the same grant signs.
        val once = NativeHostSigner(testNativeCrypto, rekeyLimit = 1)
        val signed = host.signed { _, database, seed, now ->
            once.grant(database, host.accountId, family, ann.person, GrantLevel.Edit, seed, now)
        }
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(signed).statements.size)
        assertFalse(host.isRekeyNeeded())
    }

    @Test
    fun `a guest adds a second device by the pairing that exists, and it holds the person's keys`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val ann = inviteGuest(host, "Ann")
        assertIs<NativeHostAnswer.Signed>(host.grant(family, ann.person, GrantLevel.Edit))
        handOver(host, ann)
        val second = pairDevice(ann, "Ann's second")
        assertEquals(ann.person, second.person)
        assertEquals(NativeAccountToken.Type.Shareable, second.token.type)
        assertEquals(ann.storedKeys(), second.storedKeys())
        assertEquals(setOf(family), second.storedKeys().map { it.collection }.toSet())
        second.assertHoldsWhatKeyStateSays()
        val row = second.database.collectionQueries.getByAccountId(second.accountId).executeAsList().single()
        assertFalse(row.data_.readOnly)
    }

    @Test
    fun `the people of the account, on the host and on a guest, and as they change`() = runBlocking {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val ann = inviteGuest(host, "Ann")
        val ben = inviteGuest(host, "Ben")
        val grant = host.granted(family, ann.person, GrantLevel.Edit)

        val onHost = NativeAccountPeople(host.manager, testNativeCrypto)
        val people = onHost.people(host.accountId).first()
        assertEquals(host.person, people.first().id, "The host comes first.")
        assertEquals(setOf(host.person, ann.person, ben.person), people.map { it.id }.toSet())
        val hostPerson = people.single { it.isHost }
        assertEquals(HOST_NAME, hostPerson.name)
        assertTrue(hostPerson.isOwn && hostPerson.active)
        assertEquals(listOf(host.device), hostPerson.devices.map { it.id })
        val annPerson = people.single { it.id == ann.person }
        assertEquals("Ann", annPerson.name)
        assertFalse(annPerson.isHost || annPerson.isOwn)
        assertEquals(listOf(ann.device), annPerson.devices.filter { it.active }.map { it.id })
        assertEquals(listOf(grant to true), annPerson.grants.map { it.id to it.live })
        assertEquals(GrantLevel.Edit, annPerson.grants.single().level)
        assertEquals(family, annPerson.grants.single().collection)
        assertEquals("Ben", people.single { it.id == ben.person }.name)

        // On Ann's device, just joined: her own name, and none of the host's yet.
        val onAnn = NativeAccountPeople(ann.manager, testNativeCrypto)
        val joined = onAnn.people(ann.accountId).first()
        assertEquals("Ann", joined.single { it.isOwn }.name)
        assertNull(joined.single { it.isHost }.name)
        // Handed what the host's device holds, she holds the host's name, and still not Ben's.
        handOver(host, ann)
        val handed = withTimeout(10.seconds) {
            onAnn.people(ann.accountId).first { list -> list.single { it.isHost }.name == HOST_NAME }
        }
        assertEquals(setOf(host.person, ann.person, ben.person), handed.map { it.id }.toSet())
        assertNull(handed.single { it.id == ben.person }.name)

        // A rename on the host shows there, and on Ann's device once handed.
        assertIs<NativeHostAnswer.Signed>(host.rename(ann.person, "Ann B."))
        withTimeout(10.seconds) { onHost.people(host.accountId).first { list -> list.any { it.name == "Ann B." } } }
        handOver(host, ann)
        withTimeout(10.seconds) {
            onAnn.people(ann.accountId).first { list -> list.single { it.isOwn }.name == "Ann B." }
        }
        Unit
    }

    @Test
    fun `every device of the account shows each device's label and platform, where they are fit to show`() =
        runBlocking {
            val host = shareableHost()
            val ann = inviteGuest(host, "Ann", label = "Ann's phone", platform = "android")
            // A label with a control character and a platform that is not printable ASCII show as none.
            val ben = inviteGuest(host, "Ben", label = "Ben\u0007", platform = "tablet\u00e9")
            handOver(host, ann)

            listOf(host, ann).forEach { device ->
                val people = NativeAccountPeople(device.manager, testNativeCrypto).people(device.accountId).first()
                val devices = people.flatMap { it.devices }.associateBy { it.id }
                val annDevice = devices.getValue(ann.device)
                assertEquals("Ann's phone" to "android", annDevice.label to annDevice.platform, "$device")
                val benDevice = devices.getValue(ben.device)
                assertEquals(null to null, benDevice.label to benDevice.platform, "$device")
                // The host's device was made with neither.
                val hostDevice = devices.getValue(host.device)
                assertEquals(null to null, hostDevice.label to hostDevice.platform, "$device")
            }
        }

    @Test
    fun `one collector of the people that stays sees a rename and a grant arrive`() = runBlocking {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val ann = inviteGuest(host, "Ann")
        val seen = MutableStateFlow<List<NativePerson>?>(null)
        val collector = launch(Dispatchers.Default) {
            NativeAccountPeople(host.manager, testNativeCrypto).people(host.accountId).collect { seen.value = it }
        }
        // The host's commands, with no check by a rebuild after them: the test database has one
        // connection, which a check's rolled-back transaction must not share with the collector's read.
        val keys = host.personKeys()
        val signer = NativeHostSigner(testNativeCrypto)
        try {
            val first = withTimeout(10.seconds) { seen.filterNotNull().first() }
            assertEquals("Ann", first.single { it.id == ann.person }.name)
            assertIs<NativeHostAnswer.Signed>(
                host.locked { signer.rename(it, host.accountId, ann.person, "Ann B.", keys.signingSeed, host.now) },
            )
            withTimeout(10.seconds) {
                seen.first { list -> list?.single { it.id == ann.person }?.name == "Ann B." }
            }
            val grant = assertIs<NativeHostAnswer.Signed>(
                host.locked {
                    signer.grant(it, host.accountId, family, ann.person, GrantLevel.View, keys.signingSeed, host.now)
                },
            ).statements.first()
            val granted = withTimeout(10.seconds) {
                seen.filterNotNull().first { list -> list.single { it.id == ann.person }.grants.isNotEmpty() }
            }
            assertEquals(listOf(grant), granted.single { it.id == ann.person }.grants.map { it.id })
            assertEquals("Ann B.", granted.single { it.id == ann.person }.name)
        } finally {
            collector.cancel()
            keys.signingSeed.fill(0)
            keys.sealingSecret.fill(0)
        }
    }

    @Test
    fun `a host's command with the app password signs for the state under the lock, a wrong one signs nothing`() =
        runBlocking {
            val host = showingDevice("H", type = AccountType.Shareable)
            val family = host.createCollection("Family")
            val ann = inviteGuest(host, "Ann")
            var between: (() -> Unit)? = null
            // The command's own change runs a test's hook first: after the seed was opened, before the lock.
            val db = object : VaultDatabaseManager by host.manager {
                override fun <T> mutate(
                    tag: String,
                    block: suspend (Database) -> T,
                ) = ioEffect {
                    between?.also { between = null }?.invoke()
                    host.manager.mutate(tag, block).bind()
                }
            }
            val commands = NativeHostStatements(
                db = db,
                crypto = testNativeCrypto,
                wrapping = testWrapping,
                clock = host.clock,
                blobs = testNativeBlobStore(host.manager),
                sessions = host.sessions,
            )
            val before = host.statementIds()
            val wrong = commands.grant(host.accountId, family, ann.person, GrantLevel.Edit, "wrong").bind()
            assertEquals(NativeHostAnswer.WrongPassword, wrong)
            assertEquals(before, host.statementIds())

            // Between the opening of the seed and the lock, the state changes: a rename is taken.
            var renamed: Id? = null
            between = {
                renamed = assertIs<NativeHostAnswer.Signed>(host.rename(ann.person, "Ann B.")).statements.single()
            }
            val signed = assertIs<NativeHostAnswer.Signed>(
                commands.grant(host.accountId, family, ann.person, GrantLevel.Edit, PASSWORD_A).bind(),
            )
            val rename = checkNotNull(renamed)
            val grant = signed.statements.first()
            assertEquals(before + rename + grant, host.statementIds())
            val codec = Statements(host.primitives)
            val read = { id: Id ->
                (codec.read(checkNotNull(host.locked { host.store().statementBytes(id) })) as Read.Ok).value
            }
            // The grant follows the rename in the host's chain: it was made for the state under the lock.
            assertEquals(read(rename).fields.common.n + 1u, read(grant).fields.common.n)
            assertIs<Grant>(host.state().counting[grant])
            host.checkAgainstRebuild()
        }

    @Test
    fun `a statement of a later format among an invitation's is left out, and the account is installed`() {
        val host = shareableHost()
        val later = PublicBytes(LATER)
        assertEquals(Read.Waits, Statements(host.primitives).read(LATER))
        val checks = PairingChecksCrypto()
        val install = NativeDeviceEnrolment(checks, testWrapping)
        val ann = inviteGuest(host, "Ann", installWith = install) { joined ->
            // Before the personAdd, as one more of the account's statements.
            val statements = joined.statements.dropLast(1) + later + joined.statements.last()
            PairingEnd.JoinedAsGuest(
                joined.account,
                joined.type,
                joined.person,
                statements,
                joined.nameRecord,
                joined.deviceAdd,
                joined.recoveryBox,
            )
        }
        assertEquals(host.statementIds(), ann.statementIds())
        assertTrue(ann.state().isActiveDeviceOf(ann.device, ann.person))
        // This rebuilt list has no pairing checks. Installation verifies the history itself.
        assertEquals(listOf(1, 1), checks.checksOf(host, host.device))
        assertEquals(listOf(1), checks.checksOf(host, ann.person))
        assertFalse(ann.driver.holds(LATER))
        assertEquals(1uL, ann.database.nativeAccountToken(ann.accountId)?.format)
        ann.checkAgainstRebuild()
    }

    @Test
    fun `an invitation's history without the person's personAdd installs nothing`() {
        val host = shareableHost()
        val driver = openDriver()
        assertFails {
            inviteGuest(host, "Ann", driver) { joined ->
                PairingEnd.JoinedAsGuest(
                    joined.account,
                    joined.type,
                    joined.person,
                    joined.statements.dropLast(1),
                    joined.nameRecord,
                    joined.deviceAdd,
                    joined.recoveryBox,
                )
            }
        }
        assertEquals(0L, driver.count("account"))
        assertEquals(0L, driver.count("nativeStatement"))
    }

    @Test
    fun `the sealing sources wipe every secret they handed out`() {
        val host = shareableHost()
        val family = host.createCollection("Family")
        val handed = host.locked {
            val store = host.store()
            NativeSealingSources(store).use { sources ->
                val key = sources.keysWithSecret().single { it.collection == family }
                val secret = checkNotNull(sources.keySecret(key))
                assertTrue(secret.any { it != 0.toByte() })
                secret
            }
        }
        assertTrue(handed.all { it == 0.toByte() })
    }

    /**
     * The host's `personRemove` of [removed], signed from a state that lacks the `create` of
     * [unknown], as a second device of the host that has not seen it yet would sign: it closes
     * every old key of [unknown] and declares no new one for it.
     */
    private fun removeWithoutKnowing(
        host: SyncDevice,
        removed: Id,
        unknown: Id,
    ) {
        host.signByModule { store, sources ->
            val questions = object : GiveQuestions by store {
                override fun statements() = store.statements().let { held ->
                    held.copy(statements = held.statements - unknown)
                }
            }
            val writer = HostStatementWriter(host.primitives)
            val removal = signedRemoval(
                writer.remove(questions, RemovalTarget.PersonRemove(removed), host.signer(), sources),
            )
            NativeSigned(removal.statement, removal.newKeys)
        }
    }

    private fun signedRemoval(signed: Signed<SignedRemoval>): SignedRemoval =
        assertIs<Signed.Done<SignedRemoval>>(signed, "$signed").value
}

/** A statement of a later format: the codec keeps it waiting. */
private val LATER = "8245a20102022040".hexToByteArray()

/** The host's name in the accounts of the tests, as `newTestNativeAccount` names its person. */
private const val HOST_NAME = "Me"

/** `true` where the module asks [this] device for a `rekey`: the question asked with no password. */
private fun SyncDevice.isRekeyNeeded(): Boolean = locked {
    NativeHostSigner(testNativeCrypto).isRekeyNeeded(it, accountId)
}

/** [this] host grants [level] on [collection] to [to]; the id of the one `grant`. */
private fun SyncDevice.granted(
    collection: Id,
    to: Id,
    level: GrantLevel,
): Id = assertIs<NativeHostAnswer.Signed>(grant(collection, to, level)).statements.single()
