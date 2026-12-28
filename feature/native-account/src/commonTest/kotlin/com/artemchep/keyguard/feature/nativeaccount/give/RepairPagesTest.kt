package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * When a person's row differs, the mailbox repairs it one page at a time.
 * Missing tips and removals needed for the entries take priority. Equal rows establish that the
 * receiver already holds that person's removals.
 *
 * While other statements remain, priority work can use at most half a page. Any excess tips and
 * removals join the rotation. Each position in the rotation must be visited once per cycle even as
 * the set changes.
 */
class RepairPagesTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val giver = account.deviceAdd(account.host)
    private val receiver = account.deviceAdd(account.host)
    private val common: List<Statement> = listOf(collection.create, guest, grant, giver, receiver)

    /** [statement] numbered [n], naming [prev] in `prev`. */
    private fun <T : Statement> T.after(
        n: Int,
        vararg prev: Statement,
    ): Statement {
        val numbered: StatementBase = base.copy(n = n.toULong(), prev = prev.mapTo(HashSet()) { it.id })
        return when (this) {
            is DeviceAdd -> copy(base = numbered)
            is DeviceRemove -> copy(base = numbered)
            else -> error("Not a statement a test chains.")
        }
    }

    /**
     * [count] `deviceAdd` statements of the guest, each naming the one before in `prev`, numbered
     * from 1. Where [merge] is given, the statement after it names the one before it too: a
     * receiver that lacks it shows the same tips.
     */
    private fun chain(
        count: Int,
        merge: Int? = null,
    ): List<Statement> {
        val chain = ArrayList<Statement>()
        repeat(count) { index ->
            val prev = listOfNotNull(
                chain.getOrNull(index - 1),
                chain.getOrNull(index - 2).takeIf { merge != null && index - 1 == merge },
            )
            chain += account.deviceAdd(guest.id).after(index + 1, *prev.toTypedArray())
        }
        return chain
    }

    private fun questions(
        device: DeviceAdd,
        statements: List<Statement>,
        headers: List<EntryHeader> = emptyList(),
    ) = MemoryGiveQuestions.of(account.holdings(account.host, device, statements, headers))

    /** The ends the receiver shows the giver, holding [statements] and [headers]. */
    private fun shownBy(
        statements: List<Statement>,
        headers: List<EntryHeader> = emptyList(),
    ): Ends = endsToward(questions(receiver, statements, headers), giver.id)

    private fun owed(
        questions: GiveQuestions,
        shown: Ends,
        place: RepairPlace?,
        limit: Int = PAGE,
    ): Owed = owedByEnds(questions, receiver.id, shown, limit = PAGE, statementLimit = limit, place = place)

    @Test
    fun `a statement missing behind equal tips past the first page goes in the second`() {
        val guests = chain(GUESTS, merge = MISSING)
        val missing = guests[MISSING]
        val gives = questions(giver, common + guests)
        var holds = common + guests - missing
        var shown = shownBy(holds)
        val row = endsToward(gives, receiver.id).statements.getValue(guest.id)
        assertEquals(row.tips, shown.statements.getValue(guest.id).tips)
        assertNotEquals(row, shown.statements.getValue(guest.id))

        val pages = mutableListOf<List<Id>>()
        var place = RepairPlace()
        while (missing in guests - holds.toSet() && pages.size < REPORTS) {
            val owed = owed(gives, shown, place)
            pages += owed.statements
            place = checkNotNull(owed.place)
            holds = (holds + guests.filter { it.id in owed.statements }).distinct()
            shown = shownBy(holds)
        }
        assertEquals(listOf(PAGE, GUESTS - 1 - PAGE), pages.map { it.size })
        assertTrue(missing.id !in pages.first())
        assertEquals((guests - guests.last()).map { it.id }.toSet(), pages.flatten().toSet())
        assertEquals(pages.flatten().size, pages.flatten().toSet().size, "A page held a statement again.")
        // Filled: the rows are equal, and nothing is owed.
        assertEquals(row, shown.statements.getValue(guest.id))
        assertEquals(emptyList(), owed(gives, shown, place).statements)
    }

    @Test
    fun `ends whose row never changes are paged the rest once then only the tips they do not show`() {
        val guests = chain(GUESTS)
        val gives = questions(giver, common + guests)
        val mine = endsToward(gives, receiver.id)
        val row = mine.statements.getValue(guest.id)
        // The receiver shows another digest of the guest, report after report: a difference that never goes.
        val shown = Ends.of(mine.statements + (guest.id to row.copy(digest = PublicBytes(ByteArray(32)))), mine.chains)
        var place = RepairPlace()
        val pages = List(4) {
            val owed = owed(gives, shown, place)
            place = checkNotNull(owed.place)
            owed.statements
        }
        assertEquals(listOf(PAGE, GUESTS - 1 - PAGE, 0, 0), pages.map { it.size })
        assertEquals((guests - guests.last()).map { it.id }.toSet(), pages.flatten().toSet())
        // A new tip of the giver, which the ends do not show, goes alone.
        val later = account.deviceAdd(guest.id).after(GUESTS + 1, guests.last())
        val more = questions(giver, common + guests + later)
        assertEquals(listOf(later.id), owed(more, shown, place).statements)
        // A live session sends the whole list.
        assertEquals(GUESTS, handOver(more, receiver.id, shown).statements.size)
    }

    @Test
    fun `a page holds the tips not shown then the removals the entries need then the rest from after the place`() {
        val guests = chain(GUESTS_FEW)
        val writer = guests.first() as DeviceAdd
        // The guest removes its second device, and signs one more after it: the removal is no tip.
        val removal = account.deviceRemove(guests[1] as DeviceAdd, lost = false)
            .let { it.copy(base = it.base.copy(n = (GUESTS_FEW + 1).toULong(), prev = setOf(guests.last().id))) }
        val last = account.deviceAdd(guest.id).after(GUESTS_FEW + 2, removal)
        val entry = account.entry(writer, collection, account.id(), auth = grant.id)
        val gives = questions(giver, common + guests + removal + last, listOf(entry))
        // The receiver holds the first half of the guest's chain, and not the entry.
        val shown = shownBy(common + guests.take(GUESTS_FEW / 2))
        // A cycle that starts after the statement at AFTER: the whole round from there.
        val place = RepairPlace(after = guests[AFTER].id, from = guests[AFTER].id)
        val owed = owed(gives, shown, place, limit = SMALL_PAGE)
        assertEquals(listOf(entry.id), owed.entries)
        val rest = guests.drop(AFTER + 1).map { it.id } + guests.take(GUESTS_FEW / 2 - 1).map { it.id }
        val expected = listOf(last.id, removal.id) + rest.take(SMALL_PAGE - 2)
        assertEquals(expected, owed.statements)
        assertEquals(RepairPlace(after = expected.last(), from = guests[AFTER].id), owed.place)
        // With no place, a session's order from the start, as a session packs it.
        val session = handOver(gives, receiver.id, shown)
        assertEquals(session.packed.take(SMALL_PAGE), owed(gives, shown, null, SMALL_PAGE).statements)
        // A live session hands only what the receiver lacks: its row proves it holds the first half.
        val lacked = listOf(removal) + guests.drop(GUESTS_FEW / 2) + last
        assertEquals(lacked.map { it.id }, session.statements)
    }

    @Test
    fun `only tips still open in the cycle release a reserved place when taken first`() {
        val tips = List(5) { account.deviceAdd(guest.id).after(it + 1) }
        val gives = questions(giver, common + tips)
        val shown = shownBy(common)
        val ids = tips.map { it.id }
        val place = RepairPlace(after = ids[2]) // Only the last two tips are still open.

        val empty = owed(gives, shown, place, limit = 0)
        assertTrue(empty.statements.isEmpty())
        assertEquals(place, empty.place)

        // The third tip would crowd out the one place reserved for the rest.
        val short = owed(gives, shown, place, limit = 3)
        assertEquals(listOf(ids[0], ids[1], ids[3]), short.statements)
        assertEquals(RepairPlace(after = ids[3]), short.place)

        // Both open tips fit in the head, so the rest never moves the cursor.
        val full = owed(gives, shown, place, limit = 5)
        assertEquals(ids, full.statements)
        assertEquals(place.copy(done = true), full.place)
    }

    /**
     * The giver holds more tips of the guest that the receiver does not show than a page holds,
     * and the ends never change: half of each page still goes to the rest, until each of it went
     * once; then the tips fill the page.
     */
    @Test
    fun `tips the receiver does not show take at most half a page while the rest has places left`() {
        val lone = List(LONE) { account.deviceAdd(guest.id).after(LONE_FROM + it) }
        val guests = chain(GUESTS_FEW / 2)
        val interior = guests.dropLast(1).map { it.id }
        val gives = questions(giver, common + guests + lone)
        val shown = shownBy(common)
        val tips = (lone.map { it.id } + guests.last().id).toSet()
        var place = RepairPlace()
        val pages = List(REPORTS) {
            val owed = owed(gives, shown, place, limit = SMALL_PAGE)
            place = checkNotNull(owed.place)
            owed.statements
        }
        // The first page: half tips, half the rest; the second, the rest's last places.
        assertEquals(SMALL_PAGE / 2, pages[0].count { it in tips })
        assertEquals(interior, pages.take(2).flatten().filter { it !in tips })
        assertTrue(place.done)
        // Then the tips alone, a whole page of them.
        assertEquals(SMALL_PAGE, pages[2].count { it in tips })
        assertEquals(emptyList(), pages.drop(2).flatten().filter { it !in tips })
    }

    /**
     * The giver holds more tips of the guest that the receiver does not show than two pages hold,
     * none of which it ever takes (as where each is larger than an item), and the ends never
     * change. The tips the head leaves out go with the rest, from after the place: every tip,
     * the last one too, goes within one cycle.
     */
    @Test
    fun `tips past a page of tips that never go each go within one cycle`() {
        val lone = List(LONE_MANY) { account.deviceAdd(guest.id).after(LONE_FROM + it) }
        val gives = questions(giver, common + lone)
        val shown = shownBy(common)
        var place = RepairPlace()
        val offered = HashSet<Id>()
        while (!place.done && offered.size < LONE_MANY + 1) {
            val owed = owed(gives, shown, place, limit = SMALL_PAGE)
            assertTrue(owed.statements.size <= SMALL_PAGE)
            place = checkNotNull(owed.place)
            offered += owed.statements
        }
        assertTrue(place.done)
        assertEquals(emptyList(), lone.map { it.id }.filter { it !in offered }, "A tip never went.")
    }

    /**
     * The receiver lacks every statement of the guest, and its ends never change. The first page
     * holds the guest's removals and its first statement from the rest. Then the giver comes to
     * hold an entry of the guest's that the receiver lacks: the removals become those the entry
     * needs, and leave the rest. Each place of the rest still goes once in the cycle, the last
     * ones too, before it is done.
     */
    @Test
    fun `a cycle holds each place of the rest once also where the rest lost places it held`() {
        val guests = chain(GUESTS_FEW - 4)
        val first = account.deviceRemove(guests[0] as DeviceAdd, lost = false).after(GUESTS_FEW - 3, guests.last())
        val second = account.deviceRemove(guests[1] as DeviceAdd, lost = false).after(GUESTS_FEW - 2, first)
        val tip = account.deviceAdd(guest.id).after(GUESTS_FEW - 1, second)
        val statements = common + guests + first + second + tip
        val entry = account.entry(guests[2] as DeviceAdd, collection, account.id(), auth = grant.id)
        val shown = shownBy(common)
        var place = RepairPlace()
        val pages = mutableListOf<List<Id>>()
        repeat(REPORTS * 2) { report ->
            // From the second report, the giver holds the entry: the removals go with it.
            val gives = questions(giver, statements, if (report == 0) emptyList() else listOf(entry))
            val owed = owed(gives, shown, place, limit = SMALL_PAGE - 2)
            place = checkNotNull(owed.place)
            pages += owed.statements
        }
        assertEquals(listOf(first.id, second.id, guests[0].id), pages[0].filter { it != tip.id })
        val offered = pages.flatten().toSet()
        assertEquals(emptyList(), guests.map { it.id }.filter { it !in offered }, "A place of the rest never went.")
        assertTrue(place.done)
    }

    @Test
    fun `with equal rows the host's removals are owed by mailbox and session only while the ends are not known`() {
        // The host removed a device, and signed after it: the removal is no tip.
        val gone = account.deviceAdd(account.host)
        val removal = account.deviceRemove(gone, lost = false)
        val later = account.deviceAdd(account.host).after(2, removal)
        val statements = common + gone + removal + later
        // The receiver lacks an entry the giver wrote: an item of it names the host's removals.
        val entry = account.entry(giver, collection, account.id())
        val gives = questions(giver, statements, listOf(entry))
        val shown = shownBy(statements)
        assertEquals(endsToward(gives, receiver.id).statements, shown.statements)

        val owed = owed(gives, shown, null)
        assertEquals(listOf(entry.id), owed.entries)
        assertEquals(emptyList(), owed.statements)
        assertEquals(emptyList(), owed(gives, shown, RepairPlace()).statements)
        val handed = handOver(gives, receiver.id, shown)
        assertEquals(listOf(entry.id), handed.entries.map { it.entry })
        assertEquals(emptyList(), handed.statements)
        assertEquals(listOf(removal.id), handed.removals[account.host])
        // Ends not known yet: a session hands the host's removals, which its bundle names.
        assertEquals(listOf(removal.id), handOver(gives, receiver.id, null).statements)
    }

    private companion object {
        /** A page, as the app asks for one (`NATIVE_OWED_STATEMENTS`). */
        const val PAGE = 512
        const val GUESTS = 600

        /** The statement of the guest the receiver lacks: past the first page. */
        const val MISSING = 549
        const val GUESTS_FEW = 12
        const val AFTER = 8
        const val SMALL_PAGE = 6

        /** Statements of the guest that name none and that none names: each is a tip. */
        const val LONE = 8
        const val LONE_FROM = 100

        /** More lone tips than two small pages hold. */
        const val LONE_MANY = 2 * SMALL_PAGE + 1

        /** The reports a test watches at most. */
        const val REPORTS = 4
    }
}
