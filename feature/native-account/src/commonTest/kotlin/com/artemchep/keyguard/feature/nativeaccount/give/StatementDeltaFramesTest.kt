package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Omitting statements the peer holds must never delay delivery of a missing statement.
 * Compare the last frame of its bundle with the last frame under full delivery. A
 * connection cut at the reference frame must still deliver the missing statement.
 */
class StatementDeltaFramesTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val giver = account.deviceAdd(account.host)
    private val peer = account.deviceAdd(account.host)
    private val common: List<Statement> = listOf(collection.create, guest, giver, peer)

    /** A `deviceAdd` of the host's naming [prev]. */
    private fun add(vararg prev: Statement): Statement = account.deviceAdd(account.host).let {
        it.copy(base = it.base.copy(prev = prev.mapTo(HashSet()) { one -> one.id }))
    }

    private fun at(
        device: DeviceAdd,
        statements: List<Statement>,
        headers: List<EntryHeader> = emptyList(),
    ) = MemoryGiveQuestions.of(account.holdings(account.host, device, statements, headers))

    private fun everything(questions: GiveQuestions): Set<Id> = questions.statements().statements.keys

    /**
     * Of [now] and [before], the slices of one plan, the frame at which [id] is carried: no later
     * in [now] than in [before], and so delivered by a cut at the frame [before] ends it at. Each
     * other statement [now] sends ends no later either.
     */
    private fun assertNoLater(
        bytes: SizedBytes,
        now: HandOver,
        before: HandOver,
        id: Id,
    ) {
        val nowBundles = now.toBundles(bytes)
        val beforeBundles = before.toBundles(bytes)
        val was = checkNotNull(bytes.frameOf(beforeBundles, id))
        val goes = checkNotNull(bytes.frameOf(nowBundles, id))
        assertTrue(goes <= was, "The statement ends at frame $goes, against $was with the full list.")
        now.statements.forEach { sent ->
            val then = checkNotNull(bytes.frameOf(beforeBundles, sent))
            assertTrue(checkNotNull(bytes.frameOf(nowBundles, sent)) <= then, "A statement ends after frame $then.")
        }
    }

    @Test
    fun `a removal ends no later when a held statement before a large one is left out`() {
        val other = account.deviceAdd(account.host)
        val removal = account.deviceRemove(other, lost = true)
        val rest = List(LARGE_STATEMENTS - 1) { add() }
        val held = add()
        val next = add()
        val tip = add(held)
        val mine = at(giver, common + other + removal + rest + held + next + tip)
        val ends = endsToward(at(peer, common + other + held + tip), giver.id)
        val sizes = (rest + removal).associate { it.id to LARGE } + (held.id to HELD) + (next.id to NEXT)
        val bytes = SizedBytes(mine, sizes)
        val now = planHandOver(mine, peer.id, ends).slice(mine)
        val before = planHandOver(mine, peer.id, ends).slice(mine, keep = everything(mine))
        assertEquals(listOf(removal.id) + rest.map { it.id } + held.id + next.id, before.statements)
        assertNoLater(bytes, now, before, removal.id)
    }

    @Test
    fun `a collection deletion ends no later when rows fit beside a shorter list`() {
        val other = account.create()
        val delete = account.collectionDelete(collection)
        val first = add()
        val second = add(first)
        val tip = add(second)
        val item = account.id()
        val one = account.entry(giver, other, item)
        val two = account.entry(giver, other, item, prev = one, replaces = setOf(one))
        val shared = common + other.create + first + second + tip
        val mine = at(giver, shared + delete, headers = listOf(one, two))
        val ends = endsToward(at(peer, shared), giver.id)
        val sizes = mapOf(
            delete.id to DELETE,
            first.id to DUPLICATE,
            second.id to DUPLICATE,
            giver.id to BESIDE,
            one.id to HEADER,
            two.id to HEADER,
        )
        val bytes = SizedBytes(mine, sizes, payloadSizes = mapOf(one.id to SMALL_PAYLOAD, two.id to LARGE_PAYLOAD))
        val budget = SliceBudget(bytes, OPENING_BYTES)
        val now = planHandOver(mine, peer.id, ends).slice(mine, budget = budget)
        val before = planHandOver(mine, peer.id, ends).slice(mine, budget = budget, keep = everything(mine))
        assertEquals(listOf(delete.id, first.id, second.id), before.statements)
        assertEquals(listOf(one.id), before.entries.map { it.entry })
        assertNoLater(bytes, now, before, delete.id)
    }

    @Test
    fun `a purge that went alone still goes alone behind queued statements`() {
        val queued = generateSequence(add()) { add(it) }.take(QUEUED).toList()
        val tip = add(queued.last())
        val purge = account.purge(collection, account.id()).let { it.copy(base = it.base.copy(prev = setOf(tip.id))) }
        val mine = at(giver, common + queued + tip + purge)
        val ends = endsToward(at(peer, common + queued + tip), giver.id)
        val bytes = SizedBytes(mine, queued.associate { it.id to QUEUED_BYTES } + (purge.id to PURGE))
        val now = planHandOver(mine, peer.id, ends).slice(mine, keep = queued.mapTo(HashSet()) { it.id })
        val alone = alone(now, purge)
        assertNoLater(bytes, now, alone, purge.id)
        assertEquals(listOf(purge.id), now.statements)
    }

    @Test
    fun `a removal of a second plan on one connection ends no later than with the full list`() {
        val fourth = account.deviceAdd(account.host)
        val held = account.purge(collection, account.id())
        val tip = add(held)
        val beside = add()
        val shared = common + fourth + held + tip
        val ends = endsToward(at(peer, shared), giver.id)
        // Each sender keeps its own record of the connection, fed from the bundles it made.
        val before = PeerHas()
        val now = PeerHas()
        val first = at(giver, shared + beside)
        val firstBytes = SizedBytes(first, mapOf(held.id to HELD_PURGE, beside.id to BESIDE_BRANCH))
        val handedBefore = planHandOver(first, peer.id, ends, peerHas = before)
            .slice(first, peerHas = before, keep = everything(first))
            .handTo(before, firstBytes)
        val handedNow = planHandOver(first, peer.id, ends, peerHas = now)
            .slice(first, peerHas = now)
            .handTo(now, firstBytes)
        assertEquals(listOf(1), handedBefore.endFrames())
        assertEquals(listOf(1), handedNow.endFrames())
        assertTrue(before.hasStatement(held.id) && before.hasStatement(beside.id))
        assertTrue(now.wasSpared(held.id) && !now.hasStatement(held.id) && now.hasStatement(beside.id))
        // The giver takes a removal and two large statements; the peer's ends are the same.
        val removal = account.deviceRemove(fourth, lost = true)
        val more = List(2) { add() }
        val second = at(giver, shared + beside + removal + more)
        val sizes = mapOf(held.id to HELD_PURGE, beside.id to BESIDE_BRANCH, removal.id to REMOVAL) +
            more.associate { it.id to LARGE }
        val bytes = SizedBytes(second, sizes)
        val reference = planHandOver(second, peer.id, ends, peerHas = before)
            .slice(second, peerHas = before, keep = everything(second))
        val spared = planHandOver(second, peer.id, ends, peerHas = now).slice(second, peerHas = now)
        assertEquals(listOf(removal.id) + more.map { it.id }, reference.statements)
        val was = bytes.frameOf(reference.toBundles(bytes), removal.id)
        val goes = bytes.frameOf(spared.toBundles(bytes), removal.id)
        println("Measured: the removal ends at frame $goes, against $was with the full list")
        assertNoLater(bytes, spared, reference, removal.id)
    }

    /** [this] slice as bundles over [bytes], recorded in [peerHas] as the app does once they are given. */
    private fun HandOver.handTo(
        peerHas: PeerHas,
        bytes: ObjectBytes,
    ) = BundledIds().let { ids -> toBundles(bytes, ids).also { peerHas.handed(ids) } }

    /** [purge] alone, as the previous selection sent it: the purge shortcut of the same slice. */
    private fun alone(
        slice: HandOver,
        purge: Purge,
    ): HandOver = HandOver(
        basis = slice.basis,
        host = slice.host,
        statements = listOf(purge.id),
        entries = emptyList(),
        payloads = emptyList(),
        asks = emptyList(),
        writers = emptyMap(),
        removals = emptyMap(),
    )

    private companion object {
        // A removal, then 26 more statements of 255 KiB, a held one of 50 KiB and one of 245 KiB.
        const val LARGE_STATEMENTS = 27
        const val LARGE = 255 * 1024
        const val HELD = 50 * 1024
        const val NEXT = 245 * 1024

        // The opening target, and a deletion beside 28 KiB of held statements and two rows.
        const val OPENING_BYTES = 80 * 1024
        const val DELETE = 3_600
        const val DUPLICATE = 14 * 1024
        const val BESIDE = 10_500
        const val HEADER = 400
        const val SMALL_PAYLOAD = 300
        const val LARGE_PAYLOAD = 57_384

        // Two plans on one connection: a held purge, a statement beside it, then a removal of 128 KiB.
        const val HELD_PURGE = 4_000
        const val BESIDE_BRANCH = 24_620
        const val REMOVAL = 128 * 1024

        // Four queued statements of 10.5 KiB, and a small purge.
        const val QUEUED = 4
        const val QUEUED_BYTES = 10_752
        const val PURGE = 300
    }
}
