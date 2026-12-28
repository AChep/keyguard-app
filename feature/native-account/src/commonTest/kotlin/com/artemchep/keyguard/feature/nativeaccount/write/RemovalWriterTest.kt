package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceCutFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonRemoveFields
import com.artemchep.keyguard.feature.nativeaccount.codec.RevokeFields
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `revoke`, `personRemove` and `deviceCut`: their cut-offs, keys and `last`, made as bytes and judged by the rules. */
class RemovalWriterTest {
    /** A host, a collection Ann edits with two devices and Ben views, and a second collection Ann edits. */
    private class Household {
        val fixture = HostFixture()
        val collection = fixture.create()
        val second = fixture.create()
        val ann = fixture.guest("Ann")
        val ben = fixture.guest("Ben")
        val annPhone = fixture.device(ann)
        val annLaptop = fixture.device(ann)
        val benPhone = fixture.device(ben)
        val annGrant = fixture.grant(collection, ann).statement.statement.id
        val benGrant = fixture.grant(collection, ben, GrantLevel.View).statement.statement.id
        val annSecond = fixture.grant(second, ann).statement.statement.id
        val key = fixture.openKey(collection)
        val secondKey = fixture.openKey(second)

        // Ann's phone: three entries under her grant, and one under the second collection's.
        val phone = fixture.chain(annPhone, annGrant, key, 3)
        val laptop = fixture.chain(annLaptop, annGrant, key, 1)
        val phoneSecond = fixture.chain(annPhone, annSecond, secondKey, 2)

        init {
            fixture.hold(phone + laptop + phoneSecond)
        }

        fun verdict(entry: EntryHeader): EntryVerdict? = fixture.answers().headers.verdicts[entry.id]
    }

    @Test
    fun `a revoke names every chain under the grant makes a new key sealed to the host and to those with access`() {
        val house = Household()
        val fixture = house.fixture
        val plan = fixture.hosts.planRevoke(fixture.questions(), house.annGrant).ready()
        assertEquals(
            listOf(
                CutOffPlan(
                    ChainId(house.annPhone.id, house.annGrant),
                    listOf(house.phone[2].id),
                    listOf(house.phone[1].id, house.phone[0].id).sorted(),
                ),
                CutOffPlan(ChainId(house.annLaptop.id, house.annGrant), listOf(house.laptop[0].id), emptyList()),
            ).sortedWith(compareBy(CHAIN_ORDER) { it.chain }),
            plan.cuts,
        )
        assertTrue(plan.leftOut.isEmpty)
        assertTrue(plan.last.isEmpty())

        val removal = fixture.remove(RemovalTarget.Revoke(house.annGrant))
        assertEquals(plan, removal.plan, "it signs the plan of the state it is handed, the same state here")
        val revoke = assertIs<Revoke>(removal.statement.statement)
        val read = fixture.codec.statements.read(removal.statement.bytes).ok().fields.kind as RevokeFields
        assertEquals(plan.cuts.map { it.toFields() }, read.cuts)
        assertTrue(removal.statement.bytes.size <= REMOVAL_LIMIT)

        // One new key, of the collection, following nothing; sealed to the host and Ben, who views.
        val newest = removal.newKeys.single()
        assertEquals(house.collection, newest.collection)
        val declaration = revoke.keys.declarations.single()
        assertEquals(house.collection, declaration.collection)
        assertEquals(newest.key.id, declaration.key)
        assertEquals(emptySet(), declaration.after)
        assertEquals(setOf(fixture.acct, house.ben.id), revoke.keys.boxes.map { it.person }.toSet())
        for (person in listOf(fixture.host, house.ben)) {
            val opened = fixture.opened(revoke.id, person).single()
            assertEquals(newest.key.id, opened.id)
            assertContentEquals(newest.key.secret, opened.secret)
        }
        assertTrue(fixture.openedByAnyone(revoke.id, house.ann).isEmpty(), "Ann opens no box of the new key")

        // On a device that holds it, the old key is closed and the new one open; Ann's entries inside count.
        val keys = fixture.keys()
        assertTrue(CollectionKey(house.collection, house.key) in keys.closed)
        assertFalse(CollectionKey(house.collection, newest.key.id) in keys.closed)
        assertTrue(house.phone.all { house.verdict(it) == EntryVerdict.Counts })
        // An entry outside the cut-off is void: one more of the phone after the named end.
        val later = fixture.entry(house.annPhone, house.annGrant, house.key, house.phone.last())
        fixture.hold(listOf(later))
        assertEquals(EntryVerdict.Void, house.verdict(later))
        // The second collection's chain is not under that grant: not covered.
        assertTrue(house.phoneSecond.all { house.verdict(it) == EntryVerdict.Counts })
    }

