package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderVerdicts
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonRemoveFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.CutReference
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A removal keeps every end and device. It may defer key material, drop redundant ancestor
 * hints and finally carry its mandatory evidence in signed pages.
 */
class RemovalFittingTest {
    /**
     * An account where the host removes [removed]: [devices] devices of theirs edit each of
     * [collections] collections, each chain [entries] long; [readers] other people each view
     * each collection; and [chainless] more devices of theirs wrote nothing the host's device
     * holds. Grants and the removed person's devices are typed values put straight into what the
     * host's device holds, so that thousands of them cost little; collections, people and their
     * bytes are made by the writers.
     */
    private class Big(
        collections: Int,
        devices: Int,
        entries: Int,
        readers: Int,
        chainless: Int = 0,
    ) {
        val fixture = HostFixture()
        private var drawn = 0
        val made: List<Id> = (1..collections).map { fixture.create() }
        val removed = fixture.guest("Removed")
        val others = (1..readers).map { fixture.guest("Reader $it") }
        val phones = (1..devices).map { typedDevice(removed.id) }
        val idle = (1..chainless).map { typedDevice(removed.id) }
        val grants = made.associateWith { typedGrant(it, removed.id, GrantLevel.Edit) }
        val headers: List<EntryHeader>

        init {
            val views = others.flatMap { reader -> made.map { typedGrant(it, reader.id, GrantLevel.View) } }
            insert(phones + idle + grants.values + views)
            headers = phones.flatMap { phone ->
                made.flatMap { collection ->
                    fixture.chain(phone, grants.getValue(collection).id, fixture.openKey(collection), entries)
                }
            }
            fixture.hold(headers)
        }

        fun draft(): RemovalDraft = personRemoveDraft(fixture.held, fixture.questions(), removed.id)

        /** [person] views [collection] too. */
        fun view(
            collection: Id,
            person: Id,
        ) = insert(listOf(typedGrant(collection, person, GrantLevel.View)))

        private fun id(): Id {
            drawn += 1
            return Id.of(ByteArray(32) { if (it < 4) (drawn shr (8 * (3 - it))).toByte() else 9 })
        }

        private fun base(by: Id) = StatementBase(id(), by, n = 1uL, prev = emptySet(), personSigned = true)

        private fun typedDevice(person: Id): DeviceAdd {
            val base = base(person)
            return DeviceAdd(base, true, null, null, null)
        }

        private fun typedGrant(
            collection: Id,
            person: Id,
            level: GrantLevel,
        ) = Grant(base(fixture.acct), collection, person, level, KeysPart.Empty)

        private fun insert(statements: List<Statement>) {
            val held = fixture.holdings
            fixture.holdings = held.copy(statements = held.statements + statements.associateBy { it.id })
        }
    }

    private fun size(
        fixture: HostFixture,
        plan: RemovalPlan,
    ): Int {
        val basis = statementBasis(fixture.held).afterPages(plan.pages.size.toULong())
        // A page id takes the same space as the account id.
        val prev = if (plan.pages.isEmpty()) plan.prev else listOf(fixture.acct)
        val common = StatementCommon(fixture.acct, basis.by, basis.n, prev)
        return fixture.codec.statements.size(StatementFields(common, plan.fields(plan.keys.standIn())))
    }

