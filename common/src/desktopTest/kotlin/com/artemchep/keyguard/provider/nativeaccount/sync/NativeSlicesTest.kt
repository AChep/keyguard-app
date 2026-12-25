package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.give.planHandOver
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A hand-over in slices between devices on real databases, joined by streams in memory, with a
 * small slice: a new device of an account of several hundred entries takes it all, each entry
 * and payload crossing the stream once and none going back; saves and arrivals meanwhile go
 * too; a cut session goes on where it stopped; a removal makes the plan again and nothing
 * reaches the removed device after it; the giver settles only once the last slice is written;
 * and no slice is made while more frames than the mark wait for the stream.
 */
@Suppress("TooManyFunctions") // One test for each thing a hand-over in slices must keep, and their fixture.
class NativeSlicesTest {
    /** What a device read from its peers' bundles: how often each header and each payload came. */
    private class Crossed {
        val headers = ConcurrentHashMap<Id, Int>()
        val payloads = ConcurrentHashMap<String, Int>()

        fun clear() {
            headers.clear()
            payloads.clear()
        }
    }

    private fun SyncDevice.watchReads(): Crossed {
        val crossed = Crossed()
        onBundleRead = { _, bundle ->
            bundle.rows.forEach { row ->
                crossed.headers.merge(row.header.id, 1, Int::plus)
                row.named.forEach { crossed.headers.merge(it.header.id, 1, Int::plus) }
                row.payload?.let { crossed.payloads.merge(digest(it), 1, Int::plus) }
            }
            bundle.payloads.forEach { crossed.payloads.merge(digest(it), 1, Int::plus) }
        }
        return crossed
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    private fun SyncDevice.entryIds(): Set<Id> =
        rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1).mapTo(HashSet(), Id::parseHex)

    private fun SyncDevice.payloadDigests(): Set<String> =
        rows("SELECT hex(bytes) FROM nativePayload WHERE accountId = ? AND state = 'held'", 1)
            .mapTo(HashSet()) { digest(it.hexToByteArray()) }

    private fun SyncDevice.small(): SyncDevice = apply {
        sliceRows = SLICE_ROWS
        restart()
    }

    /**
     * A with several hundred entries in several chains, its own and C's, among them its private
     * part and one item with many changes; and B, new, with a few entries of its own.
     */
    private class Fixture(
        val a: SyncDevice,
        val b: SyncDevice,
        val c: SyncDevice,
        val busy: String,
    )

    private fun fixture(): Fixture {
        val a = firstDevice("A")
        val c = pairDevice(a, "C")
        repeat(2) { round ->
            c.saved(*Array(ITEMS) { NativeChange.NewItem(noteRow("C $round $it", notes = "From C")) })
        }
        settle(listOf(a, c))
        repeat(4) { round ->
            a.saved(
                *Array(ITEMS) { index ->
                    NativeChange.NewItem(noteRow("A $round $index", notes = "Text").copy(favorite = index % 3 == 0))
                },
            )
        }
        val busy = noteRow("Busy")
        a.saved(NativeChange.NewItem(busy))
        repeat(CHANGES) { change ->
            a.saved(NativeChange.Parts(busy.cipherId, listOf(NativePartChange.Set("/notes", text("Change $change")))))
        }
        val b = pairDevice(a, "B")
        b.saved(*Array(OWN) { NativeChange.NewItem(noteRow("B $it")) })
        return Fixture(a.small(), b.small(), c.small(), busy.cipherId)
    }

