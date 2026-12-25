package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.MAILBOX_SIGNED_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The host lowers what a guest may do: a `grant` to view, then a `revoke` of the one to edit. It is
 * no loss, and leaves no kept copy: in one arrival the grant counts before the
 * `revoke` signed after it, wherever the arrival has it, and a giver hands it first where the two
 * could go apart. Every other removal still goes first.
 */
class LoweredGrantTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val other = account.create()
    private val guest = account.personAdd().numbered(3)
    private val cy = account.personAdd().numbered(4)
    private val giver = account.deviceAdd(account.host)
    private val hostOther = account.deviceAdd(account.host)
    private val guestDevice = account.deviceAdd(guest.id)
    private val cyDevice = account.deviceAdd(cy.id)
    private val cyGone = account.deviceAdd(cy.id)
    private val edit = account.grant(collection, guest.id, GrantLevel.Edit).numbered(5)
    private val cyEdit = account.grant(collection, cy.id, GrantLevel.Edit).numbered(6)
    private val common: List<Statement> = listOf(collection.create, other.create, guest, cy, edit, cyEdit) +
        listOf(giver, hostOther, guestDevice, cyDevice, cyGone)

    // What the host signs after, with statements before, between and after the two.
    private val moreBefore = account.personAdd().numbered(7)
    private val view = account.grant(collection, guest.id, GrantLevel.View).numbered(8)
    private val lowered = account.revoke(edit, emptyMap()).numbered(9)
    private val cut = account.deviceCut(cyGone).numbered(10)
    private val moreAfter = account.personAdd().numbered(11)
    private val signed: List<Statement> = listOf(moreBefore, view, lowered, cut, moreAfter)

    // ---------------------------------------------------------------- one arrival

    @Test
    fun `a grant signed before the revoke of the other is no loss wherever the arrival has it`() {
        permutations(listOf(view, lowered, cut)).forEach { arrival ->
            val taken = guestTakes(common, arrival)
            assertEquals(emptyList(), taken.losses, "${arrival.map { it.base.n }}")
            assertEquals(AccessLevel.View, taken.statements.state.accessOf(guest.id, collection.id))
        }
    }

    @Test
    fun `one view grant is enough for a revoke of each of two edit grants`() {
        val second = account.grant(collection, guest.id, GrantLevel.Edit).numbered(7)
        val also = account.revoke(second, emptyMap()).numbered(10)
        permutations(listOf(view, lowered, also)).forEach { arrival ->
            assertEquals(emptyList(), guestTakes(common + second, arrival).losses, "${arrival.map { it.base.n }}")
        }
    }

    @Test
    fun `a grant signed after the revoke is still a loss when it comes after it`() {
        val again = account.grant(collection, guest.id, GrantLevel.View).numbered(10)
        val taken = guestTakes(common, listOf(lowered, again))
        assertEquals(listOf(lowered.id), taken.losses.map { it.statement })
        assertEquals(AccessLevel.View, taken.statements.state.accessOf(guest.id, collection.id))
    }

    @Test
    fun `a view grant that was revoked too is one loss`() {
        val gone = account.revoke(view, emptyMap()).numbered(10)
        permutations(listOf(view, lowered, gone)).forEach { arrival ->
            val losses = guestTakes(common, arrival).losses
            assertEquals(1, losses.size, "${arrival.map { it.base.n }}")
            assertEquals(setOf(collection.id), losses.single().collections)
        }
    }

    @Test
    fun `a grant of another collection or to someone else comes before nothing`() {
        val elsewhere = account.grant(other, guest.id, GrantLevel.View).numbered(8)
        val theirs = account.grant(collection, cy.id, GrantLevel.View).numbered(8)
        val taken = guestTakes(common, listOf(lowered, elsewhere, theirs))
        assertEquals(listOf(lowered.id), taken.losses.map { it.statement })
        assertEquals(setOf(collection.id), taken.losses.single().collections)
        // The other collection was not there to lose yet.
        assertEquals(false, elsewhere.id in taken.losses.single().statements.statements)
    }

    // ---------------------------------------------------------------- what goes apart

    @Test
    fun `a session hands the grant just before the revoke to the guest alone and removals first to all`() {
        val gives = questions(giver, account.host, common + signed)
        val shown = { device: DeviceAdd, person: Id -> endsToward(questions(device, person, common), giver.id) }
        assertEquals(
            listOf(view, lowered, cut, moreBefore, moreAfter).map { it.id },
            handOver(gives, guestDevice.id, shown(guestDevice, guest.id)).statements,
        )
        for ((device, person) in listOf(hostOther to account.host, cyDevice to cy.id)) {
            assertEquals(
                listOf(lowered, cut, moreBefore, view, moreAfter).map { it.id },
                handOver(gives, device.id, shown(device, person)).statements,
            )
        }
        // Its ends not known yet, the peer is sent the removals, and with them only the grant.
        assertEquals(listOf(view, lowered, cut).map { it.id }, handOver(gives, guestDevice.id, null).statements)
        assertEquals(listOf(lowered, cut).map { it.id }, handOver(gives, cyDevice.id, null).statements)
    }

    @Test
    fun `what a session hands is no loss wherever it is cut in two`() {
        val gives = questions(giver, account.host, common + signed)
        val shown = endsToward(questions(guestDevice, guest.id, common), giver.id)
        val handed = handOver(gives, guestDevice.id, shown).statements.map { id -> signed.single { it.id == id } }
        assertEquals(signed.toSet(), handed.toSet())
        for (at in 0..handed.size) assertNoLoss(listOf(handed.take(at), handed.drop(at)), "cut at $at")
    }

    @Test
    fun `an ask for the revoke alone is answered with the grant before it`() {
        val gives = questions(giver, account.host, common + signed)
        // Its rows are the giver's: by its ends it is owed nothing.
        val shown = endsToward(gives, guestDevice.id)
        val ask = Ask(AskKind.Statement, lowered.id)
        val answer = { peerHas: PeerHas? ->
            planHandOver(gives, guestDevice.id, shown, peerHas = peerHas)
                .slice(gives, peerAsks = listOf(ask), peerHas = peerHas)
        }
        assertEquals(listOf(view, lowered).map { it.id }, answer(null).statements)
        assertEquals(setOf(ask), answer(null).answered)
        // The session handed the grant before.
        val has = PeerHas().also { it.addStatement(view.id) }
        assertEquals(listOf(lowered.id), answer(has).statements)
        // To someone else the revoke goes alone.
        val theirs = planHandOver(gives, cyDevice.id, endsToward(gives, cyDevice.id))
            .slice(gives, peerAsks = listOf(ask))
        assertEquals(listOf(lowered.id), theirs.statements)
    }

    @Test
    fun `items of one statement each leave the grant before the revoke`() {
        val gives = questions(giver, account.host, common + signed)
        val shown = endsToward(questions(guestDevice, guest.id, common), giver.id)
        val owed = owedByEnds(gives, guestDevice.id, shown, limit = 0, statementLimit = signed.size)
        assertEquals(listOf(view, lowered, cut, moreBefore, moreAfter).map { it.id }, owed.statements)
        // As the outbox gives them: the removals first.
        val rows = listOf(lowered, cut, moreBefore, view, moreAfter).map { it.id }
        val leaving = leave(gives, rows)
        assertEquals(owed.statements, leaving.items.map { it.statements.single() })
        assertNoLoss(leaving.items.map { item -> held(item, signed) }, "an item for each")
    }

    @Test
    fun `a leave that is owed the revoke alone holds the grant before it and ticks off the revoke`() {
        val gives = questions(giver, account.host, common + signed)
        val leaving = leave(gives, listOf(lowered.id))
        assertEquals(listOf(listOf(view), listOf(lowered)), leaving.items.map { held(it, signed) })
        assertEquals(listOf(emptyList(), listOf(lowered.id)), leaving.items.map { it.statements })
        assertEquals(emptyList(), leaving.bySession + leaving.notLeft)
        // A grant larger than an item, or gone, was not owed: it is not ticked off either.
        for (size in listOf(MAILBOX_SIGNED_LIMIT, null)) {
            val without = leave(gives, listOf(lowered.id), SizedStatements { if (it == view.id) size else SIZE })
            assertEquals(listOf(listOf(lowered.id)), without.items.map { it.statements })
            assertEquals(emptyList(), without.bySession + without.notLeft)
        }
    }

    @Test
    fun `a repair page that a revoke goes in ahead of its place leaves the grant before it`() {
        // The revoke is the host's only tip: it goes first in any page, wherever the repair stands.
        val rest = common + listOf(moreBefore, view, cut, moreAfter)
        val tip = lowered.copy(base = lowered.base.copy(n = 12u, prev = hosts(rest)))
        val shown = endsToward(questions(guestDevice, guest.id, common), giver.id)
        val gives = questions(giver, account.host, rest + tip)
        assertEquals(listOf(tip.id), endsToward(gives, guestDevice.id).statements.getValue(account.host).tips)
        for (after in listOf(null, view, tip, cut, moreBefore)) {
            val place = RepairPlace(after = after?.id, from = after?.id)
            val page = owedByEnds(gives, guestDevice.id, shown, limit = 0, statementLimit = 2, place = place)
            assertEquals(tip.id, page.statements.first())
            val left = leave(gives, page.statements).items.flatMap { held(it, rest + tip) }
            assertEquals(1, left.indexOf(tip) - left.indexOf(view), "from after ${after?.base?.n}")
        }
    }

    @Test
    fun `a revoke the entries need is left after the grant`() {
        // Both are behind the host's only tip, and the page starts past them.
        val rest = common + listOf(moreBefore, view, lowered, cut)
        val tip = moreAfter.copy(base = moreAfter.base.copy(prev = hosts(rest)))
        val entry = account.entry(giver, collection, account.id())
        val gives = MemoryGiveQuestions.of(account.holdings(account.host, giver, rest + tip, listOf(entry)))
        val shown = endsToward(questions(guestDevice, guest.id, common), giver.id)
        val place = RepairPlace(after = cut.id, from = cut.id)
        val page = owedByEnds(gives, guestDevice.id, shown, limit = 1, statementLimit = 4, place = place)
        assertEquals(listOf(entry.id), page.entries)
        assertEquals(listOf(tip, lowered, moreBefore, view).map { it.id }, page.statements)
        val short = page.statements - view.id
        assertEquals(
            listOf(view, lowered, moreBefore, tip),
            leave(gives, short).items.flatMap { held(it, rest + tip) },
        )
    }

    /**
     * The guest's device shows the same ends all along, and the giver comes to hold another
     * statement at some page of a cycle: the `revoke` of the grant that went first, which then goes
     * first no more, or the `revoke` that makes a grant go first. No place of the rest moves.
     */
    @Test
    fun `a cycle holds each place once also where a grant comes to go first or no more in the middle of it`() {
        val more = List(3) { account.deviceCut(cyGone).numbered(12 + it) } +
            List(3) { account.personAdd().numbered(16 + it) }
        val rest = signed + more
        val gone = account.revoke(view, emptyMap()).numbered(20)
        val shown = endsToward(questions(guestDevice, guest.id, common), giver.id)
        for ((later, before) in listOf(gone to rest, lowered to rest - lowered)) {
            val tip = account.personAdd().numbered(19).let {
                it.copy(base = it.base.copy(prev = hosts(common + before)))
            }
            // The tips, which its ends do not show, go in each page.
            val places = (before - later).map { it.id }
            for ((limit, at) in (2..5).flatMap { limit -> (0..rest.size).map { limit to it } }) {
                val message = "n ${later.base.n} at page $at of $limit"
                val held = cycle(shown, limit, message) { page ->
                    common + before + tip + if (page >= at) listOf(later) else emptyList()
                }
                assertEquals(emptyList(), places.filter { it !in held }, "$message: skipped")
                assertEquals(places.size, held.count { it in places }, "$message: held again")
            }
        }
    }

    // ---------------------------------------------------------------- support

    /** Each statement as its id, filled up to its [size]; null for one that is gone. */
    private class SizedStatements(private val size: (Id) -> Int?) : ObjectBytes {
        override fun statement(id: Id) =
            size(id)?.let { size -> PublicBytes(ByteArray(size).also { id.toByteArray().copyInto(it) }) }

        override fun header(id: Id): PublicBytes? = null

        override fun payload(id: Id): PublicBytes? = null
    }

    /**
     * What the pages of a whole cycle hold, of [limit] statements each, for the guest's device that
     * shows [shown] all along; at each page the giver holds what [holds] says for it.
     */
    private fun cycle(
        shown: Ends,
        limit: Int,
        message: String,
        holds: (Int) -> List<Statement>,
    ): List<Id> {
        val held = ArrayList<Id>()
        var place = RepairPlace()
        var page = 0
        while (!place.done) {
            val gives = questions(giver, account.host, holds(page))
            val owed = owedByEnds(gives, guestDevice.id, shown, limit = 0, statementLimit = limit, place = place)
            assertTrue(owed.statements.size <= limit, message)
            assertNotEquals(place, owed.place, "$message: the repair stands still")
            held += owed.statements
            place = checkNotNull(owed.place)
            page += 1
        }
        return held
    }

    /** What the giver of [gives] leaves the guest's device of [statements], an item for each. */
    private fun leave(
        gives: GiveQuestions,
        statements: List<Id>,
        bytes: ObjectBytes = SizedStatements { SIZE },
    ): Leaving = leaveItems(gives, bytes, guestDevice.id, statements, emptyList(), withEnds = false)

    /** The statements [item] holds, by [SizedStatements], of [among]: also those that were not owed. */
    private fun held(
        item: LeftItem,
        among: List<Statement>,
    ): List<Statement> = item.bundle.statements.map { bytes ->
        among.single { it.id.toByteArray().contentEquals(bytes.toByteArray().copyOf(it.id.toByteArray().size)) }
    }

    /** The host's statements among [statements], the `genesis` too. */
    private fun hosts(statements: List<Statement>): Set<Id> =
        (statements + account.genesis).filter { it.by == account.host }.mapTo(HashSet()) { it.id }

    private fun questions(
        device: DeviceAdd,
        person: Id,
        statements: List<Statement>,
    ) = MemoryGiveQuestions.of(account.holdings(person, device, statements, emptyList()))

    /** What the guest's device, which holds [held], makes of one arrival of [statements]. */
    private fun guestTakes(
        held: List<Statement>,
        statements: List<Statement>,
    ): StatementsTaken = takeStatements(questions(guestDevice, guest.id, held), statements)

    /** The guest's device loses nothing by [arrivals], one after another, and views the collection in the end. */
    private fun assertNoLoss(
        arrivals: List<List<Statement>>,
        message: String,
    ) {
        var holdings: Holdings = account.holdings(guest.id, guestDevice, common, emptyList())
        for (arrival in arrivals) {
            val taken = takeStatements(MemoryGiveQuestions.of(holdings), arrival)
            assertEquals(emptyList(), taken.losses, message)
            holdings = holdings.copy(statements = taken.statements.statements)
        }
        assertEquals(AccessLevel.View, StatementsHeld.of(holdings).state.accessOf(guest.id, collection.id), message)
    }

    private fun PersonAdd.numbered(n: Int) = copy(base = base.copy(n = n.toULong()))

    private fun Grant.numbered(n: Int) = copy(base = base.copy(n = n.toULong()))

    private fun Revoke.numbered(n: Int) = copy(base = base.copy(n = n.toULong()))

    private fun DeviceCut.numbered(n: Int) = copy(base = base.copy(n = n.toULong()))

    private fun <T> permutations(of: List<T>): List<List<T>> = if (of.isEmpty()) {
        listOf(emptyList())
    } else {
        of.flatMap { first -> permutations(of - first).map { listOf(first) + it } }
    }

    private companion object {
        /** Two statements of this size do not fit an item. */
        const val SIZE = 150_000
    }
}