    @Test
    fun `the order step by step at limits between the sizes`() {
        // Chains of six: the default names each end and the entries 1, 2 and 4 back.
        val big = Big(collections = 3, devices = 2, entries = 6, readers = 2)
        val draft = big.draft()
        val sized = { leaving: Leaving -> draft.plan(leaving) { size(big.fixture, it) } }
        val all = draft.fresh.toSet()
        val whole = sized(Leaving.Nothing)
        val noBoxes = sized(Leaving(true, emptySet(), CutLevel.Default))
        val lastLeft = sized(Leaving(true, setOf(draft.fresh.last()), CutLevel.Default))
        val noDeclarations = sized(Leaving(true, all, CutLevel.Default))
        val within2 = sized(Leaving(true, all, CutLevel(2)))
        val within1 = sized(Leaving(true, all, CutLevel(1)))
        val endsOnly = sized(Leaving(true, all, CutLevel(0)))
        val steps = listOf(whole, noBoxes, lastLeft, noDeclarations, within2, within1, endsOnly)
        val sizes = steps.map { it.size }
        assertEquals(sizes.sortedDescending().distinct(), sizes, "each step leaves out more")
        val fit = { limit: Int -> assertNotNull(draft.fit(limit) { size(big.fixture, it) }) }

        // It fits: nothing is left out.
        assertEquals(whole, fit(whole.size))
        assertTrue(whole.leftOut.isEmpty)
        // First the other readers' keyboxes, all of them, and nothing else.
        val first = fit(whole.size - 1)
        assertEquals(noBoxes, first)
        assertEquals(big.others.map { it.id }.sorted(), first.leftOut.keyboxes)
        assertTrue(first.leftOut.declarations.isEmpty() && first.leftOut.cutOffs.isEmpty)
        assertEquals(listOf(big.fixture.acct), first.keys.boxes.map { it.person })
        // Then declarations, the last collection's first, with the host's keybox only for those declared.
        val second = fit(noBoxes.size - 1)
        assertEquals(lastLeft, second)
        assertEquals(listOf(draft.fresh.last()), second.leftOut.declarations)
        assertTrue(second.leftOut.cutOffs.isEmpty)
        assertEquals(draft.fresh.dropLast(1).map(PlannedKey::New), second.keys.boxes.single().keys)
        // Only once every declaration is left do the cut-offs name less: the earlier entries, the farthest first.
        val third = fit(noDeclarations.size - 1)
        assertEquals(within2, third)
        assertEquals(draft.fresh, third.leftOut.declarations)
        assertTrue(third.keys.isEmpty, "a personRemove that leaves every declaration carries no keys part")
        val farthest = draft.cuts.flatMap { cut -> cut.earlier.filterValues { it == 4 }.keys }
        assertEquals(farthest.sorted(), third.leftOut.cutOffs.earlier)
        assertTrue(third.leftOut.cutOffs.chains.isEmpty() && third.leftOut.cutOffs.ends.isEmpty())
        assertEquals(within1, fit(within2.size - 1))
        val fifth = fit(within1.size - 1)
        assertEquals(endsOnly, fifth)
        assertTrue(fifth.cuts.all { it.earlier.isEmpty() } && fifth.leftOut.cutOffs.ends.isEmpty())
        val paged = fit(endsOnly.size - 1)
        assertTrue(paged.pages.isNotEmpty())
        assertEquals(endsOnly.cuts, paged.cuts)
        assertEquals(draft.last, paged.last)
        assertEquals(null, draft.fit(paged.size - 1) { size(big.fixture, it) })
        for (limit in sizes) assertTrue(fit(limit).size <= limit)
    }

    @Test
    fun `a revoke always carries its declaration and the host's keybox`() {
        val big = Big(collections = 1, devices = 2, entries = 4, readers = 3)
        val grant = big.grants.values.single()
        val draft = revokeDraft(big.fixture.held, big.fixture.questions(), grant)
        val whole = draft.plan(Leaving.Nothing) { size(big.fixture, it) }
        val fewer = assertNotNull(draft.fit(whole.size - 1) { size(big.fixture, it) })
        assertEquals(big.others.map { it.id }.sorted(), fewer.leftOut.keyboxes)
        assertEquals(listOf(big.made.single()), fewer.keys.newKeys.map { it.collection })
        assertEquals(listOf(big.fixture.acct), fewer.keys.boxes.map { it.person })
        // At the smallest limit that lets anything fit, it still declares the key and seals it to the host.
        val least = draft.plan(Leaving(true, emptySet(), CutLevel(0))) { size(big.fixture, it) }
        val smallest = assertNotNull(draft.fit(least.size - 1) { size(big.fixture, it) })
        assertEquals(least.cuts, smallest.cuts)
        assertTrue(smallest.pages.isNotEmpty())
        assertEquals(listOf(big.made.single()), smallest.keys.newKeys.map { it.collection })
        assertTrue(smallest.leftOut.declarations.isEmpty())
        assertEquals(null, draft.fit(smallest.size - 1) { size(big.fixture, it) })
    }

    @Test
    fun `at 225500 bytes - many readers' keyboxes are left to a rekey`() {
        // 63 readers of 30 collections: their boxes alone are more than a mailbox item.
        val big = Big(collections = 30, devices = 1, entries = 1, readers = 63)
        val removal = signed(big)
        assertEquals(big.others.map { it.id }.sorted(), removal.plan.leftOut.keyboxes)
        assertTrue(removal.plan.leftOut.declarations.isEmpty() && removal.plan.leftOut.cutOffs.isEmpty)
        assertEquals(30, removal.newKeys.size)
    }

