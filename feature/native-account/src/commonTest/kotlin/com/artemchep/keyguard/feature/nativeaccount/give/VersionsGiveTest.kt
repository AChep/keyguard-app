package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.endsOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A device whose build is below the account's minimum version hands nothing
 * to anyone, answers no ask and leaves nothing in a mailbox, and still shows its ends, asks and
 * takes; and a peer's ends that name what this build can never take neither keep a session from
 * settling nor make it ask again.
 */
class VersionsGiveTest {
    private val account = TestAccount(AccountType.Shareable, idSize = 32)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val hostDevice = account.deviceAdd(account.host)
    private val guestDevice = account.deviceAdd(guest.id)
    private val missing = account.entry(hostDevice, collection, account.id())
    private val entry = account.entry(hostDevice, collection, account.id(), replaces = setOf(missing))
    private val statements = listOf(collection.create, guest, grant, hostDevice, guestDevice)
    private val serving = account.holdings(account.host, hostDevice, statements, listOf(entry))
    private val below = account.holdings(account.host, hostDevice, statements + account.settings(2uL), listOf(entry))

    private val bytes = object : ObjectBytes {
        override fun statement(id: Id) = PublicBytes(ByteArray(200))

        override fun header(id: Id) = PublicBytes(ByteArray(400))

        override fun payload(id: Id) = PublicBytes(ByteArray(300))

        override fun nameRecord(person: Id) = PublicBytes(ByteArray(40))

        override fun recoveryBox(person: Id) = PublicBytes(ByteArray(300))
    }

    /** [holdings] as questions, with a blob that the payload of [entry] lists. */
    private fun questions(holdings: Holdings): GiveQuestions {
        val inner = MemoryGiveQuestions.of(holdings)
        return object : GiveQuestions by inner {
            override fun listing(
                blob: Id,
                size: ULong?,
            ): List<HeldHeader> = listOfNotNull(inner.header(entry.id))
        }
    }

    private val asks = listOf(Ask(AskKind.Header, entry.id), Ask(AskKind.Payload, entry.id))

    @Test
    fun `below the minimum a device hands nothing and answers no ask`() {
        assertTrue(AccountState.of(below).belowMinimum)
        val given = handOver(questions(serving), guestDevice.id, Ends.None, peerAsks = asks)
        assertTrue(given.statements.isNotEmpty() && given.entries.isNotEmpty())
        assertTrue(given.names.isNotEmpty() && given.boxes.isNotEmpty() && given.answered.isNotEmpty())
        assertTrue(mayHandBlob(questions(serving), guestDevice.id, account.id()))

        val none = handOver(questions(below), guestDevice.id, Ends.None, peerAsks = asks)
        assertEquals(emptyList(), none.statements)
        assertEquals(emptyList(), none.entries)
        assertEquals(emptyList(), none.payloads)
        assertEquals(emptyList(), none.names)
        assertEquals(emptyList(), none.boxes)
        assertEquals(emptySet(), none.answered)
        assertTrue(none.toBundles(bytes).all { it.statements.isEmpty() && it.entries.isEmpty() })
        assertFalse(mayHandBlob(questions(below), guestDevice.id, account.id()))
        // What would come with an entry the peer lacks: nothing from a device below the minimum.
        val named = listOf(missing, entry)
        val servingNamed = account.holdings(account.host, hostDevice, statements, named)
        val belowNamed = account.holdings(account.host, hostDevice, statements + account.settings(2uL), named)
        assertEquals(1, comesWith(questions(servingNamed), guestDevice.id, entry.id, peerHolds = { false }).size)
        assertEquals(emptyList(), comesWith(questions(belowNamed), guestDevice.id, entry.id, peerHolds = { false }))
        // Not even its removal to a device that is not active, by mailbox.
        val gone = account.deviceAdd(guest.id)
        val removal = account.deviceRemove(gone, lost = false)
        val extra = mapOf(gone.id to gone, removal.id to removal)
        val servingGone = serving.copy(statements = serving.statements + extra)
        val belowGone = below.copy(statements = below.statements + extra)
        val left = leaveItems(questions(servingGone), bytes, gone.id, listOf(removal.id), emptyList())
        assertEquals(listOf(removal.id), left.items.flatMap { it.statements })
        val notLeft = leaveItems(questions(belowGone), bytes, gone.id, listOf(removal.id), emptyList())
        assertEquals(emptyList(), notLeft.items.flatMap { it.statements })
        assertEquals(listOf(removal.id), notLeft.notLeft)
    }

