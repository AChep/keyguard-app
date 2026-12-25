package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.CutReference
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import com.artemchep.keyguard.feature.nativeaccount.session.SessionOut
import com.artemchep.keyguard.feature.nativeaccount.session.SessionView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a device knows it lacks of the statement kind, and whom it asks for it, in a session's
 * hand-over.
 */
class StatementAsksTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val giver = account.deviceAdd(account.host)
    private val peer = account.deviceAdd(account.host)
    private val common: List<Statement> = listOf(collection.create, guest, grant, giver, peer)

    /** A `deviceAdd` of [person] numbered [n], naming [prev] in `prev`. */
    private fun numbered(
        person: Id,
        n: Int,
        vararg prev: Statement,
    ): DeviceAdd {
        val add = account.deviceAdd(person)
        return add.copy(base = add.base.copy(n = n.toULong(), prev = prev.mapTo(HashSet()) { it.id }))
    }

    /** [count] `deviceAdd` statements of the host, each naming the one before. */
    private fun run(count: Int): List<DeviceAdd> {
        val out = ArrayList<DeviceAdd>()
        repeat(count) { out += numbered(account.host, it + 2, *out.takeLast(1).toTypedArray()) }
        return out
    }

    private fun stateOf(
        statements: List<Statement>,
        keptBeside: List<Statement> = emptyList(),
        foundVoid: Set<Id> = emptySet(),
    ): GiverState = GiverState.of(
        StatementsHeld(
            account = account.account,
            person = account.host,
            device = giver.id,
            statements = (listOf(account.genesis) + statements).associateBy { it.id },
            keptBeside = keptBeside.associateBy { it.id },
            foundVoid = foundVoid,
        ),
        TEST_ENDS_PRIMITIVES,
    )

    private fun questions(statements: List<Statement>) =
        MemoryGiveQuestions.of(account.holdings(account.host, giver, statements, emptyList()))

    // ------------------------------------------------------------------------ the ask set

    @Test
    fun `required cut links repair a missing middle page even with no advisory tips`() {
        val ids = List(3) { account.id() }
        val pages = ids.mapIndexed { index, id ->
            CutPage(
                base = account.base(id),
                scope = CutScope.Person,
                target = guest.id,
                index = index.toULong(),
                previous = ids.getOrNull(index - 1),
                last = listOf(account.id()),
                fragments = emptyList(),
            )
        }
        val removal = PersonRemove(
            account.base(account.id()),
            guest.id,
            emptySet(),
            emptyMap(),
            KeysPart.Empty,
            CutReference(ids.last(), 3u),
        )
        assertEquals(listOf(ids.last()), lackingStatementIds(stateOf(common + removal))[account.host])
        val partial = stateOf(common + removal + pages.first() + pages.last())
        assertEquals(listOf(ids[1]), lackingStatementIds(partial)[account.host])
        assertEquals(emptyMap(), lackingStatementIds(partial, notAsked = setOf(ids[1])))
        assertEquals(emptyMap(), lackingStatementIds(stateOf(common + removal + pages)))
    }

    @Test
    fun `a merged fork a missing first statement and a hole behind a run are asked for`() {
        // A fork of the host: X and Y each name A; Z names both. The device holds A, X and Z.
        val a = numbered(account.host, 2)
        val x = numbered(account.host, 3, a)
        val y = numbered(account.host, 3, a)
        val z = numbered(account.host, 4, x, y)
        assertEquals(mapOf(account.host to listOf(y.id)), lackingStatementIds(stateOf(common + a + x + z)))
        // The guest's first statement is missing: the second names it.
        val first = numbered(guest.id, 1)
        val second = numbered(guest.id, 2, first)
        assertEquals(mapOf(guest.id to listOf(first.id)), lackingStatementIds(stateOf(common + second)))
        // A hole behind a run of ten.
        val ten = run(10)
        val hole = ten[5]
        assertEquals(mapOf(account.host to listOf(hole.id)), lackingStatementIds(stateOf(common + (ten - hole))))
    }

    @Test
    fun `void kept beside waiting refused for good and cut short ask nothing`() {
        val ten = run(4)
        val missing = ten[1]
        val held = common + (ten - missing)
        assertEquals(listOf(missing.id), lackingStatementIds(stateOf(held)).values.flatten())
        assertEquals(emptyMap(), lackingStatementIds(stateOf(held, foundVoid = setOf(missing.id))))
        assertEquals(emptyMap(), lackingStatementIds(stateOf(held, keptBeside = listOf(missing))))
        // Waiting in the inbox, read or not: an ask brings the same bytes.
        assertEquals(emptyMap(), lackingStatementIds(stateOf(held), listOf(WaitingStatement(missing.id, null))))
        assertEquals(emptyMap(), lackingStatementIds(stateOf(held), notAsked = setOf(missing.id)))
        // A `prev` cut short names nothing: nothing is known of what it left out.
        val cut = numbered(account.host, 9)
        assertEquals(emptyMap(), lackingStatementIds(stateOf(common + ten.take(1) + cut)))
    }

    @Test
    fun `a statement that waits for its signer's personAdd asks for it under the host`() {
        val other = account.personAdd()
        val waits = numbered(other.id, 1)
        val lacking = lackingStatementIds(stateOf(common), listOf(WaitingStatement(waits.id, other.id)))
        assertEquals(mapOf(account.host to listOf(other.id)), lacking)
        // One this build cannot read tells no signer, and asks nothing.
        assertEquals(emptyMap(), lackingStatementIds(stateOf(common), listOf(WaitingStatement(waits.id, null))))
        // A personAdd held asks nothing.
        val held = lackingStatementIds(stateOf(common + other), listOf(WaitingStatement(waits.id, other.id)))
        assertEquals(emptyMap(), held)
    }

    // ------------------------------------------------------------------------ whom to ask

    @Test
    fun `a peer whose row of the signer is this device's is not asked one with no row is`() {
        val ten = run(4)
        val first = numbered(guest.id, 1)
        val guests = listOf(first, numbered(guest.id, 2, first))
        val state = stateOf(common + (ten - ten[1]) + guests[1])
        val lacking = lackingStatementIds(state)
        assertEquals(setOf(account.host, guest.id), lacking.keys)
        val mine = state.statementRows
        // Not known: every id, the host's first.
        assertEquals(listOf(ten[1].id, guests[0].id), statementAsksToward(lacking, account.host, mine, null))
        // The host's row is this device's: the peer holds the same, and cannot help.
        val equalHost = mapOf(account.host to mine.getValue(account.host))
        assertEquals(listOf(guests[0].id), statementAsksToward(lacking, account.host, mine, equalHost))
        // Another row of the guest: asked; no row of the host: asked too.
        val other = mapOf(guest.id to mine.getValue(guest.id).copy(digest = PublicBytes(ByteArray(32))))
        assertEquals(listOf(ten[1].id, guests[0].id), statementAsksToward(lacking, account.host, mine, other))
    }

    // ------------------------------------------------------------------------ in a session

    @Test
    fun `a session sends its statement asks a page a slice also with no row and keeps them all open`() {
        val due = (1..STATEMENT_ASKS_LIMIT + 44).map { account.id() }
        val asks = StatementAsks(lacking = due + account.id(), due = due)
        val questions = questions(common)
        val ends = endsToward(questions, peer.id)
        val plan = planHandOver(questions, peer.id, ends, statementAsks = asks)
        assertTrue(plan.rows.isEmpty())
        val open = plan.lacking.filter { it.kind == AskKind.Statement }
        assertEquals(asks.lacking.map { Ask(AskKind.Statement, it) }, open)
        val slices = mutableListOf<HandOver>()
        while (plan.hasMore && slices.size < 4) slices += plan.slice(questions)
        val pages = slices.map { slice -> slice.asks.count { it.kind == AskKind.Statement } }
        assertEquals(listOf(STATEMENT_ASKS_LIMIT, 44), pages)
        assertEquals(due, slices.flatMap { it.asks }.map { it.entry })
        assertFalse(plan.hasMore)
    }

    @Test
    fun `asks sent and not answered stay open in the session also those no longer due`() {
        val first = (1..STATEMENT_ASKS_LIMIT + 4).map { account.id() }
        val header = Ask(AskKind.Header, account.id())
        val questions = questions(common)
        val ends = endsToward(questions, peer.id)
        val session = opened(ends)
        // A plan of all of them, sent in two slices.
        val asks = StatementAsks(lacking = first, due = first)
        val plan = planHandOver(questions, peer.id, ends, statementAsks = asks)
        while (plan.hasMore) {
            val slice = plan.slice(questions)
            session.send(listOf(Bundle(asks = slice.asks + header)), slice.lacking + header)
        }
        assertEquals(first.map { Ask(AskKind.Statement, it) }.toSet() + header, session.asksSent)
        // The next plan: the first answered, the rest in their wait, none due. Each still lacked stays open.
        val later = StatementAsks(lacking = first.drop(1), due = emptyList())
        val next = planHandOver(questions, peer.id, ends, session.asksSent, statementAsks = later)
        val slice = next.slice(questions)
        assertEquals(emptyList(), slice.asks)
        session.send(emptyList(), slice.lacking)
        assertEquals(first.drop(1).map { Ask(AskKind.Statement, it) }.toSet(), session.asksSent)
    }

    @Test
    fun `a statement asked for goes alone where held and once`() {
        val ten = run(4)
        val questions = questions(common + ten)
        val ends = endsToward(questions, peer.id)
        val asked = Ask(AskKind.Statement, ten[1].id)
        val unknown = Ask(AskKind.Statement, account.id())
        val plan = planHandOver(questions, peer.id, ends)
        val slice = plan.slice(questions, peerAsks = listOf(asked, unknown))
        assertEquals(listOf(ten[1].id), slice.statements)
        assertEquals(setOf(asked), slice.answered)
        // Handed in this session already: answered with nothing sent.
        val has = PeerHas().also { it.addStatement(ten[1].id) }
        val again = planHandOver(questions, peer.id, ends, peerHas = has)
            .slice(questions, peerAsks = listOf(asked), peerHas = has)
        assertEquals(emptyList(), again.statements)
        assertEquals(setOf(asked), again.answered)
    }

    // ------------------------------------------------------------------------ by mailbox

    /**
     * What a giver leaves with asks: a page of them in its first item, beside its ends, also
     * where nothing is owed; below the account's minimum the same, and nothing owed goes.
     */
    @Test
    fun `a leave holds a page of statement asks in its first item also below the minimum`() {
        val asks = (1..STATEMENT_ASKS_LIMIT + 44).map { account.id() }
        val questions = questions(common)
        val leaving = leaveItems(questions, idBytes(questions), peer.id, emptyList(), emptyList(), asks = asks)
        assertEquals(asks.take(STATEMENT_ASKS_LIMIT), leaving.asksLeft)
        assertEquals(1, leaving.items.size)
        val first = leaving.items.single().bundle
        assertEquals(asks.take(STATEMENT_ASKS_LIMIT).map { Ask(AskKind.Statement, it) }, first.asks)
        assertTrue(leaving.endsLeft && !first.ends.isEmpty)
        // Below the minimum: the asks and the ends, and nothing owed.
        val raised = questions(common + account.settings(2uL))
        val below = leaveItems(raised, idBytes(raised), peer.id, listOf(giver.id), emptyList(), asks = asks.take(1))
        assertEquals(listOf(giver.id), below.notLeft)
        assertEquals(asks.take(1), below.asksLeft)
        assertEquals(listOf(asks.take(1).map { Ask(AskKind.Statement, it) }), below.items.map { it.bundle.asks })
        assertTrue(below.items.single().bundle.statements.isEmpty())
    }

    /** A session past its Hellos, with the peer's ends [ends], as this device's own. */
    private fun opened(ends: Ends): Session {
        val view = SessionView(peerActive = true, ends = ends, digest = ends.digest(TEST_ENDS_PRIMITIVES))
        val session = Session(primitives = TEST_ENDS_PRIMITIVES)
        session.open(view, now = 0)
        val hello = SessionMessage.Hello(listOf(1uL), listOf(1uL), view.digest)
        session.receive(hello).filterIsInstance<SessionOut.HandOver>()
        return session
    }
}