    @Test
    fun `at 225500 bytes - 2048 chains leave some declarations to a rekey and name every end`() {
        val big = Big(collections = 128, devices = 16, entries = 1, readers = 0)
        val removal = signed(big)
        val left = removal.plan.leftOut.declarations
        assertTrue(left.isNotEmpty() && left.size < 128, "${left.size} declarations left")
        assertEquals(big.made.sorted().takeLast(left.size), left)
        assertTrue(removal.plan.leftOut.cutOffs.isEmpty)
        assertEquals(2_048, removal.plan.cuts.size)
        assertEquals(128 - left.size, removal.newKeys.size)
    }

    @Test
    fun `at 225500 bytes - 1504 chains of three leave out the earlier entries the farthest first`() {
        val big = Big(collections = 94, devices = 16, entries = 3, readers = 0)
        val draft = big.draft()
        val removal = signed(big)
        val out = removal.plan.leftOut.cutOffs
        assertTrue(out.chains.isEmpty() && out.ends.isEmpty())
        assertEquals(draft.cuts.flatMap { cut -> cut.earlier.filterValues { it == 2 }.keys }.sorted(), out.earlier)
        assertTrue(removal.plan.cuts.all { it.ends.size == 1 && it.earlier.size == 1 })
        // Every declaration was left before the cut-offs named less: with all of them left, naming the
        // earlier entries at distance 2 too does not fit.
        val richer = draft.plan(Leaving(true, draft.fresh.toSet(), CutLevel(2))) { size(big.fixture, it) }
        assertTrue(richer.size > REMOVAL_LIMIT)
    }

    @Test
    fun `a host removes 16 devices across 256 collections without dropping any of the 4096 chains`() {
        val big = Big(collections = 256, devices = 16, entries = 2, readers = 0)
        val fixture = big.fixture
        val tip = big.headers.last()
        val collection = big.made.last()
        val password = FieldPath("/login/password")
        val old = tip.copy(
            id = Id.of(fixture.fresh()),
            device = fixture.made.device,
            auth = collection,
            prev = null,
            change = tip.change.copy(set = setOf(password), time = 1u),
        )
        val edit = tip.copy(change = tip.change.copy(set = setOf(password), replaces = setOf(old.id)))
        val fork = tip.copy(
            id = Id.of(fixture.fresh()),
            change = tip.change.copy(item = Id.of(fixture.fresh().copyOf(16))),
        )
        fixture.hold(listOf(old, edit, fork))
        val removal = signed(big)
        val plan = removal.plan
        assertEquals(4_096, plan.cuts.size)
        assertTrue(plan.leftOut.cutOffs.chains.isEmpty() && plan.leftOut.cutOffs.ends.isEmpty())
        assertTrue(removal.pages.size > 1)
        fixture.hostTakes(removal.statement)
        assertEquals(false, fixture.state().people[big.removed.id])
        assertTrue(fixture.state().pendingCuts.isNotEmpty())
        for (page in removal.pages.drop(1).reversed()) fixture.hostTakes(page)
        val pending = fixture.holdings
        val waiting = fixture.answers().headers.verdicts
        assertTrue(big.headers.all { waiting[it.id] == EntryVerdict.PendingCut })
        fixture.hostTakes(removal.pages.first())
        assertTrue(fixture.state().pendingCuts.isEmpty())
        val verdicts = fixture.answers().headers.verdicts
        assertTrue(big.headers.all { verdicts[it.id] == EntryVerdict.Counts })
        assertEquals(EntryVerdict.Counts, verdicts[fork.id])
        val item = ItemKey(collection, edit.change.item)
        fun answer(held: Holdings) = answerItem(fixture.questions(held), item).fields.getValue(password)
        fun erasePrevious(held: Holdings) = held.copy(payloads = held.payloads - old.id, erased = held.erased + old.id)
        for (held in listOf(pending, erasePrevious(pending))) {
            val field = answer(held)
            assertTrue(field.field.pendingCut)
            assertEquals(Shown.Absent, field.shown)
        }
        for (held in listOf(fixture.holdings, erasePrevious(fixture.holdings))) {
            assertEquals(Shown.Value(edit.id), answer(held).shown)
        }
    }