    @Test
    fun `a revoke where the person keeps another grant still makes a key and seals it to them too`() {
        val house = Household()
        val fixture = house.fixture
        val view = fixture.grant(house.collection, house.ann, GrantLevel.View).statement.statement.id
        val removal = fixture.remove(RemovalTarget.Revoke(house.annGrant))
        val revoke = assertIs<Revoke>(removal.statement.statement)
        assertEquals(setOf(fixture.acct, house.ann.id, house.ben.id), revoke.keys.boxes.map { it.person }.toSet())
        assertEquals(listOf(removal.newKeys.single().key.id), fixture.opened(revoke.id, house.ann).map { it.id })
        // The edit grant's chains are cut; the view grant writes nothing.
        assertEquals(setOf(house.annPhone.id, house.annLaptop.id), removal.plan.cuts.map { it.chain.device }.toSet())
        assertTrue(view != house.annGrant)
    }

    @Test
    fun `a personRemove names last every chain of every device of the person and a new key for every collection`() {
        val house = Household()
        val fixture = house.fixture
        val third = fixture.create()
        val removal = fixture.remove(RemovalTarget.PersonRemove(house.ann.id))
        val remove = assertIs<PersonRemove>(removal.statement.statement)
        assertEquals(setOf(house.annPhone.id, house.annLaptop.id), remove.last)
        assertEquals(
            setOf(
                ChainId(house.annPhone.id, house.annGrant),
                ChainId(house.annLaptop.id, house.annGrant),
                ChainId(house.annPhone.id, house.annSecond),
            ),
            remove.cuts.keys,
        )
        val read = fixture.codec.statements.read(removal.statement.bytes).ok().fields.kind as PersonRemoveFields
        assertEquals(remove.last.sorted(), read.last)
        // A new key for each collection that exists, the third that nobody else reads included.
        val declared = remove.keys.declarations.map { it.collection }.toSet()
        assertEquals(setOf(house.collection, house.second, third), declared)
        assertTrue(remove.keys.declarations.all { it.after.isEmpty() })
        val boxes = remove.keys.boxes.associate { it.person to it.keys }
        assertEquals(setOf(fixture.acct, house.ben.id), boxes.keys, "never the removed person")
        val byCollection = removal.newKeys.associate { it.collection to it.key.id }
        assertEquals(byCollection.values.toSet(), boxes.getValue(fixture.acct))
        assertEquals(setOf(byCollection.getValue(house.collection)), boxes.getValue(house.ben.id))
        val bens = fixture.opened(remove.id, house.ben).map { it.id }.toSet()
        assertEquals(setOf(byCollection.getValue(house.collection)), bens)
        assertTrue(fixture.openedByAnyone(remove.id, house.ann).isEmpty())

        // Every old key closed, every new one open; Ann's devices stop, and what the cut-offs name still counts.
        val keys = fixture.keys()
        assertTrue(CollectionKey(house.collection, house.key) in keys.closed)
        assertTrue(CollectionKey(house.second, house.secondKey) in keys.closed)
        assertTrue(byCollection.all { (collection, key) -> CollectionKey(collection, key) !in keys.closed })
        assertFalse(fixture.state().isActive(house.annPhone.id))
        assertTrue((house.phone + house.laptop + house.phoneSecond).all { house.verdict(it) == EntryVerdict.Counts })
        // A later key's `after` names it once, in the statement's `after`.
        val next = fixture.remove(RemovalTarget.Revoke(house.benGrant))
        assertEquals(setOf(remove.id), assertIs<Revoke>(next.statement.statement).keys.declarations.single().after)
    }

