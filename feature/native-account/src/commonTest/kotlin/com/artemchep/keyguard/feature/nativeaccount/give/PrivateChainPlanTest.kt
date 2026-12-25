package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivateChainPlanTest {
    private val vault = TestAccount(AccountType.Private)
    private val book = vault.create()
    private val writer = vault.deviceAdd(vault.host)
    private val reader = vault.deviceAdd(vault.host)
    private val common = List(32) { vault.id() }.fold(emptyList<EntryHeader>()) { rows, item ->
        rows + vault.entry(writer, book, item, prev = rows.lastOrNull())
    }
    private val next = vault.entry(writer, book, vault.id(), prev = common.last())
    private val other = vault.entry(reader, book, vault.id())

    private fun at(
        device: DeviceAdd,
        rows: List<EntryHeader>,
    ) = MemoryGiveQuestions.of(
        vault.holdings(vault.host, device, listOf(book.create, writer, reader), rows),
    )

    private val peerEnds = endsToward(at(writer, common + next), reader.id)

    @Test
    fun `waiting skips the long walk but still sends local changes and answers explicit asks`() {
        val original = at(reader, common + other)
        val giver = object : GiveQuestions by original {
            override fun links(chain: ChainId): Map<Id, Id?>? {
                check(chain.device != writer.id) { "Walked the deferred chain" }
                return original.links(chain)
            }
        }
        val pending = planHandOver(giver, writer.id, peerEnds, deferPeerRepair = true)
        assertTrue(pending.deferredPeerChains)
        assertEquals(listOf(other.id), pending.rows)
        assertEquals(listOf(other.id), pending.walkedFrom)
        val ask = Ask(AskKind.Header, common.first().id)
        val slice = pending.slice(giver, peerAsks = listOf(ask))
        assertTrue(ask in slice.answered)
        assertEquals(setOf(other.id, ask.entry), slice.entries.map { it.entry }.toSet())

        val caughtUp = at(reader, common + next)
        val fresh = planHandOver(caughtUp, writer.id, peerEnds, deferPeerRepair = true)
        assertFalse(fresh.deferredPeerChains)
        assertTrue(fresh.rows.isEmpty())
    }

    @Test
    fun `a forwarder gets a wait but never a writer stop even after agreement`() {
        val relay = vault.deviceAdd(vault.host)
        val statements = listOf(book.create, writer, reader, relay)
        fun held(
            device: DeviceAdd,
            rows: List<EntryHeader>,
        ) = MemoryGiveQuestions.of(
            vault.holdings(vault.host, device, statements, rows),
        )
        val local = held(reader, common)
        val remote = endsToward(held(relay, common + next), reader.id)
        val before = endsToward(local, relay.id)
        val pending = planHandOver(
            local,
            relay.id,
            remote,
            localEnds = before,
            deferPeerRepair = true,
            peerMatchedLocalEnds = true,
        )
        assertTrue(pending.deferredPeerChains)
        assertTrue(pending.walkedFrom.isEmpty())
        val fallback = planHandOver(local, relay.id, remote, localEnds = before, peerMatchedLocalEnds = true)
        assertEquals(common.map { it.id }, fallback.rows)
        assertFalse(fallback.repairChanged(before, remote))
        assertTrue(fallback.repairChanged(endsToward(held(reader, common + next), relay.id), remote))
        assertTrue(fallback.repairChanged(before, before))
    }

    @Test
    fun `ordinary handovers and mailbox walks still offer the old branch`() {
        val giver = at(reader, common)
        val ids = common.map { it.id }
        assertEquals(ids, planHandOver(giver, writer.id, peerEnds).rows)
        assertEquals(ids, owedByEnds(giver, writer.id, peerEnds, limit = 64, statementLimit = 64).entries)
        val heard = PeerHas().apply { addById(next.id) }
        assertEquals(ids, planHandOver(giver, writer.id, peerEnds, peerHas = heard, deferPeerRepair = true).rows)
        val unread = planHandOver(giver, writer.id, peerEnds, waiting = setOf(next.id), deferPeerRepair = true)
        assertEquals(ids, unread.rows)
    }

    @Test
    fun `a known predecessor a branch or differing statement evidence still gets immediate repair`() {
        val ahead = at(writer, common + next)
        val behind = at(reader, common)
        val old = endsToward(behind, writer.id)
        assertEquals(listOf(next.id), planHandOver(ahead, reader.id, old, deferPeerRepair = true).rows)
        val different = Ends.of(emptyMap(), peerEnds.chains)
        assertEquals(common.size, planHandOver(behind, writer.id, different, deferPeerRepair = true).rows.size)
        val fork = vault.entry(writer, book, vault.id(), prev = common.last())
        val both = at(reader, common + next + fork)
        val plan = planHandOver(both, writer.id, peerEnds, deferPeerRepair = true)
        assertFalse(plan.deferredPeerChains)
        assertTrue(fork.id in plan.rows)
        val branched = endsToward(at(writer, common + fork + next), reader.id)
        assertFalse(planHandOver(behind, writer.id, branched, deferPeerRepair = true).deferredPeerChains)
    }

    @Test
    fun `cached ends must be visible to the actual peer even with matching statements`() {
        val account = TestAccount(AccountType.Shareable)
        val book = account.create()
        val author = account.deviceAdd(account.host)
        val second = account.deviceAdd(account.host)
        val guest = account.personAdd()
        val phone = account.deviceAdd(guest.id)
        val statements = listOf(book.create, author, second, guest, phone)
        val row = account.entry(author, book, account.id())
        val local = MemoryGiveQuestions.of(account.holdings(account.host, author, statements, listOf(row)))
        val cached = endsToward(local, second.id)
        assertTrue(cached.chains.isNotEmpty())
        val plan = planHandOver(local, phone.id, null, localEnds = cached)
        assertTrue(plan.myEnds.chains.isEmpty())
        assertTrue(plan.rows.isEmpty())
    }

    @Test
    fun `a cut under an old grant requires immediate repair even if the writer has another grant`() {
        val account = TestAccount(AccountType.Shareable)
        val book = account.create()
        val host = account.deviceAdd(account.host)
        val guest = account.personAdd()
        val phone = account.deviceAdd(guest.id)
        val old = account.grant(book, guest.id, GrantLevel.Edit)
        val fresh = account.grant(book, guest.id, GrantLevel.Edit)
        val row = account.entry(phone, book, account.id(), auth = old.id)
        val revoke = account.revoke(old, mapOf(row.chain to setOf(row.id)))
        val statements = listOf(book.create, host, guest, phone, old, fresh, revoke)
        val local = MemoryGiveQuestions.of(account.holdings(account.host, host, statements, listOf(row)))
        val cached = endsToward(local, phone.id)
        val remote = Ends.of(cached.statements, mapOf(row.chain to listOf(account.id())))
        val plan = planHandOver(
            local,
            phone.id,
            remote,
            localEnds = cached,
            deferPeerRepair = true,
            peerMatchedLocalEnds = true,
        )
        assertFalse(plan.deferredRepair)
        assertEquals(listOf(row.id), plan.rows)
    }

    @Test
    fun `repair waits for the writer and previous agreement requires a current view in either account`() {
        for (type in AccountType.entries) checkAgreement(TestAccount(type))
    }

    private fun checkAgreement(account: TestAccount) {
        val collection = account.create()
        val a = account.deviceAdd(account.host)
        val b = account.deviceAdd(account.host)
        val first = account.entry(a, collection, account.id())
        val second = account.entry(a, collection, account.id(), prev = first)
        fun questions(
            device: DeviceAdd,
            rows: List<EntryHeader>,
        ) = MemoryGiveQuestions.of(
            account.holdings(account.host, device, listOf(collection.create, a, b), rows),
        )
        val ends = endsToward(questions(a, listOf(first, second)), b.id)
        val local = questions(b, listOf(first))
        val plan = planHandOver(local, a.id, ends, deferPeerRepair = true)
        assertTrue(plan.deferredPeerChains)
        assertTrue(plan.rows.isEmpty())
        assertEquals(listOf(first.id), planHandOver(local, a.id, ends).rows)
        val cached = endsToward(local, a.id)
        val agreed = planHandOver(local, a.id, ends, localEnds = cached, peerMatchedLocalEnds = true)
        assertFalse(agreed.deferredRepair)
        assertTrue(agreed.rows.isEmpty())
        val expired = planHandOver(local, a.id, ends, peerMatchedLocalEnds = true)
        assertEquals(listOf(first.id), expired.rows)
        val different = Ends.of(emptyMap(), ends.chains)
        val changed = planHandOver(local, a.id, different, localEnds = cached, peerMatchedLocalEnds = true)
        assertEquals(listOf(first.id), changed.rows)
    }
}