    @Test
    fun `a paged revoke keeps the new key and host box on the decision and stops only that grant`() {
        val big = Big(collections = 2, devices = 5, entries = 1, readers = 0)
        val fixture = big.fixture
        val grant = big.grants.values.first()
        val draft = revokeDraft(fixture.held, fixture.questions(), grant)
        val whole = draft.plan(Leaving(true, emptySet(), CutLevel.Default)) { size(fixture, it) }
        val paged = assertNotNull(draft.fit(whole.size - 1) { size(fixture, it) })
        val target = RemovalTarget.Revoke(grant.id)
        val smaller = HostStatementWriter(fixture.primitives, paged.size - 1)
        assertEquals(Planned.Refused(StatementRefusal.TooLarge), smaller.plan(fixture.questions(), target))
        val writer = HostStatementWriter(fixture.primitives, paged.size)
        val result = writer.remove(fixture.questions(), target, fixture.host.signer, fixture.sources)
        val removal = assertIs<Signed.Done<SignedRemoval>>(result).value
        assertEquals(paged.size, removal.statement.bytes.size)
        val revoke = assertIs<Revoke>(removal.statement.statement)
        assertNotNull(revoke.pages)
        assertEquals(listOf(fixture.acct), revoke.keys.boxes.map { it.person })
        assertEquals(grant.collection, revoke.keys.declarations.single().collection)
        fixture.hostTakes(removal.statement)
        assertTrue(grant.id in fixture.state().revoked)
        val pending = fixture.answers().headers.verdicts
        for (header in big.headers) {
            val expected = if (header.auth == grant.id) EntryVerdict.PendingCut else EntryVerdict.Counts
            assertEquals(expected, pending[header.id])
        }
        removal.pages.forEach(fixture::hostTakes)
        val verdicts = fixture.answers().headers.verdicts
        assertTrue(big.headers.all { verdicts[it.id] == EntryVerdict.Counts })
    }

    @Test
    fun `one fork spanning pages is one cut and an independent removal still intersects it`() {
        val big = Big(collections = 1, devices = 1, entries = 1, readers = 0)
        val fixture = big.fixture
        val start = big.headers.single()
        val forks = List(7_000) { index ->
            val bytes = ByteArray(32) { 93 }
            bytes[0] = (index shr 8).toByte()
            bytes[1] = index.toByte()
            start.copy(id = Id.of(bytes), prev = start.id)
        }
        fixture.hold(forks)
        val signed = signed(big)
        assertEquals(2, signed.pages.size)
        val first = signed.pages.first().statement as CutPage
        val tail = signed.pages.last().statement as CutPage
        val root = signed.statement.statement as PersonRemove
        val before = fixture.holdings
        val evidence = listOf(first, tail, root).associateBy { it.id }
        fun after(vararg overrides: Statement) = before.copy(
            statements = before.statements + evidence + overrides.associateBy { it.id },
        )
        val full = after()
        val state = fixture.state(full)
        val verdicts = HeaderVerdicts.of(full, state, fixture.keys(full)).verdicts
        assertTrue(forks.all { verdicts[it.id] == EntryVerdict.Counts })
        val one = root.copy(
            base = root.base.copy(id = Id.of(ByteArray(32) { 41 })),
            cuts = mapOf(start.chain to listOf(setOf(forks.first().id))),
            last = setOf(start.device),
            pages = null,
        )
        val both = after(one)
        val limited = HeaderVerdicts.of(both, fixture.state(both), fixture.keys(both)).verdicts
        assertEquals(EntryVerdict.Counts, limited[forks.first().id])
        assertEquals(EntryVerdict.Void, limited[forks.last().id])
        for (invalid in listOf(
            first.copy(target = fixture.acct),
            first.copy(base = first.base.copy(personSigned = false)),
            first.copy(index = tail.index),
            tail.copy(fragments = first.fragments),
            root.copy(pages = CutReference(tail.id, ULong.MAX_VALUE)),
        )) {
            val pending = fixture.state(after(invalid))
            assertEquals(false, pending.people[big.removed.id])
            assertTrue(pending.pendingCuts.isNotEmpty())
            assertTrue(start.device in pending.counting)
        }
    }

