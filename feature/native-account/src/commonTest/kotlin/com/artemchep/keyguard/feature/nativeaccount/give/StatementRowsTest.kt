package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.codec.rowOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A person's row of ends counts what a device holds of that person's statements: equal tips do not
 * show that nothing lies missing behind them, since `prev` is not a condition for taking a
 * statement. A giver hands a person's statements where the rows differ in their tips, their count
 * or their digest, in a session and by the mailbox.
 */
class StatementRowsTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val hostDevice = account.deviceAdd(account.host)
    private val hostOther = account.deviceAdd(account.host)
    private val hosts: List<Statement> = listOf(collection.create, guest, grant, hostDevice, hostOther)

    /** A `deviceAdd` of the guest whose `prev` names [prev]. */
    private fun guestDevice(vararg prev: DeviceAdd): DeviceAdd {
        val add = account.deviceAdd(guest.id)
        return add.copy(base = add.base.copy(prev = prev.mapTo(HashSet()) { it.id }))
    }

    // The guest's devices: a first, then two signed at once on two of them, then one that names both.
    private val first = guestDevice()
    private val left = guestDevice(first)
    private val right = guestDevice(first)
    private val merged = guestDevice(left, right)

    private fun questions(
        device: DeviceAdd,
        statements: List<Statement>,
    ) = MemoryGiveQuestions.of(account.holdings(account.host, device, statements, emptyList()))

    private val giver = questions(hostDevice, hosts + listOf(first, left, right, merged))

    @Test
    fun `only a proven single private purge skips the session repair in both directions`() {
        val vault = TestAccount(AccountType.Private)
        val book = vault.create()
        val a = vault.deviceAdd(vault.host)
        val b = vault.deviceAdd(vault.host)
        val old = vault.purge(book, vault.id())
        val tip = vault.purge(book, vault.id()).let { it.copy(base = it.base.copy(prev = setOf(old.id))) }
        val extra = vault.purge(book, vault.id()).let { it.copy(base = it.base.copy(prev = setOf(tip.id))) }
        val common = listOf(book.create, a, b, old, tip)
        fun at(
            device: DeviceAdd,
            held: List<Statement>,
        ) = MemoryGiveQuestions.of(vault.holdings(vault.host, device, held, emptyList()))
        val ahead = at(a, common + extra)
        val behind = at(b, common)
        val mine = endsToward(ahead, b.id)
        val theirs = endsToward(behind, a.id)
        assertEquals(listOf(extra.id), handOver(ahead, b.id, theirs).statements)
        assertEquals(emptyList(), handOver(behind, a.id, mine).statements)
        val ask = Ask(AskKind.Statement, old.id)
        assertEquals(listOf(old.id), handOver(behind, a.id, mine, listOf(ask)).statements)
        assertTrue(old.id in owedByEnds(ahead, b.id, theirs, limit = 16, statementLimit = 16).statements)

        // Same tips and count as before, but a different id behind the tip.
        val other = vault.purge(book, vault.id())
        val changed = theirs.statements.getValue(vault.host).let { row ->
            rowOf(row.tips, (common - old + other).map { it.id })
        }
        val different = Ends.of(mapOf(vault.host to changed), emptyMap())
        assertTrue(old.id in handOver(ahead, b.id, different).statements)
        val gap = endsToward(at(b, common - old), a.id)
        assertTrue(old.id in handOver(at(a, common), b.id, gap).statements)
        val concurrent = handOver(ahead, b.id, endsToward(at(b, common + other), a.id))
        assertTrue(old.id in concurrent.packed)
        val removal = vault.deviceRemove(vault.deviceAdd(vault.host), lost = true)
        val removing = handOver(at(a, common + removal), b.id, theirs)
        assertTrue(old.id in removing.packed)
        // The peer's rows prove it holds `old`: it is spared, and goes in neither.
        assertEquals(listOf(extra.id), concurrent.statements)
        assertEquals(listOf(removal.id), removing.statements)
    }

    @Test
    fun `a statement missing behind equal tips of a merged fork is handed in a session and by the mailbox`() {
        // The peer took the merge and one branch, not the other: `prev` is no condition.
        val peer = questions(hostOther, hosts + listOf(first, left, merged))
        val peerEnds = endsToward(peer, hostDevice.id)
        val mine = endsToward(giver, hostOther.id)
        assertEquals(mine.statements.getValue(guest.id).tips, peerEnds.statements.getValue(guest.id).tips)
        assertEquals(listOf(merged.id), peerEnds.statements.getValue(guest.id).tips)
        assertEquals(3uL, peerEnds.statements.getValue(guest.id).count)
        assertEquals(4uL, mine.statements.getValue(guest.id).count)

        val handed = handOver(giver, hostOther.id, peerEnds).statements
        assertTrue(right.id in handed, "The session does not hand the branch the peer lacks.")
        val owed = owedByEnds(giver, hostOther.id, peerEnds, limit = 16, statementLimit = 16).statements
        assertTrue(right.id in owed, "The mailbox does not owe the branch the peer lacks.")
        // The whole list of the guest goes, but what the peer's ends show; nothing of the host's.
        assertEquals(listOf(first.id, left.id, right.id), handed)
        assertEquals(handed, owed)
    }

    @Test
    fun `a first statement missing behind equal tips is handed`() {
        val peer = questions(hostOther, hosts + listOf(left))
        val second = questions(hostDevice, hosts + listOf(first, left))
        val peerEnds = endsToward(peer, hostDevice.id)
        assertEquals(
            endsToward(second, hostOther.id).statements.getValue(guest.id).tips,
            peerEnds.statements.getValue(guest.id).tips,
        )
        assertEquals(listOf(first.id), handOver(second, hostOther.id, peerEnds).statements)
        assertEquals(
            listOf(first.id),
            owedByEnds(second, hostOther.id, peerEnds, limit = 16, statementLimit = 16).statements,
        )
    }

    @Test
    fun `rows with equal tips and another count or digest differ and equal rows do not`() {
        val mine = endsToward(giver, hostOther.id)
        val row = mine.statements.getValue(guest.id)
        fun handedFor(changed: Ends) = handOver(giver, hostOther.id, changed).statements

        assertEquals(emptyList(), handedFor(mine))
        val counted = Ends.of(mine.statements + (guest.id to row.copy(count = row.count + 1u)), mine.chains)
        assertEquals(listOf(first.id, left.id, right.id), handedFor(counted))
        val other = row.copy(digest = PublicBytes(ByteArray(32)))
        val digested = Ends.of(mine.statements + (guest.id to other), mine.chains)
        assertEquals(listOf(first.id, left.id, right.id), handedFor(digested))
        // The host's row is the same in each: nothing of the host's goes.
        assertTrue(handedFor(digested).none { it in hosts.map(Statement::id) })
    }

    @Test
    fun `a person's row counts the statements the device keeps and not one kept beside a header or found void`() {
        val beside = guestDevice()
        val void = account.id()
        val guests = listOf(first, left, right, merged)
        val holdings = account.holdings(account.host, hostDevice, hosts + guests, emptyList())
            .copy(keptBeside = mapOf(beside.id to beside), foundVoid = setOf(void, beside.id))
        val rows = GiverState.of(StatementsHeld.of(holdings), TEST_ENDS_PRIMITIVES).statementRows
        val held = guests.map { it.id }
        assertEquals(rowOf(tips = listOf(merged.id), held = held), rows.getValue(guest.id))
        assertNotEquals(rowOf(tips = listOf(merged.id), held = held + beside.id), rows.getValue(guest.id))
        // Made once for the snapshot, and the same toward every peer.
        val state = giver.giverState()
        assertTrue(state.statementRows === state.statementRows)
        assertEquals(endsToward(giver, hostOther.id).statements, endsToward(giver, merged.id).statements)
    }
}
