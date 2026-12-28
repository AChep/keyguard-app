package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A live session hands, of each signer whose rows differ, what the peer's row proves it lacks: a
 * candidate set of what it holds, accepted only where it reproduces the row's count and digest
 * ([GiverState.provenHeld]). Every case with no proof hands the whole list, but the tips the
 * peer shows.
 */
class StatementDeltaTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val giver = account.deviceAdd(account.host)
    private val peer = account.deviceAdd(account.host)
    private val common: List<Statement> = listOf(collection.create, guest, giver, peer)

    /** [this] statement, naming [prev] in `prev`. */
    private fun <T : Statement> T.after(vararg prev: Statement): Statement {
        val numbered = base.copy(prev = prev.mapTo(HashSet()) { it.id })
        return when (this) {
            is DeviceAdd -> copy(base = numbered)
            is DeviceRemove -> copy(base = numbered)
            is PersonRemove -> copy(base = numbered)
            is Purge -> copy(base = numbered)
            else -> error("Not a statement a test chains.")
        }
    }

    /** A `deviceAdd` of [by] naming [prev]. */
    private fun add(
        vararg prev: Statement,
        by: Id = account.host,
    ): Statement = account.deviceAdd(by).after(*prev)

    /** A `purge` of the host's naming [prev]. */
    private fun purge(vararg prev: Statement): Statement = account.purge(collection, account.id()).after(*prev)

    /** [count] statements of [by], each naming the one before; the first names [from], where given. */
    private fun chain(
        count: Int,
        from: Statement? = null,
        by: Id = account.host,
    ): List<Statement> = generateSequence(add(*listOfNotNull(from).toTypedArray(), by = by)) { add(it, by = by) }
        .take(count)
        .toList()

    private fun at(
        device: DeviceAdd,
        statements: List<Statement>,
        void: Set<Id> = emptySet(),
        headers: List<EntryHeader> = emptyList(),
    ) = MemoryGiveQuestions.of(account.holdings(account.host, device, statements, headers).copy(foundVoid = void))

    /** What [from], holding [mine], hands [to], holding [theirs], in a session. */
    private fun handed(
        mine: GiveQuestions,
        theirs: GiveQuestions,
        from: DeviceAdd = giver,
        to: DeviceAdd = peer,
    ): List<Id> = handOver(mine, to.id, endsToward(theirs, from.id)).statements

    private fun handed(
        mine: List<Statement>,
        theirs: List<Statement>,
    ): List<Id> = handed(at(giver, mine), at(peer, theirs))

    /** What the giver holding [mine] proves the peer holding [theirs] holds of [signer]. */
    private fun proven(
        mine: List<Statement>,
        theirs: List<Statement>,
        signer: Id = account.host,
    ): Set<Id>? {
        val row = endsToward(at(peer, theirs), giver.id).statements.getValue(signer)
        return at(giver, mine).giverState().provenHeld(signer, row)
    }

    /** The ids the peer holding [statements] counts of [signer]: the `genesis` too, for the host. */
    private fun held(
        statements: List<Statement>,
        signer: Id = account.host,
    ): Set<Id> = at(peer, statements).statements().statements.values
        .filter { it.by == signer }
        .mapTo(HashSet()) { it.id }

    private fun ids(statements: List<Statement>) = statements.map { it.id }

    @Test
    fun `a peer restored to an older prefix is handed what it lost`() {
        val history = chain(5)
        val restored = common + history.take(2)
        assertEquals(ids(history.drop(2)), handed(common + history, restored))
        assertEquals(held(restored), proven(common + history, restored))
    }

    @Test
    fun `a clone that signed on its own is handed the whole list unless the giver's extra is one chain`() {
        val base = chain(3)
        val clone = common + base + add(base.last())
        // The giver signed twice apart: no candidate places the clone's statement.
        val apart = listOf(add(base.last()), add(base.last()))
        assertNull(proven(common + base + apart, clone))
        assertEquals(ids(base + apart), handed(common + base + apart, clone))
        // One chain of the giver's own: its newest left out, the clone's tip beside.
        val run = chain(2, from = base.last())
        assertEquals(ids(run), handed(common + base + run, clone))
    }

    @Test
    fun `a void statement between two counted ones is skipped where the giver found it void`() {
        val first = add(by = guest.id)
        val void = add(first, by = guest.id)
        val second = add(void, by = guest.id)
        val removal = account.personRemove(guest.id, last = setOf(first.id, second.id))
        val theirs = common + removal + second
        // The giver holds the removal and found the statement between void: the peer's tip reaches nothing more.
        val voided = at(giver, common + removal + first + second, void = setOf(void.id))
        assertEquals(listOf(first.id), handed(voided, at(peer, theirs)))
        // Without the removal the statement counts, and the walk reaches what the peer cannot hold.
        val counted = common + first + void + second
        assertNull(proven(counted, theirs, guest.id))
        assertEquals(listOf(first.id, void.id), handed(counted, theirs))
    }

    @Test
    fun `a statement missing behind equal tips is not proven and the whole list goes`() {
        val first = add()
        val left = add(first)
        val right = add(first)
        val merged = add(left, right)
        val theirs = common + first + left + merged
        assertNull(proven(common + first + left + right + merged, theirs))
        assertEquals(ids(listOf(first, left, right)), handed(common + first + left + right + merged, theirs))
    }

    @Test
    fun `a gap whose parent the peer shows as a tip is handed alone`() {
        val parent = add()
        // One statement missing, then a run of two.
        for (gap in listOf(chain(1, from = parent), chain(2, from = parent))) {
            val child = add(gap.last())
            val theirs = common + parent + child
            assertEquals(held(theirs), proven(common + parent + gap + child, theirs))
            assertEquals(ids(gap), handed(common + parent + gap + child, theirs))
        }
    }

    @Test
    fun `a statement nobody names is handed alone`() {
        val history = chain(3)
        val lone = add()
        assertEquals(listOf(lone.id), handed(common + history + lone, common + history))
    }

    @Test
    fun `two devices of one signer signed apart and both tips shown are proven`() {
        val base = chain(3)
        val one = add(base.last())
        val two = add(base.last())
        val later = add(one)
        val theirs = common + base + one + two
        assertEquals(held(theirs), proven(common + base + one + two + later, theirs))
        assertEquals(listOf(later.id), handed(common + base + one + two + later, theirs))
    }

    @Test
    fun `each side signed once while apart and each hands its own statement alone`() {
        val base = chain(4)
        val mine = add(base.last())
        val theirs = add(base.last())
        val giving = at(giver, common + base + mine)
        val peerSide = at(peer, common + base + theirs)
        assertEquals(listOf(mine.id), handed(giving, peerSide))
        assertEquals(listOf(theirs.id), handed(peerSide, giving, from = peer, to = giver))
    }

    @Test
    fun `a peer ahead by its unknown tips alone is handed nothing`() {
        val base = chain(3)
        for (extra in listOf(listOf(add(base.last())), listOf(add(base.last()), add(base.last())))) {
            val theirs = common + base + extra
            assertEquals(held(theirs), proven(common + base, theirs))
            assertEquals(emptyList(), handed(common + base, theirs))
        }
    }

    @Test
    fun `a peer ahead by two statements under one unknown tip is handed the whole list`() {
        val base = chain(3)
        val theirs = common + base + chain(2, from = base.last())
        assertNull(proven(common + base, theirs))
        assertEquals(ids(base), handed(common + base, theirs))
    }

    @Test
    fun `a signer with no row on one side hands all or nothing of it`() {
        val guests = chain(2, by = guest.id)
        // The peer has no row of the guest: all of the guest's goes.
        assertEquals(ids(guests), handed(common + guests, common))
        // Only the peer has a row of the guest: nothing of it goes.
        assertEquals(emptyList(), handed(common, common + guests))
    }

    @Test
    fun `a purge run on a branch the peer skipped is handed alone`() {
        // The giver signed two purges; another device signed one after the first, and the peer took that one alone.
        val history = chain(4)
        val first = purge(history.last())
        val second = purge(first)
        val other = purge(first)
        val theirs = common + history + other
        assertEquals(held(theirs), proven(common + history + first + second + other, theirs))
        assertEquals(listOf(first.id, second.id), handed(common + history + first + second + other, theirs))
        // A purge, a purge after it, and a statement of another device after the first: the peer took the last.
        val after = purge(history.last())
        val run = purge(after)
        val beside = add(after)
        val shown = common + history + beside
        assertEquals(listOf(after.id, run.id), handed(common + history + after + run + beside, shown))
    }

    @Test
    fun `a foreign prev id and a prev cut short cannot make a proof wrong`() {
        val host = add()
        val first = add(by = guest.id)
        val second = add(first, host, by = guest.id)
        val third = add(second, by = guest.id)
        // The walk follows no id of another signer.
        assertEquals(listOf(third.id), handed(common + host + first + second + third, common + host + first + second))
        // The newest names nothing, though it came after the others: both sides show it as a tip.
        val one = add()
        val two = add(one)
        val cut = add()
        assertEquals(listOf(cut.id), handed(common + one + two + cut, common + one + two))
        assertEquals(listOf(two.id), handed(common + one + two + cut, common + one + cut))
    }

    @Test
    fun `a row with another count or digest is not proven`() {
        val base = chain(3)
        val extra = add(base.last())
        val mine = at(giver, common + base + extra)
        val ends = endsToward(at(peer, common + base), giver.id)
        val row = ends.statements.getValue(account.host)
        val whole = ids(base.dropLast(1) + extra)
        val most = row.count + mine.statements().statements.size.toULong()
        for (tampered in listOf(
            row.copy(count = row.count + 1uL),
            row.copy(count = row.count - 1uL),
            row.copy(digest = PublicBytes(ByteArray(32))),
            // Far above what the giver holds: declined before anything is sized by it.
            row.copy(count = most + 1uL),
            row.copy(count = ULong.MAX_VALUE),
        )) {
            assertNull(mine.giverState().provenHeld(account.host, tampered))
            val changed = Ends.of(ends.statements + (account.host to tampered), ends.chains)
            assertEquals(whole, handOver(mine, peer.id, changed).statements)
        }
    }

    @Test
    fun `a removal the peer lacks goes first and one it is proven to hold is named and not handed`() {
        val other = account.deviceAdd(account.host)
        val entry = account.entry(giver, collection, account.id())
        val base = chain(2)
        val later = add(base.last())
        val removal = account.deviceRemove(other, lost = true)
        // The peer lacks the removal: it goes first, before the bundle that names it beside the entry.
        val lacking = at(giver, common + other + base + later + removal, headers = listOf(entry))
        val lackingEnds = endsToward(at(peer, common + other + base), giver.id)
        val lacked = handOver(lacking, peer.id, lackingEnds)
        assertEquals(listOf(removal.id, later.id), lacked.statements)
        val sent = lacked.toBundles(idBytes(lacking))
        assertEquals(listOf(removal.id), sent.single { it.entries.isNotEmpty() }.removals[account.host])
        assertEquals(removal.id, sent.flatMap { it.statements }.map { Id.of(it.toByteArray()) }.first())
        checkSliceRemovals(listOf(lacked), lacking, lackingEnds, idBytes(lacking))
        // The peer holds the removal behind its tip: the newest goes alone, and the entry's bundle names the removal.
        val mid = add(removal)
        val after = add(mid)
        val theirs = common + other + removal + mid
        val ends = endsToward(at(peer, theirs), giver.id)
        val holding = at(giver, common + other + removal + mid + after, headers = listOf(entry))
        val over = handOver(holding, peer.id, ends)
        assertEquals(listOf(after.id), over.statements)
        assertEquals(listOf(removal.id), over.removals[account.host])
        val bundles = over.toBundles(idBytes(holding))
        assertEquals(listOf(removal.id), bundles.single { it.entries.isNotEmpty() }.removals[account.host])
        assertEquals(listOf(after.id), bundles.flatMap { it.statements }.map { Id.of(it.toByteArray()) })
        checkSliceRemovals(listOf(over), holding, ends, idBytes(holding), peerHolds = held(theirs))
    }

    @Test
    fun `a kept statement goes although the peer is proven to hold it and an answer always goes`() {
        val base = chain(3)
        val extra = add(base.last())
        val mine = at(giver, common + base + extra)
        val ends = endsToward(at(peer, common + base), giver.id)
        val plan = planHandOver(mine, peer.id, ends)
        assertTrue(plan.narrowsStatements)
        assertEquals(listOf(base.first().id, extra.id), plan.slice(mine, keep = setOf(base.first().id)).statements)
        assertFalse(plan.narrowsStatements)
        // An answer goes in its place of the list.
        val ask = Ask(AskKind.Statement, base[1].id)
        assertEquals(listOf(base[1].id, extra.id), handOver(mine, peer.id, ends, listOf(ask)).statements)
    }

    @Test
    fun `a statement a plan spared is listed by no later plan and an ask that comes after is answered`() {
        val base = chain(3)
        val extra = add(base.last())
        val ends = endsToward(at(peer, common + base), giver.id)
        val peerHas = PeerHas()
        val mine = at(giver, common + base + extra)
        val first = planHandOver(mine, peer.id, ends, peerHas = peerHas).slice(mine, peerHas = peerHas)
        assertEquals(listOf(extra.id), first.statements)
        peerHas.handed(BundledIds().also { first.toBundles(idBytes(mine), it) })
        assertTrue(peerHas.wasSpared(base[1].id) && !peerHas.hasStatement(base[1].id))
        // The giver takes one more; the peer's ends are the same. The spared one is not listed again.
        val more = add(extra)
        val next = at(giver, common + base + extra + more)
        val second = planHandOver(next, peer.id, ends, peerHas = peerHas).slice(next, peerHas = peerHas)
        assertEquals(listOf(more.id), second.packed)
        assertEquals(listOf(more.id), second.statements)
        // An ask for it that comes after it was spared is answered all the same.
        val ask = Ask(AskKind.Statement, base[1].id)
        val asked = planHandOver(next, peer.id, ends, peerHas = peerHas)
            .slice(next, peerAsks = listOf(ask), peerHas = peerHas)
        assertEquals(listOf(more.id, base[1].id), asked.statements)
        assertTrue(ask in asked.answered)
    }

    @Test
    fun `a statement the peer asked for before the plan goes at its place and the answer sends nothing more`() {
        val base = chain(3)
        val extra = add(base.last())
        val ends = endsToward(at(peer, common + base), giver.id)
        val peerHas = PeerHas()
        val mine = at(giver, common + base + extra)
        // The ask waits past the slice's page: the app keeps what it asks for ([slice], `keep`).
        val ask = Ask(AskKind.Statement, base[1].id)
        val first = planHandOver(mine, peer.id, ends, peerHas = peerHas)
            .slice(mine, peerHas = peerHas, keep = setOf(base[1].id))
        assertEquals(listOf(base[1].id, extra.id), first.statements)
        peerHas.handed(BundledIds().also { first.toBundles(idBytes(mine), it) })
        // The giver takes one more and plans again; the ask is tried now and sends nothing.
        val more = add(extra)
        val next = at(giver, common + base + extra + more)
        val asked = planHandOver(next, peer.id, ends, peerHas = peerHas)
            .slice(next, peerAsks = listOf(ask), peerHas = peerHas)
        assertEquals(listOf(more.id), asked.statements)
        assertTrue(ask in asked.answered)
    }

    @Test
    fun `a statement that went and was spared is recorded once in either order`() {
        val id = account.id()
        val went = PeerHas().apply {
            addStatement(id)
            addSpared(id)
        }
        val spared = PeerHas().apply {
            addSpared(id)
            addStatement(id)
        }
        for (peerHas in listOf(went, spared)) {
            assertEquals(1, peerHas.size)
            assertTrue(peerHas.hasStatement(id) && !peerHas.wasSpared(id))
        }
    }

    @Test
    fun `a delta holds as many rows as the list before any was spared lets in`() {
        val other = account.deviceAdd(account.host)
        val base = chain(BUDGET_STATEMENTS)
        val removal = account.deviceRemove(other, lost = true).after(base.last())
        val extra = add(base.last())
        // With a removal that shuts someone out, and without: the rows are the list's either way.
        for (statements in listOf(common + other + base + removal, common + base + extra)) {
            val mine = budgeted(statements)
            val ends = endsToward(at(peer, statements - setOf(removal, extra)), giver.id)
            val listed = planHandOver(mine, peer.id, ends).slice(mine, budget = budget, keep = everything(mine))
            val spared = planHandOver(mine, peer.id, ends).slice(mine, budget = budget)
            assertEquals(ids(base.dropLast(1)), spared.spared.sorted())
            assertEquals(listed.statements, spared.packed)
            assertEquals(listed.entries, spared.entries)
            // Sized by what is sent alone, more rows would fit: the spared statements hold them back.
            val whole = planHandOver(mine, peer.id, ends).slice(mine)
            val sent = with(whole) {
                HandOver(basis, host, spared.statements, entries, payloads, asks, writers, removals)
            }
            assertTrue(budget.rows(sent, whole.entries.size) > spared.entries.size)
        }
    }

    @Test
    fun `a slice that spares nothing is the slice of the list`() {
        val base = chain(BUDGET_STATEMENTS)
        val mine = budgeted(common + base)
        // Two statements under one unknown tip: no proof, so nothing is spared.
        val ends = endsToward(at(peer, common + base + chain(2, from = base.last())), giver.id)
        val listed = planHandOver(mine, peer.id, ends).slice(mine, budget = budget, keep = everything(mine))
        val plain = planHandOver(mine, peer.id, ends).slice(mine, budget = budget)
        assertTrue(plain.spared.isEmpty())
        assertEquals(listed.parts(), plain.parts())
        assertEquals(plain.statements, plain.packed)
    }

    private val budget = SliceBudget(
        object : ObjectBytes {
            override fun header(id: Id) = PublicBytes(ByteArray(HEADER_BYTES))
            override fun statement(id: Id) = PublicBytes(ByteArray(STATEMENT_BYTES))
            override fun payload(id: Id) = PublicBytes(ByteArray(PAYLOAD_BYTES))
        },
        PADDED_BYTES,
    )

    /** The giver holding [statements] and [BUDGET_ROWS] entries of one item, each replacing the one before. */
    private fun budgeted(statements: List<Statement>): GiveQuestions {
        val item = account.id()
        val entries = ArrayList<EntryHeader>()
        repeat(BUDGET_ROWS) {
            val prev = entries.lastOrNull()
            entries += account.entry(giver, collection, item, prev = prev, replaces = setOfNotNull(prev))
        }
        return at(giver, statements, headers = entries)
    }

    private fun everything(questions: GiveQuestions): Set<Id> = questions.statements().statements.keys

    private companion object {
        const val BUDGET_STATEMENTS = 6
        const val BUDGET_ROWS = 10
        const val STATEMENT_BYTES = 2_000
        const val HEADER_BYTES = 512
        const val PAYLOAD_BYTES = 1_000
        const val PADDED_BYTES = 16 * 1024
    }
}