    /** The personRemove of [big], planned and signed through the public functions, read back and judged. */
    private fun signed(big: Big): SignedRemoval {
        val fixture = big.fixture
        val planned = fixture.hosts.planPersonRemove(fixture.questions(), big.removed.id).ready()
        val removal = assertIs<Signed.Done<SignedRemoval>>(
            fixture.hosts.personRemove(fixture.questions(), big.removed.id, fixture.host.signer, fixture.sources),
        ).value
        assertEquals(planned, removal.plan)
        assertTrue(removal.statement.bytes.size <= REMOVAL_LIMIT, "${removal.statement.bytes.size} bytes")
        assertTrue(planned.size <= REMOVAL_LIMIT)
        assertEquals(planned.size, removal.statement.bytes.size, "the plan's size is the statement's, prev included")
        val read = fixture.codec.statements.read(removal.statement.bytes).ok().fields.kind as PersonRemoveFields
        if (removal.pages.isEmpty()) {
            assertEquals(planned.prev.toSet(), removal.statement.statement.base.prev)
            assertEquals(planned.cuts.map { it.toFields() }, read.cuts)
        } else {
            assertTrue(read.last.isEmpty() && read.cuts.isEmpty())
            assertEquals(removal.pages.last().statement.id, read.pages?.tail)
            assertEquals(removal.pages.size.toULong(), read.pages?.count)
            assertTrue(removal.pages.all { it.bytes.size <= CUT_PAGE_LIMIT })
        }
        val statement = assertIs<PersonRemove>(removal.statement.statement)
        val declared = statement.keys.declarations.map { it.collection }.toSet()
        assertEquals(planned.keys.newKeys.map { it.collection }.toSet(), declared)
        return removal
    }

    @Test
    fun `a long historical device list survives pages before the removal`() {
        val big = Big(collections = 2, devices = 3, entries = 2, readers = 0, chainless = 7_000)
        val removal = signed(big)
        val fixture = big.fixture
        assertEquals(7_003, removal.plan.last.size)
        assertTrue(removal.pages.size > 1)
        removal.pages.forEach(fixture::hostTakes)
        assertEquals(true, fixture.state().people[big.removed.id])
        fixture.hostTakes(removal.statement)
        val state = fixture.state()
        assertTrue(state.pendingCuts.isEmpty())
        assertTrue(removal.plan.last.all { it in state.counting && !state.isActive(it) })
        val verdicts = fixture.answers().headers.verdicts
        assertTrue(big.headers.all { verdicts[it.id] == EntryVerdict.Counts })
    }

    @Test
    fun `a removal whose cut-offs name less carries no keybox but the host's and in a personRemove no declaration`() {
        // 80 chains of six: naming the earlier entries 4 back frees more than a keybox or a declaration takes.
        val big = Big(collections = 1, devices = 80, entries = 6, readers = 1)
        val sized = { plan: RemovalPlan -> size(big.fixture, plan) }
        val draft = big.draft()
        val noDeclarations = draft.plan(Leaving(true, draft.fresh.toSet(), CutLevel.Default), sized)
        val removal = assertNotNull(draft.fit(noDeclarations.size - 1, sized))
        assertTrue(removal.leftOut.cutOffs.earlier.isNotEmpty(), "the cut-offs name less")
        assertEquals(draft.fresh, removal.leftOut.declarations)
        assertTrue(removal.keys.isEmpty, "no declaration and no keybox")
        val withOne = draft.plan(Leaving(true, emptySet(), CutLevel(2)), sized)
        assertTrue(withOne.size < noDeclarations.size - 1, "a declaration would fit back; the order leaves it out")

        val revoke = revokeDraft(big.fixture.held, big.fixture.questions(), big.grants.values.single())
        val noBoxes = revoke.plan(Leaving(true, emptySet(), CutLevel.Default), sized)
        val fewer = assertNotNull(revoke.fit(noBoxes.size - 1, sized))
        assertTrue(fewer.leftOut.cutOffs.earlier.isNotEmpty(), "the cut-offs name less")
        assertEquals(listOf(big.fixture.acct), fewer.keys.boxes.map { it.person }, "the host's keybox alone")
        assertEquals(big.others.map { it.id }, fewer.leftOut.keyboxes)
        assertEquals(listOf(big.made.single()), fewer.keys.newKeys.map { it.collection })
        val withBoxes = revoke.plan(Leaving(false, emptySet(), CutLevel(2)), sized)
        assertTrue(withBoxes.size < noBoxes.size - 1, "the other keyboxes would fit back; the order leaves them out")
    }

    @Test
    fun `what a removal leaves out is told against the whole of it - a reader whose only declaration is left`() {
        val big = Big(collections = 2, devices = 1, entries = 1, readers = 1)
        val only = big.fixture.guest("Only one")
        val last = big.made.max()
        big.view(last, only.id)
        val draft = big.draft()
        val plan = draft.plan(Leaving(false, setOf(last), CutLevel.Default)) { size(big.fixture, it) }
        assertEquals(listOf(last), plan.leftOut.declarations)
        assertTrue(plan.keys.boxes.none { it.person == only.id })
        assertEquals(listOf(big.others.single().id, only.id).sorted(), plan.leftOut.keyboxes)
    }
}