    @Test
    fun `a deviceCut names every chain of the device and carries no key in a private account too`() {
        val house = Household()
        val fixture = house.fixture
        val removal = fixture.remove(RemovalTarget.DeviceCut(house.annPhone.id))
        val cut = assertIs<DeviceCut>(removal.statement.statement)
        val chains = setOf(ChainId(house.annPhone.id, house.annGrant), ChainId(house.annPhone.id, house.annSecond))
        assertEquals(chains, cut.cuts.keys)
        assertTrue(removal.newKeys.isEmpty() && removal.plan.keys.isEmpty)
        assertIs<DeviceCutFields>(fixture.codec.statements.read(removal.statement.bytes).ok().fields.kind)
        assertFalse(fixture.state().isActive(house.annPhone.id))
        assertTrue(fixture.state().isActive(house.annLaptop.id))

        // In a private account: the host cuts its own second device; its private part's chain is never covered.
        val private = HostFixture(AccountType.Private)
        val collection = private.create()
        val key = private.openKey(collection)
        val other = private.secondHostDevice()
        val device = private.holdings.statements.getValue(checkNotNull(other.device)) as DeviceAdd
        val written = private.chain(device, collection, key, 2)
        val own = private.entry(device, private.acct, KeyRef.OfPrivatePart(private.acct))
        private.hold(written + own)
        assertEquals(EntryVerdict.Counts, private.answers().headers.verdicts[own.id])
        val privateCut = private.remove(RemovalTarget.DeviceCut(device.id))
        assertEquals(listOf(ChainId(device.id, collection)), privateCut.plan.cuts.map { it.chain })
        assertEquals(EntryVerdict.Counts, private.answers().headers.verdicts[own.id])
    }

    @Test
    fun `what a cut-off names - both ends of a branch no end that is not whole earlier ones at growing distances`() {
        val house = Household()
        val fixture = house.fixture
        // A branch: a second entry after the phone's first. Both ends are named.
        val branch = fixture.entry(house.annPhone, house.annGrant, house.key, house.phone[0])
        // An end that is not whole: its `prev` is an entry the device does not hold.
        val missing = fixture.entry(house.annLaptop, house.annGrant, house.key, house.laptop[0])
        val unwhole = fixture.entry(house.annLaptop, house.annGrant, house.key, missing)
        // An entry of another chain that names the phone's last as `prev` changes nothing.
        val foreign = fixture.entry(house.annLaptop, house.annGrant, house.key, house.phone[2])
        fixture.hold(listOf(branch, unwhole, foreign))
        // A chain of forty entries: the end, and 1, 2, 4, 8, 16 and 32 back.
        val long = fixture.chain(house.annPhone, house.annSecond, house.secondKey, 40, house.phoneSecond.last())
        fixture.hold(long)
        val plan = fixture.hosts.planPersonRemove(fixture.questions(), house.ann.id).ready()
        val cuts = plan.cuts.associateBy { it.chain }
        val phone = cuts.getValue(ChainId(house.annPhone.id, house.annGrant))
        assertEquals(listOf(house.phone[2].id, branch.id).sorted(), phone.ends)
        assertEquals(listOf(house.phone[0].id, house.phone[1].id).sorted(), phone.earlier)
        val laptop = cuts.getValue(ChainId(house.annLaptop.id, house.annGrant))
        assertEquals(listOf(house.laptop[0].id), laptop.ends, "neither the unwhole end nor the foreign entry")
        val all = house.phoneSecond + long
        val second = cuts.getValue(ChainId(house.annPhone.id, house.annSecond))
        assertEquals(listOf(all.last().id), second.ends)
        assertEquals(listOf(1, 2, 4, 8, 16, 32).map { all[all.size - 1 - it].id }.sorted(), second.earlier)

        // Signed and taken: the unwhole end is not inside, so it is void once the device has all of the chain.
        val removal = fixture.remove(RemovalTarget.PersonRemove(house.ann.id))
        assertEquals(plan, removal.plan)
        fixture.hold(listOf(missing))
        assertEquals(EntryVerdict.Void, house.verdict(missing))
        assertEquals(EntryVerdict.Void, house.verdict(unwhole))
        assertEquals(EntryVerdict.Counts, house.verdict(branch))
        assertTrue(all.all { house.verdict(it) == EntryVerdict.Counts })
    }

    @Test
    fun `a chain the device does not hold gets no cut-off and nothing of it counts once the removal is held`() {
        val house = Household()
        val fixture = house.fixture
        val tablet = fixture.device(house.ann)
        val removal = fixture.remove(RemovalTarget.Revoke(house.annGrant))
        assertTrue(removal.plan.cuts.none { it.chain.device == tablet.id })
        // The tablet's chain arrives afterwards: covered, not listed, so nothing of it is inside.
        val late = fixture.chain(tablet, house.annGrant, house.key, 2)
        fixture.hold(late)
        assertTrue(late.all { house.verdict(it) == EntryVerdict.Void })
    }

