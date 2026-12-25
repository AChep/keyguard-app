package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A hand-over planned and made in slices is the whole hand-over, in its order (the app's choice). */
class SlicesTest {
    private val account = TestAccount(AccountType.Shareable)
    private val collection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val hostDevice = account.deviceAdd(account.host)
    private val hostOther = account.deviceAdd(account.host)
    private val guestDevice = account.deviceAdd(guest.id)
    private val statements: List<Statement> =
        listOf(collection.create, guest, grant, hostDevice, hostOther, guestDevice)

    /** A chain of [count] entries of [device] in the collection, each replacing the one before. */
    private fun chain(
        device: DeviceAdd,
        count: Int,
        from: EntryHeader? = null,
        auth: Id = collection.id,
    ): List<EntryHeader> {
        val item = account.id()
        val out = mutableListOf<EntryHeader>()
        var prev = from
        repeat(count) {
            val entry = account.entry(device, collection, item, prev = prev, replaces = setOfNotNull(prev), auth = auth)
            out += entry
            prev = entry
        }
        return out
    }

    private fun questions(
        device: DeviceAdd,
        statements: List<Statement>,
        headers: List<EntryHeader>,
    ) = MemoryGiveQuestions.of(account.holdings(checkNotNull(device.by), device, statements, headers))

    /** For every size of a slice, the plan's slices put together are [handOver]'s answer. */
    private fun assertSlicesAreWhole(
        questions: GiveQuestions,
        peer: Id,
        peerEnds: Ends?,
        peerAsks: List<Ask> = emptyList(),
    ): HandOver {
        val whole = handOver(questions, peer, peerEnds, peerAsks)
        val rows = planHandOver(questions, peer, peerEnds).rows.size
        for (limit in 1..maxOf(1, rows + 1)) {
            val plan = planHandOver(questions, peer, peerEnds)
            assertEquals(whole.entries.take(rows).map { it.entry }, plan.rows)
            val (assembled, slices) = assembleSlices(plan, questions, limit, peerAsks)
            assertEquals(whole.parts(), assembled.parts(), "Slices of $limit rows.")
            assertEquals(maxOf(1, (rows + limit - 1) / limit), slices.size, "Slices of $limit rows.")
            slices.drop(1).forEach { slice ->
                assertTrue(slice.asks.isEmpty() && slice.names.isEmpty() && slice.boxes.isEmpty())
            }
        }
        return whole
    }

    @Test
    fun `a chain with a branch in slices is the whole hand-over`() {
        val trunk = chain(hostDevice, 4)
        val item = trunk.first().change.item
        // Two entries name the same `prev`: the chain branches.
        val left = account.entry(hostDevice, collection, item, prev = trunk.last(), replaces = setOf(trunk.last()))
        val right = account.entry(hostDevice, collection, item, prev = trunk.last(), replaces = setOf(trunk.last()))
        val more = chain(hostDevice, 3, from = left)
        val other = chain(hostDevice, 2)
        val giver = questions(hostDevice, statements, trunk + left + right + more + other)
        val peer = questions(hostOther, statements, trunk.take(1))
        val whole = assertSlicesAreWhole(giver, hostOther.id, endsToward(peer, hostDevice.id))
        assertEquals(trunk.size - 1 + 2 + more.size + other.size, whole.entries.size)
    }

    @Test
    fun `a short catch-up reads by id and a longer one falls back to links in the same order`() {
        val entries = chain(hostDevice, 32)
        val giver = questions(hostDevice, statements, entries)
        var scans = 0
        val counted = object : GiveQuestions by giver {
            override fun links(chain: ChainId): Map<Id, Id?> {
                scans++
                return entries.associate { it.id to it.prev }
            }
        }
        fun catchUp(missing: Int) {
            val peer = questions(hostOther, statements, entries.dropLast(missing))
            val ends = endsToward(peer, hostDevice.id)
            assertEquals(entries.takeLast(missing).map { it.id }, planHandOver(counted, hostOther.id, ends).rows)
        }
        catchUp(1)
        assertEquals(0, scans)
        catchUp(27)
        assertEquals(1, scans)
    }

    @Test
    fun `a whole cut needs no scan and a gap behind the same cut still needs an ask`() {
        val entries = chain(guestDevice, 12, auth = grant.id)
        val cut = account.revoke(grant, mapOf(entries.last().chain to setOf(entries.last().id)))
        val all = statements + cut
        val ends = endsToward(questions(hostOther, all, entries), hostDevice.id)
        var scans = 0
        fun asks(held: List<EntryHeader>): List<Ask> {
            val giver = questions(hostDevice, all, held)
            val counted = object : GiveQuestions by giver {
                override fun chain(chain: ChainId) = giver.chain(chain).also { scans++ }
            }
            return handOver(counted, hostOther.id, ends).asks
        }
        val missing = entries[3]
        val ask = Ask(AskKind.Header, missing.id)
        assertFalse(ask in asks(entries))
        assertEquals(0, scans)
        assertTrue(ask in asks(entries - missing))
        assertEquals(1, scans)
    }

    @Test
    fun `a chain a cut-off covers in slices is the whole hand-over`() {
        val entries = chain(guestDevice, 5, auth = grant.id)
        val revoke = account.revoke(grant, mapOf(ChainId(guestDevice.id, grant.id) to setOf(entries[3].id)))
        val all = statements + revoke
        val giver = questions(hostDevice, all, entries)
        val peer = questions(hostOther, all, emptyList())
        val whole = assertSlicesAreWhole(giver, hostOther.id, endsToward(peer, hostDevice.id))
        // From the entry the cut-off names backwards, newest first.
        assertEquals(entries.take(4).reversed().map { it.id }, whole.entries.map { it.entry })
    }

    @Test
    fun `a header held by its id alone comes with the entry that names it in its slice`() {
        val guestChain = chain(guestDevice, 3, auth = grant.id)
        // The giver holds the last of the guest's chain without what lies behind it.
        val alone = guestChain.last()
        val item = account.id()
        val naming = account.entry(hostDevice, collection, item, replaces = setOf(alone))
        val after = account.entry(hostDevice, collection, item, prev = naming, replaces = setOf(naming))
        val other = account.deviceAdd(guest.id)
        val removal = account.deviceRemove(other, lost = false)
        val giver = questions(hostDevice, statements + other + removal, listOf(alone, naming, after))
        val peer = questions(hostOther, statements, emptyList())
        val ends = endsToward(peer, hostDevice.id)
        val whole = assertSlicesAreWhole(giver, hostOther.id, ends)
        assertTrue(whole.entries.any { row -> row.named.any { it.header == alone.id } }, "rows: ${whole.entries}")
        assertEquals(listOf(removal.id), whole.removals[guest.id])
        // Where the peer has it in this session, it does not come.
        val has = PeerHas().apply { addById(alone.id) }
        val plan = planHandOver(giver, hostOther.id, ends, peerHas = has)
        val (_, slices) = assembleSlices(plan, giver, limit = 1, peerAsks = emptyList(), peerHas = has)
        assertTrue(slices.flatMap { it.entries }.none { row -> row.named.any { it.header == alone.id } })
        assertEquals(listOf(naming.id, after.id), slices.flatMap { it.entries }.map { it.entry })
    }

    @Test
    fun `a private part goes in slices to its person's own device and to nobody else`() {
        val own = (0 until 4).fold(emptyList<EntryHeader>()) { out, _ ->
            out + account.entry(
                hostDevice,
                account.host,
                KeyRef.OfPrivatePart(account.host),
                account.id(),
                prev = out.lastOrNull(),
            )
        }
        val shared = chain(hostDevice, 2)
        val giver = questions(hostDevice, statements, own + shared)
        val ownPeer = questions(hostOther, statements, emptyList())
        val toOwn = assertSlicesAreWhole(giver, hostOther.id, endsToward(ownPeer, hostDevice.id))
        assertEquals((own + shared).map { it.id }.toSet(), toOwn.entries.map { it.entry }.toSet())
        val guestPeer = questions(guestDevice, statements, emptyList())
        val toGuest = assertSlicesAreWhole(giver, guestDevice.id, endsToward(guestPeer, hostDevice.id))
        assertEquals(shared.map { it.id }, toGuest.entries.map { it.entry })
    }

    @Test
    fun `answers and asks go in the first slice and the cases of the hand-over's tests are whole`() {
        // As in `HandingTest`: an entry names a header of the private part, and a cut-off a prev.
        val own = account.entry(hostDevice, account.host, KeyRef.OfPrivatePart(account.host), account.id())
        val entry = account.entry(guestDevice, collection, account.id(), replaces = setOf(own))
        val behind = chain(guestDevice, 3, auth = grant.id)
        val revoke = account.revoke(grant, mapOf(ChainId(guestDevice.id, grant.id) to setOf(behind.last().id)))
        val all = statements + revoke
        val giver = questions(hostOther, all, listOf(own, entry, behind.last()) + chain(hostOther, 3))
        val peer = questions(hostDevice, all, listOf(own))
        val asks = listOf(Ask(AskKind.Header, entry.id), Ask(AskKind.Payload, entry.id))
        val whole = assertSlicesAreWhole(giver, hostDevice.id, endsToward(peer, hostOther.id), asks)
        assertTrue(whole.asks.isNotEmpty(), "asks: ${whole.asks}")
        // With the peer's ends not known: the answers alone.
        assertSlicesAreWhole(giver, hostDevice.id, null, asks)
    }

    /**
     * [questions] of what [device] holds, every header counting, with nothing lacked: no rebuild
     * runs, so that a chain of very many entries is planned at once.
     */
    private fun countingQuestions(
        device: DeviceAdd,
        headers: List<EntryHeader>,
    ): GiveQuestions {
        val holdings = account.holdings(checkNotNull(device.by), device, statements, headers)
        val counts = HeaderFacts(readable = true, whole = true, verdict = EntryVerdict.Counts)
        val memory = MemoryGiveQuestions(holdings, headers.associate { it.id to counts })
        return object : GiveQuestions by memory {
            override fun lacking(): Map<ItemKey, Set<Id>> = emptyMap()

            override fun namedInPrivatePart(): Map<ItemKey, Set<Id>> = emptyMap()

            override fun notReceived(): List<Id> = emptyList()
        }
    }

    @Test
    fun `a fork over a long chain is planned first entry first without a deep visit`() {
        // A device restored from a backup writes from an old end: two ends over a long shared part.
        val shared = chain(hostDevice, LONG_CHAIN)
        val left = chain(hostDevice, 3, from = shared.last())
        val right = chain(hostDevice, 3, from = shared.last())
        val giver = countingQuestions(hostDevice, shared + left + right)
        val rows = planHandOver(giver, hostOther.id, Ends.None).rows
        assertEquals(shared.map { it.id }, rows.take(shared.size))
        assertEquals((left + right).map { it.id }.toSet(), rows.drop(shared.size).toSet())
        val at = rows.withIndex().associate { it.value to it.index }
        (shared + left + right).forEach { entry ->
            entry.prev?.let { prev -> assertTrue(at.getValue(prev) < at.getValue(entry.id)) }
        }
    }

    @Test
    fun `a row the peer has is not planned a walk stops where it was told and a statement it has does not go`() {
        val first = chain(hostDevice, 6)
        val giver = questions(hostDevice, statements, first)
        val peer = questions(hostOther, statements, emptyList())
        val ends = endsToward(peer, hostDevice.id)
        val all = first.map { it.id }
        assertEquals(all, planHandOver(giver, hostOther.id, ends).rows)
        // A stop ends the walk back at it, as an entry the peer's ends show.
        val stops = PeerHas().apply { addStop(first[3].id) }
        assertEquals(all.drop(4), planHandOver(giver, hostOther.id, ends, peerHas = stops).rows)
        // A row that went with its payload is not planned; the walk goes on past it.
        val row = PeerHas().apply {
            addRow(first[3].id)
            addPayload(first[3].id)
        }
        assertEquals(all - first[3].id, planHandOver(giver, hostOther.id, ends, peerHas = row).rows)
        // Nor does a statement the peer has.
        val removal = account.deviceRemove(guestDevice, lost = false)
        val withRemoval = questions(hostDevice, statements + removal, first)
        val peerEnds = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        assertTrue(removal.id in handOver(withRemoval, hostOther.id, peerEnds).statements)
        val statementHas = PeerHas().apply { addStatement(removal.id) }
        val sliced = planHandOver(withRemoval, hostOther.id, peerEnds, peerHas = statementHas)
            .slice(withRemoval, peerHas = statementHas)
        assertFalse(removal.id in sliced.statements)
    }

    @Test
    fun `a header the peer has by its id alone is still planned as a row and the walk goes past it`() {
        // A late answer to an ask, or a header that came with an entry: the peer may hold it
        // without the entries behind it, and without it as an entry of its chain.
        val first = chain(hostDevice, 6)
        val giver = questions(hostDevice, statements, first)
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        val byId = PeerHas().apply { addById(first[3].id) }
        val plan = planHandOver(giver, hostOther.id, ends, peerHas = byId)
        assertEquals(first.map { it.id }, plan.rows)
        assertEquals(first.map { it.id }, plan.slice(giver, peerHas = byId).entries.map { it.entry })
    }

    @Test
    fun `a row given without its payload is not planned again and planning reads no payload of it`() {
        val first = chain(hostDevice, 4)
        val memory = questions(hostDevice, statements, first)
        var payloadReads = 0
        val giver = object : GiveQuestions by memory {
            override fun payload(entry: Id) = memory.payload(entry).also { payloadReads++ }
        }
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        // The rows went without their payloads; this device holds every payload now.
        val has = PeerHas().apply { first.forEach { addRow(it.id) } }
        val plan = planHandOver(giver, hostOther.id, ends, peerHas = has)
        assertEquals(emptyList(), plan.rows)
        assertEquals(0, payloadReads, "Planning read the payload state of rows the peer has.")
        // The payloads go by the peer's asks: alone, and each answers its ask.
        val asks = first.map { Ask(AskKind.Payload, it.id) }
        val slice = plan.slice(giver, peerAsks = asks, peerHas = has)
        assertEquals(first.map { it.id }, slice.payloads)
        assertEquals(asks.toSet(), slice.answered)
    }

    @Test
    fun `a payload the peer has is not sent again by an ask or with its row`() {
        val first = chain(hostDevice, 3)
        val giver = questions(hostDevice, statements, first)
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        // Its payload went alone, by an ask, before its row.
        val has = PeerHas().apply { addPayload(first[1].id) }
        val plan = planHandOver(giver, hostOther.id, ends, peerHas = has)
        assertEquals(first.map { it.id }, plan.rows)
        val ask = Ask(AskKind.Payload, first[1].id)
        val slice = plan.slice(giver, limit = 1, peerAsks = listOf(ask), peerHas = has)
        assertEquals(emptyList(), slice.payloads)
        assertEquals(setOf(ask), slice.answered)
        val later = generateSequence { if (plan.hasMore) plan.slice(giver, limit = 1, peerHas = has) else null }
        val rows = (listOf(slice) + later).flatMap { it.entries }
        assertEquals(first.map { it.id }, rows.map { it.entry })
        assertEquals(listOf(true, false, true), rows.map { it.payload })
    }

    @Test
    fun `sizing a rejected row spends neither its answer nor the header that comes with it`() {
        val named = chain(guestDevice, 3, auth = grant.id).last()
        val first = chain(hostDevice, 1).single()
        val second = account.entry(hostDevice, collection, account.id(), prev = first, replaces = setOf(named))
        val giver = questions(hostDevice, statements, listOf(first, second, named))
        val remote = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        val plan = planHandOver(giver, hostOther.id, remote)
        val asks = listOf(Ask(AskKind.Header, second.id), Ask(AskKind.Payload, second.id))
        val bytes = object : ObjectBytes {
            override fun header(id: Id) = PublicBytes(ByteArray(512))
            override fun statement(id: Id) = PublicBytes(ByteArray(10_000))
            override fun payload(id: Id) = PublicBytes(ByteArray(512))
        }
        // Both rows would fit with one writer. The named header brings a second writer.
        val budget = SliceBudget(bytes, 16 * 1024)
        val start = plan.slice(giver, peerAsks = asks, budget = budget)
        assertEquals(listOf(first.id), start.entries.map { it.entry })
        assertEquals(1, plan.sliced)
        assertEquals(asks.associateWith { 1 }, start.ahead)
        assertTrue(start.answered.isEmpty() && start.payloads.isEmpty())
        val end = plan.slice(giver, peerAsks = asks, budget = budget)
        assertEquals(second.id, end.entries.single().entry)
        assertEquals(named.id, end.entries.single().named.single().header)
        assertEquals(asks.toSet(), end.answered)
        assertFalse(plan.hasMore)
    }

    @Test
    fun `an ask a row of a later slice answers is ahead with the row's place and answered by the row`() {
        val first = chain(hostDevice, 6)
        val giver = questions(hostDevice, statements, first)
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        val plan = planHandOver(giver, hostOther.id, ends)
        val last = first.last().id
        val asks = listOf(Ask(AskKind.Header, last), Ask(AskKind.Payload, last))
        val slice = plan.slice(giver, limit = 2, peerAsks = asks)
        assertEquals(emptySet(), slice.answered)
        assertEquals(asks.associateWith { first.size - 1 }, slice.ahead)
        assertTrue(slice.entries.none { it.entry == last } && slice.payloads.isEmpty())
        // A plan of the peer's newer ends, which show the row: the header goes by its id, the payload alone.
        val newer = endsToward(questions(hostOther, statements, first), hostDevice.id)
        val again = planHandOver(giver, hostOther.id, newer)
        assertEquals(emptyList(), again.rows)
        val answer = again.slice(giver, peerAsks = asks)
        assertEquals(asks.toSet(), answer.answered)
        assertEquals(listOf(last), answer.entries.map { it.entry })
        assertEquals(listOf(last), answer.payloads)
    }

    @Test
    fun `a row of a covered chain given by a plan that was dropped does not stop the next plan's walk`() {
        val entries = chain(guestDevice, 5, auth = grant.id)
        val revoke = account.revoke(grant, mapOf(ChainId(guestDevice.id, grant.id) to setOf(entries[3].id)))
        val all = statements + revoke
        val giver = questions(hostDevice, all, entries)
        val ends = endsToward(questions(hostOther, all, emptyList()), hostDevice.id)
        val has = PeerHas()
        val plan = planHandOver(giver, hostOther.id, ends, peerHas = has)
        val newestFirst = entries.take(4).reversed().map { it.id }
        assertEquals(newestFirst, plan.rows)
        // The first slice gives the newest, as the app records it; then the state moves on and the plan is dropped.
        val first = plan.slice(giver, limit = 1, peerHas = has).entries.single()
        assertEquals(newestFirst.first(), first.entry)
        has.addRow(first.entry)
        if (first.payload) has.addPayload(first.entry)
        assertEquals(newestFirst.drop(1), planHandOver(giver, hostOther.id, ends, peerHas = has).rows)
        // Once a plan was given whole, a walk stops at each end it walked from.
        plan.walkedFrom.forEach(has::addStop)
        assertEquals(emptyList(), planHandOver(giver, hostOther.id, ends, peerHas = has).rows)
    }

    @Test
    fun `a slice reads a bounded number of the headers its rows bring`() {
        // The guest's chain is not walked here (a walk stops at its end), yet the host's entry
        // names its last, which names the one before, and so on down the chain.
        val guestChain = chain(guestDevice, LONG_NAMING, auth = grant.id)
        val naming = account.entry(hostDevice, collection, account.id(), replaces = setOf(guestChain.last()))
        val memory = questions(hostDevice, statements, guestChain + naming)
        var lookups = 0
        val giver = object : GiveQuestions by memory {
            override fun header(id: Id) = memory.header(id).also { lookups++ }
        }
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        val has = PeerHas().apply { guestChain.forEach { addStop(it.id) } }
        val plan = planHandOver(giver, hostOther.id, ends, peerHas = has)
        assertEquals(listOf(naming.id), plan.rows)
        lookups = 0
        val slice = plan.slice(giver, peerHas = has, headerLimit = SLICE_HEADERS)
        assertEquals(SLICE_HEADERS, slice.entries.single().named.size)
        assertTrue(lookups <= 2 * SLICE_HEADERS, "A slice looked up $lookups headers.")
        // Without a bound, as in a hand-over in one piece, the whole chain comes.
        val whole = planHandOver(giver, hostOther.id, ends, peerHas = has).slice(giver, peerHas = has)
        assertEquals(LONG_NAMING, whole.entries.single().named.size)
    }

    @Test
    fun `a header two rows name comes once and a payload a row carries does not go alone too`() {
        val guestChain = chain(guestDevice, 3, auth = grant.id)
        val alone = guestChain.last()
        val one = account.entry(hostDevice, collection, account.id(), replaces = setOf(alone))
        val two = account.entry(hostDevice, collection, account.id(), replaces = setOf(alone))
        val giver = questions(hostDevice, statements, listOf(alone, one, two))
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        val asks = listOf(Ask(AskKind.Payload, one.id), Ask(AskKind.Header, two.id))
        val whole = assertSlicesAreWhole(giver, hostOther.id, ends, asks)
        assertEquals(1, whole.entries.sumOf { row -> row.named.count { it.header == alone.id } })
        assertEquals(emptyList(), whole.payloads)
        assertEquals(asks.toSet(), whole.answered)
        // In slices of one row each, as the app makes them: once in the plan, and the payload with its row.
        val plan = planHandOver(giver, hostOther.id, ends)
        val (_, slices) = assembleSlices(plan, giver, limit = 1, peerAsks = asks)
        val named = slices.flatMap { it.entries }.sumOf { row -> row.named.count { it.header == alone.id } }
        assertEquals(1, named)
        assertTrue(slices.all { it.payloads.isEmpty() })
    }

    @Test
    fun `a removal behind a shared tip goes only when the signer rows differ`() {
        val other = account.deviceAdd(account.host)
        val removal = account.deviceRemove(other, lost = false)
        val tip = account.deviceAdd(account.host).let { it.copy(base = it.base.copy(prev = setOf(removal.id))) }
        val all = statements + other + removal + tip
        val giver = questions(hostDevice, all, chain(hostDevice, 1))
        val equal = endsToward(questions(hostOther, all, emptyList()), hostDevice.id)
        val missing = endsToward(questions(hostOther, all - removal, emptyList()), hostDevice.id)
        val row = equal.statements.getValue(account.host)
        assertEquals(row.tips, missing.statements.getValue(account.host).tips)
        assertFalse(removal.id in row.tips)

        val shared = assertSlicesAreWhole(giver, hostOther.id, equal)
        assertEquals(listOf(removal.id), shared.removals[account.host])
        assertTrue(shared.statements.isEmpty())
        val repair = assertSlicesAreWhole(giver, hostOther.id, missing)
        assertEquals(listOf(removal.id), repair.statements)
        assertFailsWith<IllegalStateException> {
            checkSliceRemovals(listOf(shared), giver, missing, idBytes(giver))
        }
    }

    @Test
    fun `known ends need no second statement scan and a later explicit ask still goes`() {
        val giver = questions(hostDevice, statements, chain(hostDevice, 2))
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        val held = giver.statements()
        var scans = 0
        val counted = object : Map<Id, Statement> by held.statements {
            override val values get() = held.statements.values.also { scans++ }
        }
        val state = GiverState.of(held.copy(statements = counted), TEST_ENDS_PRIMITIVES)
        val plan = planHandOver(giver, hostOther.id, ends, giverState = state)
        assertTrue(plan.slice(giver, limit = 1, giverState = state).statements.isEmpty())
        scans = 0
        val ask = Ask(AskKind.Statement, hostDevice.id)
        val next = plan.slice(giver, limit = 1, peerAsks = listOf(ask), giverState = state)
        assertEquals(listOf(hostDevice.id), next.statements)
        assertEquals(0, scans)
    }

    @Test
    fun `each slice names only its own writers and the host`() {
        val other = account.deviceAdd(guest.id)
        val removal = account.deviceRemove(other, lost = false)
        val entries = chain(hostDevice, 1) + chain(guestDevice, 1, auth = grant.id)
        val giver = questions(hostDevice, statements + other + removal, entries)
        val plan = planHandOver(giver, hostOther.id, Ends.None)
        val (whole, slices) = assembleSlices(plan, giver, limit = 1, peerAsks = emptyList())
        assertEquals(listOf(removal.id), whole.removals[guest.id])
        assertEquals(2, slices.size)
        slices.forEach { slice ->
            assertEquals(guest.id in slice.writers.values, guest.id in slice.removals)
        }
    }

    @Test
    fun `with unknown ends a late payload brings its writer's removal before the payload`() {
        val other = account.deviceAdd(guest.id)
        val removal = account.deviceRemove(other, lost = false)
        val entry = chain(guestDevice, 1, auth = grant.id).single()
        val giver = questions(hostDevice, statements + other + removal, listOf(entry))
        val ids = List(STATEMENT_ASKS_LIMIT + 1) { account.id() }
        val plan = planHandOver(giver, hostOther.id, null, statementAsks = StatementAsks(ids, ids))
        val first = plan.slice(giver)
        assertTrue(plan.hasMore)
        assertFalse(removal.id in first.statements)
        val ask = Ask(AskKind.Payload, entry.id)
        val second = plan.slice(giver, peerAsks = listOf(ask))
        assertEquals(listOf(entry.id), second.payloads)
        assertEquals(listOf(removal.id), second.statements)
        checkSliceRemovals(listOf(first, second), giver, null, idBytes(giver))
    }

    @Test
    fun `a bundle that names too few removals of its own objects is caught`() {
        // The host removes a device of its own: a removal of the writer of every row.
        val third = account.deviceAdd(account.host)
        val removal = account.deviceRemove(third, lost = false)
        val all = statements + third + removal
        val first = chain(hostDevice, 3)
        val giver = questions(hostDevice, all, first)
        val ends = endsToward(questions(hostOther, statements, emptyList()), hostDevice.id)
        val plan = planHandOver(giver, hostOther.id, ends)
        val (_, slices) = assembleSlices(plan, giver, limit = 1, peerAsks = emptyList())
        assertTrue(slices.any { slice -> slice.removals.values.flatten().contains(removal.id) })
        val fewer = slices.map { slice ->
            HandOver(
                basis = slice.basis,
                host = slice.host,
                statements = slice.statements,
                entries = slice.entries,
                payloads = slice.payloads,
                asks = slice.asks,
                writers = slice.writers,
                removals = emptyMap(),
            )
        }
        assertFailsWith<IllegalStateException> { checkSliceRemovals(fewer, giver, ends, idBytes(giver)) }
        // A removal named that no bundle carries, and the peer's ends do not show, is caught too.
        val uncarried = slices.map { slice ->
            val (basis, host) = slice.basis to slice.host
            HandOver(basis, host, emptyList(), slice.entries, slice.payloads, slice.asks, slice.writers, slice.removals)
        }
        assertFailsWith<IllegalStateException> { checkSliceRemovals(uncarried, giver, ends, idBytes(giver)) }
    }

    private companion object {
        /** The shared part of a fork: far deeper than a visit by recursion goes. */
        const val LONG_CHAIN = 100_000

        /** A chain each entry of which names the one before: more headers than a slice brings. */
        const val LONG_NAMING = 600

        /** The headers a slice's rows bring at most, as the app bounds it. */
        const val SLICE_HEADERS = 256
    }
}