    @Test
    fun `a new device takes it all in slices, each entry and payload crossing once, none going back`() {
        val (a, b) = fixture().let { it.a to it.b }
        val bOwn = b.entryIds()
        val bOwnPayloads = b.payloadDigests()
        val aHeld = a.entryIds()
        assertTrue(aHeld.size > SEVERAL_HUNDRED, "A holds ${aHeld.size} entries.")
        val toB = b.watchReads()
        val toA = a.watchReads()
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        assertSynced(a, b)
        assertTrue(b.arrivals.get() > aHeld.size / SLICE_ROWS / 2, "B took ${b.arrivals} bundles.")
        // Each entry B lacked, and its payload, crossed once; nothing else did.
        assertEquals(aHeld, toB.headers.keys)
        assertEquals(emptyMap(), toB.headers.filterValues { it != 1 })
        assertEquals(b.payloadDigests() - bOwnPayloads, toB.payloads.keys)
        assertEquals(emptyMap(), toB.payloads.filterValues { it != 1 })
        // A was handed B's own entries alone, once each: nothing went back.
        assertEquals(bOwn, toA.headers.keys)
        assertEquals(emptyMap(), toA.headers.filterValues { it != 1 })
        assertEquals(emptyMap(), toA.payloads.filterValues { it != 1 })
    }

    @Test
    fun `the plan by the store's links of each chain is the plan by each header read by its id`() {
        val (a, b) = fixture().let { it.a to it.b }
        val ends = b.locked { NativeHanding(b.primitives).view(it, b.accountId, a.device, b.now) }?.ends
        a.locked { database ->
            database.transaction {
                val store = a.store()
                var linksRead = 0
                var headersRead = 0
                val counted = object : GiveQuestions by store {
                    override fun links(chain: ChainId): Map<Id, Id?>? = store.links(chain).also { linksRead++ }

                    override fun header(id: Id) = store.header(id).also { headersRead++ }
                }
                val byHeader = object : GiveQuestions by store {
                    override fun links(chain: ChainId): Map<Id, Id?>? = null
                }
                val rows = planHandOver(counted, b.device, ends).rows
                assertTrue(rows.size > SEVERAL_HUNDRED, "${rows.size} rows planned.")
                // The walks read the store's links, one read of each chain walked, and no header of a row.
                assertTrue(linksRead in 1..store.chains().size, "The links of $linksRead chains were read.")
                assertTrue(headersRead < rows.size / 2, "$headersRead headers were read for ${rows.size} rows.")
                assertEquals(planHandOver(byHeader, b.device, ends).rows, rows)
                // Where the peer has some of them, both stop and leave out alike.
                val has = PeerHas().apply {
                    rows.filterIndexed { index, _ -> index % 7 == 3 }.forEach(::addStop)
                    rows.filterIndexed { index, _ -> index % 11 == 5 }.forEach {
                        addRow(it)
                        addPayload(it)
                    }
                }
                val fewer = planHandOver(store, b.device, ends, peerHas = has).rows
                assertTrue(fewer.size < rows.size)
                assertEquals(planHandOver(byHeader, b.device, ends, peerHas = has).rows, fewer)
            }
        }
    }

