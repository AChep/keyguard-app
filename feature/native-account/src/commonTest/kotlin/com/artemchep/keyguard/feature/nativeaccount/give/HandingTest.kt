package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.endsOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a device hands and asks one peer. */
class HandingTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val hostDevice = account.deviceAdd(account.host)
    private val hostOther = account.deviceAdd(account.host)
    private val guestDevice = account.deviceAdd(guest.id)

    /** A header of the host's private part, on the host device's chain of it. */
    private fun privateHeader() =
        account.entry(hostDevice, account.host, KeyRef.OfPrivatePart(account.host), account.id())

    @Test
    fun `both header requests can go to the host and former readers but not readers of another collection`() {
        val other = account.create()
        val revoke = account.revoke(grant, emptyMap())
        val statements = listOf(
            collection.create,
            other.create,
            guest,
            grant,
            revoke,
            hostDevice,
            hostOther,
            guestDevice,
        )
        val held = account.holdings(account.host, hostDevice, statements, emptyList())
        val giver = MemoryGiveQuestions.of(held).giverState()
        val host = PeerView(giver, hostOther.id)
        val former = PeerView(giver, guestDevice.id)
        assertNull(giver.state.accessOf(guest.id, collection.id))
        val item = ItemKey(collection.id, account.id())
        val chain = ChainId(guestDevice.id, grant.id)
        for (peer in listOf(host, former)) {
            assertTrue(peer.mayAskFor(item))
            assertTrue(peer.mayAskForPrev(chain))
        }
        assertFalse(former.mayAskFor(ItemKey(other.id, item.item)))
        assertFalse(former.mayAskForPrev(ChainId(hostDevice.id, other.id)))
    }

    @Test
    fun `neither header request goes to the host for a private part or a collection the requester lost`() {
        val revoke = account.revoke(grant, emptyMap())
        val statements = listOf(collection.create, guest, grant, revoke, hostDevice, hostOther, guestDevice)
        val own = account.holdings(account.host, hostDevice, statements, emptyList())
        val privateView = PeerView(MemoryGiveQuestions.of(own).giverState(), hostOther.id)
        assertFalse(privateView.mayAskFor(ItemKey(account.host, account.id())))
        assertFalse(privateView.mayAskForPrev(ChainId(hostDevice.id, account.host)))

        val lost = account.holdings(guest.id, guestDevice, statements, emptyList())
        val guestView = PeerView(MemoryGiveQuestions.of(lost).giverState(), hostDevice.id)
        assertFalse(guestView.mayAskFor(ItemKey(collection.id, account.id())))
        assertFalse(guestView.mayAskForPrev(ChainId(guestDevice.id, grant.id)))
    }

    @Test
    fun `a purge excludes only its item and leaves predecessor requests enabled`() {
        val item = account.id()
        val purge = account.purge(collection, item)
        val statements = listOf(collection.create, purge, hostDevice, hostOther)
        val held = account.holdings(account.host, hostDevice, statements, emptyList())
        val peer = PeerView(MemoryGiveQuestions.of(held).giverState(), hostOther.id)
        assertFalse(peer.mayAskFor(ItemKey(collection.id, item)))
        assertTrue(peer.mayAskFor(ItemKey(collection.id, account.id())))
        assertTrue(peer.mayAskForPrev(ChainId(hostDevice.id, collection.id)))
    }

    @Test
    fun `only a tip visible on the advertised chain can settle the session`() {
        val own = privateHeader()
        val shared = account.entry(hostDevice, collection, account.id())
        val statements = listOf(collection.create, guest, grant, hostDevice, guestDevice)
        val both = account.holdings(account.host, hostDevice, statements, listOf(own, shared))
        val holding = MemoryGiveQuestions.of(both)
        val lacking = MemoryGiveQuestions.of(account.holdings(account.host, hostDevice, statements, listOf(shared)))
        for (chain in listOf(own.chain, shared.chain)) {
            val ends = endsOf(emptyMap(), mapOf(chain to listOf(own.id)))
            assertTrue(handOver(lacking, guestDevice.id, ends).peerShowsMore)
            assertTrue(handOver(holding, guestDevice.id, ends).peerShowsMore)
        }
        val wrong = endsOf(emptyMap(), mapOf(own.chain to listOf(shared.id)))
        assertTrue(handOver(holding, guestDevice.id, wrong).peerShowsMore)
        val right = endsOf(emptyMap(), mapOf(shared.chain to listOf(shared.id)))
        assertFalse(handOver(holding, guestDevice.id, right).peerShowsMore)
    }

    @Test
    fun `ends toward a peer name no entry of another chain a cut-off names`() {
        val other = account.personAdd()
        val otherGrant = account.grant(collection, other.id, GrantLevel.View)
        val otherDevice = account.deviceAdd(other.id)
        val own = privateHeader()
        val one = account.entry(guestDevice, collection, account.id(), auth = grant.id)
        // A cut-off of the guest's chain names an id of the host's private part.
        val revoke = account.revoke(grant, mapOf(ChainId(guestDevice.id, grant.id) to setOf(one.id, own.id)))
        val statements = listOf(collection.create, guest, grant, other, otherGrant) +
            listOf(hostDevice, guestDevice, otherDevice, revoke)
        val holding = MemoryGiveQuestions.of(account.holdings(account.host, hostDevice, statements, listOf(one, own)))
        val lacking = MemoryGiveQuestions.of(account.holdings(account.host, hostDevice, statements, listOf(one)))
        val ends = endsToward(holding, otherDevice.id)
        assertTrue(ends.chains.values.flatten().none { it == own.id }, "ends: $ends")
        assertEquals(endsToward(lacking, otherDevice.id), ends)
    }

    @Test
    fun `what a device asks is the same whether or not it holds a named id in its private part`() {
        val own = privateHeader()
        val entry = account.entry(guestDevice, collection, account.id(), replaces = setOf(own))
        val statements = listOf(collection.create, guest, grant, hostDevice, guestDevice)
        val holding = MemoryGiveQuestions.of(account.holdings(account.host, hostDevice, statements, listOf(own, entry)))
        val lacking = MemoryGiveQuestions.of(account.holdings(account.host, hostDevice, statements, listOf(entry)))
        val asks = handOver(holding, guestDevice.id, endsToward(holding, guestDevice.id)).asks
        assertEquals(handOver(lacking, guestDevice.id, endsToward(lacking, guestDevice.id)).asks, asks)
        assertTrue(Ask(AskKind.Header, own.id) in asks, "asks: $asks")
    }

    /** The asks every slice of [plan] carries, where the session keeps open at most [room] more. */
    private fun asksOf(
        plan: HandOverPlan,
        questions: GiveQuestions,
        room: Int,
    ): List<Ask> {
        val asks = mutableListOf<Ask>()
        while (plan.hasMore) asks += plan.slice(questions, askRoom = room - asks.size).asks
        return asks
    }

    /**
     * Each page must fit the remaining request capacity so a session can make progress even when
     * the missing set exceeds that capacity.
     */
    @Test
    fun `asks go a page within the room the next from after the last asked the same whatever is held privately`() {
        val own = privateHeader()
        // Headers the device lacks, each named by an entry it holds; and one named in its private part.
        val missing = List(6) { account.entry(guestDevice, collection, account.id()) } + own
        val entries = missing.map { account.entry(guestDevice, collection, account.id(), replaces = setOf(it)) }
        val statements = listOf(collection.create, guest, grant, hostDevice, guestDevice)
        val room = 3
        val due = List(2) { account.id() }
        val runs = listOf(listOf(own), emptyList()).map { held ->
            val holdings = account.holdings(account.host, hostDevice, statements, entries + held)
            val questions = MemoryGiveQuestions.of(holdings)
            val ends = endsToward(questions, guestDevice.id)
            fun plan(
                askedTo: Ask? = null,
                statementAsks: StatementAsks = StatementAsks.None,
                askStart: Int = 0,
            ) = planHandOver(
                questions,
                guestDevice.id,
                ends,
                statementAsks = statementAsks,
                askedTo = askedTo,
                askStart = askStart,
            )
            val all = plan().asks
            val first = asksOf(plan(), questions, room)
            val second = asksOf(plan(askedTo = first.last()), questions, room)
            val wrapped = asksOf(plan(askedTo = all.last()), questions, room)
            // Room for all of its statement asks first: two, beside one more.
            val beside = asksOf(plan(statementAsks = StatementAsks(lacking = due, due = due)), questions, room)
            // With none asked before, from where the app says, modulo their count.
            val started = asksOf(plan(askStart = all.size + 1), questions, room)
            listOf(all, first, second, wrapped, beside, started)
        }
        assertEquals(runs[0], runs[1], "What it asks tells what it holds privately.")
        val (all, first, second) = runs[0]
        val (wrapped, beside, started) = runs[0].drop(3)
        assertTrue(Ask(AskKind.Header, own.id) in all, "asks: $all")
        assertTrue(all.size > 2 * room, "asks: $all")
        assertEquals(all.take(room), first)
        assertEquals(all.drop(room).take(room), second)
        assertEquals(all.take(room), wrapped)
        assertEquals(all.take(1) + due.map { Ask(AskKind.Statement, it) }, beside)
        assertEquals(all.drop(1).take(room), started)
    }

    /**
     * The same cut-off references a private header on just one device. The requests and page
     * boundaries must reveal nothing about which device holds it privately.
     */
    @Test
    fun `a prev missing behind an entry a cut-off names is asked for also with equal ends and when held privately`() {
        val own = privateHeader()
        val one = account.entry(guestDevice, collection, account.id(), auth = grant.id)
        val two = account.entry(guestDevice, collection, account.id(), prev = one, auth = grant.id)
        val three = account.entry(guestDevice, collection, account.id(), prev = two, auth = grant.id)
        val four = account.entry(guestDevice, collection, account.id(), prev = own, auth = grant.id)
        val revoke = account.revoke(grant, mapOf(ChainId(guestDevice.id, grant.id) to setOf(three.id, four.id)))
        val statements = listOf(collection.create, guest, grant, hostDevice, hostOther, guestDevice, revoke)
        val room = 1
        // The device holds the named entries, and lacks what lies behind them, or holds it only privately.
        val runs = listOf(listOf(own), emptyList()).map { private ->
            val held = account.holdings(account.host, hostOther, statements, listOf(three, four) + private)
            val questions = MemoryGiveQuestions.of(held)
            val ends = endsToward(questions, hostDevice.id)
            fun plan(askedTo: Ask? = null) = planHandOver(questions, hostDevice.id, ends, askedTo = askedTo)
            val page = asksOf(plan(), questions, room)
            val next = asksOf(plan(askedTo = page.last()), questions, room)
            // Every ask, the first page, where it stopped, and the next page.
            listOf(handOver(questions, hostDevice.id, ends).asks, page, listOf(page.last()), next)
        }
        assertEquals(runs[0], runs[1], "What it asks tells what it holds privately.")
        val asks = runs[0].first()
        assertTrue(Ask(AskKind.Header, two.id) in asks, "asks: $asks")
        assertTrue(Ask(AskKind.Header, own.id) in asks, "asks: $asks")
    }
}
