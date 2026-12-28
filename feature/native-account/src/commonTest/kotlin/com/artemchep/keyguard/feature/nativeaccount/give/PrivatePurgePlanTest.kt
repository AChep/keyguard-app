package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivatePurgePlanTest {
    private val vault = TestAccount(AccountType.Private)
    private val book = vault.create()
    private val a = vault.deviceAdd(vault.host)
    private val b = vault.deviceAdd(vault.host)
    private val original = listOf(book.create, a, b)
    private val prior = purge(vault.genesis, *original.toTypedArray())
    private val common = original + prior
    private val first = purge(prior)
    private val second = purge(first)
    private val ahead = at(a, common + first + second)
    private val behind = at(b, common)
    private val newer = endsToward(ahead, b.id)
    private val older = endsToward(behind, a.id)

    private fun purge(vararg after: Statement) = vault.purge(book, vault.id()).let {
        it.copy(base = it.base.copy(prev = after.map { statement -> statement.id }.toSet()))
    }

    private fun at(
        device: DeviceAdd,
        statements: List<Statement>,
    ) = MemoryGiveQuestions.of(vault.holdings(vault.host, device, statements, emptyList()))

    @Test
    fun `a proven run goes in session order with explicit answers and no change to mailbox repair`() {
        val ask = Ask(AskKind.Statement, a.id)
        assertEquals(listOf(first.id, second.id, a.id), handOver(ahead, b.id, older, listOf(ask)).statements)
        val owed = owedByEnds(ahead, b.id, older, limit = 16, statementLimit = 16)
        assertTrue(a.id in owed.statements)
    }

    @Test
    fun `a proven run goes alone while earlier statements wait in the outbox toward the peer`() {
        val plan = planHandOver(ahead, b.id, older)
        val slice = plan.slice(ahead, keep = setOf(a.id, b.id, prior.id))
        assertEquals(listOf(first.id, second.id), slice.statements)
        assertEquals(slice.statements, slice.packed)
        assertTrue(slice.spared.isEmpty())
        assertFalse(slice.giveIcon)
    }

    @Test
    fun `a gap behind the same tip or a different digest restores the full list`() {
        val alternate = vault.settings(1uL)
        val anchor = purge(vault.genesis, *original.toTypedArray(), prior, alternate)
        val one = purge(anchor)
        val sender = at(a, common + anchor + one + purge(one))
        for (held in listOf(original + anchor, original + anchor + alternate)) {
            val peer = endsToward(at(b, held), a.id)
            assertEquals(listOf(anchor.id), peer.statements.getValue(vault.host).tips)
            assertTrue(prior.id in handOver(sender, b.id, peer).statements)
        }
    }

    @Test
    fun `branches missing links and other statement kinds fall back to normal repair`() {
        val removed = vault.deviceRemove(vault.deviceAdd(vault.host), lost = true)
        val branch = purge(prior)
        for (extra in listOf(
            listOf(first, branch),
            listOf(first, branch, purge(first, branch)),
            listOf(first, purge(vault.settings(2uL))),
            listOf(removed, purge(removed)),
        )) {
            val plan = handOver(at(a, common + extra), b.id, older)
            assertTrue(a.id in plan.packed)
            // The peer's row is the closure of its tip: the rest is spared, the extra statements go in order.
            assertEquals(extra.map { it.id }, plan.statements)
            if (removed in extra) assertEquals(removed.id, plan.statements.first())
        }
    }

    @Test
    fun `only a live session can wait for a new tip and an ask is answered immediately`() {
        val plan = planHandOver(behind, a.id, newer, deferPeerRepair = true)
        assertTrue(plan.deferredRepair)
        assertTrue(plan.peerShowsMore)
        val ask = Ask(AskKind.Statement, prior.id)
        assertEquals(listOf(prior.id), plan.slice(behind, peerAsks = listOf(ask)).statements)
        val retry = planHandOver(behind, a.id, newer)
        assertFalse(retry.deferredRepair)
        assertTrue(prior.id in retry.slice(behind).statements)
        val waiting = planHandOver(behind, a.id, newer, waiting = setOf(second.id), deferPeerRepair = true)
        assertFalse(waiting.deferredRepair)
        val caughtUp = at(b, common + first + second)
        assertFalse(planHandOver(caughtUp, a.id, newer, deferPeerRepair = true).deferredRepair)
    }

    @Test
    fun `a local chain change goes with ordinary statement repair`() {
        val entry = vault.entry(b, book, vault.id())
        val local = MemoryGiveQuestions.of(vault.holdings(vault.host, b, common, listOf(entry)))
        val plan = planHandOver(local, a.id, newer, deferPeerRepair = true)
        assertFalse(plan.deferredRepair)
        assertEquals(listOf(entry.id), plan.rows)
        assertTrue(prior.id in plan.slice(local).statements)
    }

    @Test
    fun `shared purges require an exact host proof and matching guest rows`() {
        val shared = TestAccount(AccountType.Shareable)
        val collection = shared.create()
        val writer = shared.deviceAdd(shared.host)
        val reader = shared.deviceAdd(shared.host)
        fun deletion(vararg after: Statement) = shared.purge(collection, shared.id()).let {
            it.copy(base = it.base.copy(prev = after.map { statement -> statement.id }.toSet()))
        }
        val guest = shared.personAdd()
        val phone = shared.deviceAdd(guest.id)
        val previous = deletion(shared.genesis, collection.create, writer, reader, guest)
        val baseline = listOf(collection.create, writer, reader, guest, phone, previous)
        val one = deletion(previous)
        val two = deletion(one)
        val from = MemoryGiveQuestions.of(shared.holdings(shared.host, writer, baseline + one + two, emptyList()))
        val to = MemoryGiveQuestions.of(shared.holdings(shared.host, reader, baseline, emptyList()))
        val ends = endsToward(from, reader.id)
        val plan = planHandOver(to, writer.id, ends, deferPeerRepair = true)
        assertTrue(plan.deferredRepair)
        val deferred = plan.slice(to)
        assertTrue(deferred.statements.isEmpty())
        assertFalse(deferred.giveIcon)
        val retry = handOver(to, writer.id, ends)
        assertTrue(writer.id in retry.statements)
        assertTrue(retry.giveIcon)
        val earlier = endsToward(to, writer.id)
        assertEquals(listOf(one.id, two.id), handOver(from, reader.id, earlier).statements)
        val removed = shared.deviceRemove(phone, lost = true)
        val changed = MemoryGiveQuestions.of(shared.holdings(shared.host, reader, baseline + removed, emptyList()))
        val immediate = planHandOver(changed, writer.id, ends, deferPeerRepair = true)
        assertFalse(immediate.deferredRepair)
        assertTrue(removed.id in immediate.slice(changed).statements)
        val repair = handOver(from, reader.id, endsToward(changed, writer.id))
        assertTrue(writer.id in repair.packed)
        // The guest's row differs too: the host's proof stands apart from it, and the guest's shows nothing lacking.
        assertEquals(listOf(one.id, two.id), repair.statements)
    }

    @Test
    fun `a local removal still goes first while the peer is ahead`() {
        val removed = vault.deviceRemove(vault.deviceAdd(vault.host), lost = true)
        val local = at(b, common + removed)
        val remote = endsToward(at(a, common + first + second + purge(second)), b.id)
        val plan = planHandOver(local, a.id, remote, deferPeerRepair = true)
        assertTrue(plan.deferredRepair)
        val ask = Ask(AskKind.Statement, prior.id)
        assertEquals(listOf(removed.id, prior.id), plan.slice(local, peerAsks = listOf(ask)).statements)
    }
}