    @Test
    fun `below the minimum a device still shows its ends and asks for what it lacks`() {
        val ends = endsToward(questions(below), guestDevice.id)
        assertEquals(listOf(entry.id), ends.chains[ChainId(hostDevice.id, collection.id)])
        val plan = handOver(questions(below), guestDevice.id, Ends.None)
        assertTrue(Ask(AskKind.Header, missing.id) in plan.asks, "asks: ${plan.asks}")
    }

    @Test
    fun `below the minimum nothing is left in a mailbox but the giver's ends`() {
        val ids = statements.map { it.id }
        val leaving = leaveItems(questions(below), bytes, guestDevice.id, ids, listOf(entry.id))
        assertEquals((ids + entry.id).toSet(), leaving.notLeft.toSet())
        assertEquals(emptyList(), leaving.bySession)
        val only = leaving.items.single()
        assertEquals(Bundle(ends = endsToward(questions(below), guestDevice.id)), only.bundle)
        assertTrue(leaving.endsLeft)
        val owed = owedByEnds(questions(below), guestDevice.id, Ends.None, limit = 10, statementLimit = 10)
        assertTrue(owed.statements.isEmpty() && owed.entries.isEmpty())
        // As a check that this can fail: a device that serves leaves them.
        val left = leaveItems(questions(serving), bytes, guestDevice.id, ids, listOf(entry.id))
        assertTrue(left.items.any { it.statements.isNotEmpty() })
    }

    @Test
    fun `below the minimum a device still takes a statement and an entry it is given`() {
        val second = account.deviceAdd(guest.id)
        val taken = takeStatements(questions(below), listOf(second))
        assertEquals(StatementAnswer.Take, taken.answers[second.id])
        val now = below.copy(statements = taken.statements.statements)
        val written = account.entry(guestDevice, collection, account.id(), auth = grant.id)
        val arrival = ArrivedBundle(entries = listOf(ArrivedEntry(ArrivedHeader.Opened(written), withPayload = true)))
        val bundle = takeBundle(questions(now), guestDevice.id, arrival)
        assertEquals(listOf(IntakeAnswer.Take), bundle.objects.map { it.answer })
    }

    @Test
    fun `ends that name what waited show nothing more and it is not asked for`() {
        val waitedStatement = account.id()
        val waitedEntry = account.id()
        val chain = ChainId(guestDevice.id, grant.id)
        val peerEnds = endsOf(mapOf(guest.id to listOf(waitedStatement)), mapOf(chain to listOf(waitedEntry)))
        val showing = handOver(questions(serving), guestDevice.id, peerEnds)
        assertTrue(showing.peerShowsMore)
        assertTrue(Ask(AskKind.Header, missing.id) in showing.asks)
        val waiting = setOf(waitedStatement, waitedEntry, missing.id)
        val settled = handOver(questions(serving), guestDevice.id, peerEnds, waiting = waiting)
        assertFalse(settled.peerShowsMore)
        assertTrue(settled.asks.none { it.entry in waiting } && settled.lacking.none { it.entry in waiting })
        // An id the peer shows that did not wait still shows more.
        val more = handOver(questions(serving), guestDevice.id, peerEnds, waiting = setOf(waitedStatement))
        assertTrue(more.peerShowsMore)
    }
}

/**
 * The headers that come with [entry] when this device hands it to [peer]: those it names in
 * `replaces` that the peer lacks by [peerHolds], and the ones those name, void ones included,
 * each only where [PeerView.mayHand] allows; none with an entry of a private part, none of a
 * private part, and none of [exclude], which go as entries of their chain. Each with the
 * `deviceAdd` of its `dev` where this device holds one. Reads headers by id. [giverState] as in
 * [endsToward].
 */
private fun comesWith(
    questions: GiveQuestions,
    peer: Id,
    entry: Id,
    peerHolds: (Id) -> Boolean,
    exclude: Set<Id> = emptySet(),
    giverState: GiverState = questions.giverState(),
): List<NamedRow> {
    val view = PeerView(giverState, peer)
    val header = questions.header(entry)?.header?.takeIf { view.serves } ?: return emptyList()
    return namedClosure(header, { questions.header(it)?.header }, view, view::mayHand, { peerHolds(it.id) }, exclude)
        .map { NamedRow(it.id, it.device.takeIf(view::holdsDeviceAdd)) }
}