    @Test
    fun `the plan is answered with no key and the signing plans again from the state it is handed`() {
        val house = Household()
        val fixture = house.fixture
        val before = fixture.hosts.planDeviceCut(fixture.questions(), house.annLaptop.id).ready()
        // The plan asks for no key and no secret; the signing of a deviceCut for the genesis alone.
        val noSecrets = object : SealingSources {
            override fun personStatement(person: Id): ByteArray? =
                fixture.genesis.takeIf { person == fixture.acct } ?: error("asked")

            override fun keysWithSecret(): Set<CollectionKey> = error("asked")

            override fun keySecret(key: CollectionKey): ByteArray? = error("asked")
        }
        assertEquals(before, fixture.hosts.planDeviceCut(fixture.questions(), house.annLaptop.id).ready())
        // An entry arrives before the host signs: the signed statement names it.
        val later = fixture.entry(house.annLaptop, house.annGrant, house.key, house.laptop.last())
        fixture.hold(listOf(later))
        val signed = assertIs<Signed.Done<SignedRemoval>>(
            fixture.hosts.deviceCut(fixture.questions(), house.annLaptop.id, fixture.host.signer, noSecrets),
        ).value
        assertEquals(listOf(later.id), signed.plan.cuts.single().ends)
        assertTrue(signed.plan != before)
    }

    @Test
    fun `what is signed is the plan of the state at signing - a reader removed in between is in no keybox`() {
        val house = Household()
        val fixture = house.fixture
        val earlier = fixture.hosts.planRevoke(fixture.questions(), house.annGrant).ready()
        assertTrue(earlier.keys.boxes.any { it.person == house.ben.id }, "Ben reads the collection when it is planned")
        // Ben is removed before the host signs the revoke.
        fixture.remove(RemovalTarget.PersonRemove(house.ben.id))
        val signed = fixture.hosts.revoke(fixture.questions(), house.annGrant, fixture.host.signer, fixture.sources)
        val removal = assertIs<Signed.Done<SignedRemoval>>(signed).value
        val revoke = assertIs<Revoke>(removal.statement.statement)
        assertEquals(setOf(fixture.acct), revoke.keys.boxes.map { it.person }.toSet(), "the host's keybox alone")
        assertEquals(fixture.hosts.planRevoke(fixture.questions(), house.annGrant).ready(), removal.plan)
        assertTrue(removal.plan != earlier)
        fixture.hostTakes(removal.statement)
        assertTrue(fixture.openedByAnyone(revoke.id, house.ben).isEmpty(), "Ben opens no box of it")
    }

    @Test
    fun `refusals of the removals each with its own reason`() {
        val house = Household()
        val fixture = house.fixture
        val questions = fixture.questions()
        val hosts = fixture.hosts
        assertEquals(Planned.Refused(StatementRefusal.IsHost), hosts.planPersonRemove(questions, fixture.acct))
        val notAPerson = hosts.planPersonRemove(questions, house.annPhone.id)
        assertEquals(Planned.Refused(StatementRefusal.NoSuchPerson), notAPerson)
        assertEquals(Planned.Refused(StatementRefusal.NoSuchGrant), hosts.planRevoke(questions, house.collection))
        assertEquals(Planned.Refused(StatementRefusal.NoSuchDevice), hosts.planDeviceCut(questions, house.ann.id))
        // A sealing key the caller cannot show: refused before anything is signed.
        val noBytes = object : SealingSources by fixture.sources {
            override fun personStatement(person: Id): ByteArray? = null
        }
        assertEquals(
            Signed.Refused(StatementRefusal.PersonKeyUnknown),
            hosts.revoke(questions, house.annGrant, fixture.host.signer, noBytes),
        )
        // A grant revoked: no such grant by the device's state any more. A person removed may be
        // removed again; one whose personAdd the device does not hold may not.
        fixture.remove(RemovalTarget.Revoke(house.benGrant))
        fixture.remove(RemovalTarget.PersonRemove(house.ann.id))
        val after = fixture.questions()
        assertEquals(Planned.Refused(StatementRefusal.NoSuchGrant), hosts.planRevoke(after, house.benGrant))
        assertIs<Planned.Ready<RemovalPlan>>(hosts.planPersonRemove(after, house.ann.id))
        val lacking = object : com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions by after {
            override fun statements() = fixture.held.copy(statements = fixture.held.statements - house.ben.id)
        }
        assertEquals(Planned.Refused(StatementRefusal.NoSuchPerson), hosts.planPersonRemove(lacking, house.ben.id))
        // A device cut already, or of a removed person, is still a device: a cut-off of it may be signed again.
        assertIs<Planned.Ready<RemovalPlan>>(hosts.planDeviceCut(after, house.benPhone.id))

        // A guest's device signs none of them; nor a device not enrolled or stopped.
        val benHeld = fixture.held.copy(person = house.ben.id, device = house.benPhone.id)
        val benQuestions = object : com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions by after {
            override fun statements() = benHeld
        }
        assertEquals(Planned.Refused(StatementRefusal.NotHost), hosts.planDeviceCut(benQuestions, house.benPhone.id))
        val bens = hosts.deviceCut(benQuestions, house.benPhone.id, house.ben.signer, fixture.sources)
        assertEquals(Signed.Refused(StatementRefusal.NotHost), bens)
        val stopped = object : com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions by after {
            override fun statements() = fixture.held.copy(device = house.annPhone.id)
        }
        assertEquals(Planned.Refused(StatementRefusal.Stopped), hosts.planDeviceCut(stopped, house.benPhone.id))
        val unenrolled = object : com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions by after {
            override fun statements() = fixture.held.copy(device = null)
        }
        assertEquals(Planned.Refused(StatementRefusal.NotEnrolled), hosts.planDeviceCut(unenrolled, house.benPhone.id))

        // A private account has no revoke and no personRemove.
        val private = HostFixture(AccountType.Private)
        val pq = private.questions()
        assertEquals(Planned.Refused(StatementRefusal.PrivateAccount), private.hosts.planRevoke(pq, private.acct))
        assertEquals(Planned.Refused(StatementRefusal.PrivateAccount), private.hosts.planPersonRemove(pq, private.acct))
    }