    @Test
    fun `what the giver saves and a third device hands it while it slices arrives too`() {
        val fixture = fixture()
        val (a, b, c) = Triple(fixture.a, fixture.b, fixture.c)
        val fromA = noteRow("Saved while slicing")
        val fromC = noteRow("From C while slicing")
        runBlocking {
            val counter = AtomicLong()
            val ac = link(a, c, counter)
            awaitQuiet(counter, ac)
            var slices = 0
            a.beforeSend = { peer ->
                if (peer == b.device) {
                    slices += 1
                    when (slices) {
                        MIDDLE -> a.saved(NativeChange.NewItem(fromA))

                        MIDDLE + 2 -> c.saved(NativeChange.NewItem(fromC))

                        MIDDLE + 4 -> a.saved(
                            NativeChange.Parts(fixture.busy, listOf(NativePartChange.Set("/notes", text("While")))),
                        )
                    }
                }
            }
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab, ac)
            assertTrue(slices > MIDDLE + 4, "A made $slices slices.")
            (ab.jobs + ac.jobs).forEach { it.cancelAndJoin() }
        }
        assertSynced(a, b, c)
        listOf(fromA, fromC).forEach { assertNotNull(b.cipher(it.cipherId)) }
        assertEquals("While", assertNotNull(b.cipher(fixture.busy)).data_.notes)
    }

    @Test
    fun `a session cut in the middle is followed by one that hands only what the peer's ends still lack`() {
        val (a, b) = fixture().let { it.a to it.b }
        val toB = b.watchReads()
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter, budget = CUT_AFTER)
            awaitQuiet(counter, ab)
            assertTrue(ab.link.wasCut)
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        val before = b.entryIds()
        assertTrue(before.size < a.entryIds().size, "The cut session handed B everything.")
        toB.clear()
        b.restart()
        a.restart()
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        assertSynced(a, b)
        assertEquals(emptySet(), toB.headers.keys intersect before, "B was handed again what it held.")
        assertEquals(emptyMap(), toB.headers.filterValues { it != 1 })
    }

    @Test
    fun `a removal taken in the middle makes the plan again, and nothing reaches the removed device after it`() {
        val fixture = fixture()
        val (a, b, c) = Triple(fixture.a, fixture.b, fixture.c)
        val item = noteRow("Waits for C's link")
        runBlocking {
            val counter = AtomicLong()
            // C's stream does not drain: what A gives it waits.
            val acLink = MemoryLink(counter = counter)
            val gated = GatedStream(acLink.a)
            val ac = RunningLink(a, c, acLink)
            ac.jobs += launch { ac.ends[a.name] = a.sessions.run(a.accountId, c.device, gated) }
            ac.jobs += launch { ac.ends[c.name] = c.sessions.run(c.accountId, a.device, acLink.b) }
            awaitQuiet(counter, ac)
            gated.hold()
            a.saved(NativeChange.NewItem(item))
            withTimeout(10_000) { gated.waiting.first { it } }
            var slices = 0
            var writtenAtRemoval: Long? = null
            a.beforeSend = { peer ->
                if (peer == b.device && ++slices == MIDDLE) {
                    assertIs<NativeHostAnswer.Signed>(a.removeDevice(c.device))
                    writtenAtRemoval = acLink.a.written.get()
                }
            }
            val plannedAt = mutableListOf<Long>()
            a.onPlanned = { peer, plan ->
                if (peer == b.device) plannedAt += plan.stateNumber
            }
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            gated.release()
            awaitQuiet(counter, ab, ac)
            assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), ac.ends[a.name])
            assertEquals(assertNotNull(writtenAtRemoval), acLink.a.written.get(), "A wrote to C after the removal.")
            assertTrue(plannedAt.distinct().size >= 2, "The removal must cause a new plan for B.")
            (ab.jobs + ac.jobs).forEach { it.cancelAndJoin() }
        }
        assertNull(c.cipher(item.cipherId))
        assertSynced(a, b)
        assertNotNull(b.cipher(item.cipherId))
    }

    @Test
    fun `a sync of one account ends, and the giver is settled only once its last slice was written`() {
        val (a, b) = fixture().let { it.a to it.b }
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter, writeDelayMillis = 1)
            withTimeout(60_000) {
                while (b.device !in a.sessions.running(a.accountId)) delay(5)
                assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
            }
            val written = ab.link.a.written.get()
            awaitQuiet(counter, ab)
            assertEquals(written, ab.link.a.written.get(), "A wrote after it was settled.")
            assertTrue(a.sessions.isSettled(a.accountId, b.device))
            assertTrue(b.sessions.isSettled(b.accountId, a.device))
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        assertSynced(a, b)
    }

    @Test
    fun `between two slices, with the writer drained and the driver idle, the giver is not settled`() {
        val a = firstDevice("A")
        repeat(2) { round -> a.saved(*Array(ITEMS) { NativeChange.NewItem(noteRow("A $round $it")) }) }
        // B holds nothing A lacks: what A hands is all there is between them.
        val b = pairDevice(a, "B").small()
        a.small()
        val seen = mutableListOf<Boolean>()
        runBlocking {
            val counter = AtomicLong()
            var slices = 0
            a.beforeSend = { peer -> if (peer == b.device) slices++ }
            a.beforeSliceTurn = { peer ->
                if (peer == b.device && slices > 0) {
                    // The next slice's turn is held: the driver is idle; the writer drains.
                    withTimeout(10_000) {
                        while (checkNotNull(a.sessions.backlog(a.accountId, peer)).first > 0) delay(1)
                    }
                    seen += a.sessions.isSettled(a.accountId, peer)
                }
            }
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            assertTrue(slices > 2, "A made $slices slices.")
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue(seen.size > 1, "Looked ${seen.size} times.")
        assertTrue(seen.none { it }, "A was settled with a slice to come: $seen")
        assertSynced(a, b)
    }

    @Test
    fun `a queued slice yields when a state change fills the last frame before its turn`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        a.saved(*Array(12) { NativeChange.NewItem(noteRow("Row $it")) })
        a.sliceRows = 1
        a.restart()
        runBlocking {
            val counter = AtomicLong()
            val link = MemoryLink(counter = counter)
            val gated = GatedStream(link.a)
            val running = RunningLink(a, b, link)
            fun backlog() = checkNotNull(a.sessions.backlog(a.accountId, b.device)).first
            var changed = false
            val turns = mutableListOf<Long>()
            a.beforeSliceTurn = { turns += backlog() }
            a.beforeSend = {
                gated.hold()
                if (!changed && backlog() == WRITER_MARK_FRAMES - 2) {
                    // This slice adds one frame. The new ends take the last place
                    // after the next turn is posted but before the driver takes it.
                    changed = true
                    a.saved(NativeChange.NewItem(noteRow("One more")))
                }
            }
            running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, gated) }
            running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
            try {
                withTimeout(10_000) { while (turns.isEmpty() || backlog() < WRITER_MARK_FRAMES) delay(1) }
                assertTrue(changed)
                assertTrue(turns.all { it < WRITER_MARK_FRAMES }, "A turn ran after the queue filled: $turns")
                a.beforeSend = {}
                gated.release()
                awaitQuiet(counter, running)
                running.awaitOpenAndSettled()
                assertSynced(a, b)
            } finally {
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `no slice is made while more frames than the mark wait for the stream`() {
        val (a, b) = fixture().let { it.a to it.b }
        runBlocking {
            val counter = AtomicLong()
            val link = MemoryLink(counter = counter)
            val gated = GatedStream(link.a)
            val running = RunningLink(a, b, link)
            val waiting = mutableListOf<Long>()
            a.beforeSend = { peer ->
                if (peer == b.device) {
                    // From the first slice on, the stream does not drain.
                    if (waiting.isEmpty()) gated.hold()
                    waiting += checkNotNull(a.sessions.backlog(a.accountId, peer)).first
                }
            }
            running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, gated) }
            running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
            // Slices are made until the frames that wait reach the mark.
            withTimeout(10_000) { gated.waiting.first() }
            delay(HELD_MILLIS)
            val heldSlices = waiting.size
            delay(HELD_MILLIS)
            assertEquals(heldSlices, waiting.size, "A slice was made while the stream did not drain.")
            assertTrue(heldSlices <= WRITER_MARK_FRAMES.toInt() + 1, "$heldSlices slices while held.")
            gated.release()
            awaitQuiet(counter, running)
            assertTrue(waiting.size > heldSlices)
            assertTrue(waiting.all { it < WRITER_MARK_FRAMES }, "Frames that waited at each slice: $waiting")
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertSynced(a, b)
    }

    private companion object {
        const val SLICE_ROWS = 8
        const val ITEMS = 25
        const val CHANGES = 40
        const val OWN = 12
        const val SEVERAL_HUNDRED = 150
        const val MIDDLE = 4
        const val CUT_AFTER = 12
        const val HELD_MILLIS = 300L
    }
}