    @Test
    fun `a person removed already is removed again - last and cut-offs as the first time keys renewed`() {
        val house = Household()
        val fixture = house.fixture
        val first = fixture.remove(RemovalTarget.PersonRemove(house.ann.id))
        // Planned again: `last` and the cut-offs are what the first named, worked out the same way.
        val plan = fixture.hosts.planPersonRemove(fixture.questions(), house.ann.id).ready()
        assertEquals(first.plan.last, plan.last)
        assertEquals(first.plan.cuts, plan.cuts)
        val again = fixture.remove(RemovalTarget.PersonRemove(house.ann.id))
        val remove = assertIs<PersonRemove>(again.statement.statement)
        assertEquals(setOf(house.annPhone.id, house.annLaptop.id), remove.last)
        assertEquals(setOf(house.collection, house.second), remove.keys.declarations.map { it.collection }.toSet())
        // Every new key follows the first removal, and the keys the first made are closed by the second.
        assertTrue(remove.keys.declarations.all { it.after == setOf(first.statement.statement.id) })
        val keys = fixture.keys()
        assertTrue(first.newKeys.all { CollectionKey(it.collection, it.key.id) in keys.closed })
        assertTrue(again.newKeys.none { CollectionKey(it.collection, it.key.id) in keys.closed })
        assertEquals(setOf(fixture.acct, house.ben.id), remove.keys.boxes.map { it.person }.toSet())
        assertTrue((house.phone + house.laptop + house.phoneSecond).all { house.verdict(it) == EntryVerdict.Counts })
    }

    @Test
    fun `a chain the device holds with nothing to name is listed apart and the statement lists no cut-off for it`() {
        val house = Household()
        val fixture = house.fixture
        val tablet = fixture.device(house.ann)
        // The tablet's only entry is not whole: its `prev` is an entry the device does not hold.
        val missing = fixture.entry(tablet, house.annGrant, house.key)
        val unwhole = fixture.entry(tablet, house.annGrant, house.key, missing)
        fixture.hold(listOf(unwhole))
        val chain = ChainId(tablet.id, house.annGrant)
        val plan = fixture.hosts.planRevoke(fixture.questions(), house.annGrant).ready()
        assertEquals(listOf(chain), plan.emptyChains)
        assertTrue(plan.cuts.none { it.chain == chain })
        val removal = fixture.remove(RemovalTarget.Revoke(house.annGrant))
        assertEquals(listOf(chain), removal.plan.emptyChains)
        assertTrue(chain !in assertIs<Revoke>(removal.statement.statement).cuts)
        fixture.hold(listOf(missing))
        assertEquals(EntryVerdict.Void, house.verdict(unwhole))
    }
}
