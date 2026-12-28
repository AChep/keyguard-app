package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.NamedHeader
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.session.REFUSED_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import com.artemchep.keyguard.feature.nativeaccount.session.SessionOut
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The driver of a session and the registry of an account's sessions: a removal acts on sessions
 * at once, a hand-over is given to the stream only while its state is the account's, a newer
 * stream replaces a session, and a device that removed itself stops.
 */
@Suppress("TooManyFunctions") // One test for each way a session goes, and what makes their streams.
class NativeSessionsTest {
    private val a = firstDevice("A")
    private val b = pairDevice(a, "B")
    private val c = pairDevice(a, "C")

    init {
        settle(listOf(a, b, c))
    }

    @Test
    fun `a removal closes the session with the device in its transaction, and what it wrote before still arrives`() {
        // B writes an item that only A gets.
        val fromB = noteRow("From B")
        b.saved(NativeChange.NewItem(fromB))
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            val ac = link(a, c, counter)
            awaitQuiet(counter, ab, ac)
            assertNotNull(a.cipher(fromB.cipherId))
            assertTrue(a.sessions.isOpen(a.accountId, b.device))
            assertTrue(a.sessions.isOpen(a.accountId, c.device))

            // Before the removal returns, the session with B is closed; the one with C is not.
            val written = ab.link.a.written.get()
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
            assertFalse(a.sessions.isOpen(a.accountId, b.device))
            assertTrue(a.sessions.isOpen(a.accountId, c.device))
            awaitQuiet(counter, ab, ac)
            assertEquals(written, ab.link.a.written.get(), "A gave B's stream nothing after the removal.")
            assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), ab.ends[a.name])
            (ab.jobs + ac.jobs).forEach { it.cancelAndJoin() }
        }
        // What B wrote before still reaches C, through A; the removal too.
        settle(listOf(a, c))
        assertSynced(a, c)
        assertNotNull(c.cipher(fromB.cipherId))
        // A and C keep no session with B: one that opens is closed at once.
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), ab.ends[a.name])
            ab.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a removal before the next slice prevents it reaching the writer`() {
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            a.givenMessages.clear()
            var removedAt: Long? = null
            a.beforeSend = { peer ->
                if (peer == b.device && removedAt == null) {
                    assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
                    removedAt = ab.link.a.written.get()
                }
            }
            val item = noteRow("Made before the removal")
            a.saved(NativeChange.NewItem(item))
            awaitQuiet(counter, ab)
            assertNotNull(removedAt)
            assertEquals(removedAt, ab.link.a.written.get())
            assertTrue(
                a.givenMessages.none { (peer, message) ->
                    peer == b.device && message is SessionMessage.BundlePart
                },
            )
            assertNull(b.cipher(item.cipherId))
            assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), ab.ends[a.name])
            ab.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a purge before a slice is planned is reflected in its first plan`() {
        val item = noteRow("To delete")
        a.saved(NativeChange.NewItem(item))
        settle(listOf(a, b))
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            var purged = false
            var plannedAt: Long? = null
            a.onPlanned = { peer, plan ->
                if (peer == b.device && plannedAt == null) plannedAt = plan.stateNumber
            }
            a.beforeSend = { peer ->
                if (peer == b.device && !purged) {
                    purged = true
                    assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(item.cipherId))))
                }
            }
            a.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/name", text("Renamed")))))
            awaitQuiet(counter, ab)
            assertTrue(purged)
            assertEquals(a.stateNumber(), plannedAt)
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        settle(listOf(a, b))
        assertSynced(a, b)
        assertNull(b.cipher(item.cipherId))
    }

    @Test
    fun `a save inside a caller's transaction tells the sessions once that transaction commits`() {
        val told = mutableListOf<String>()
        val save = NativeAccountSave(a.manager, testNativeCrypto, a.clock, changed = { told += it })
        val one = NativeSave(listOf(NativeChange.NewItem(noteRow("One"))))
        a.locked { database ->
            database.transaction {
                assertIs<NativeSaveAnswer.Saved>(save.inTransaction(database, a.accountId, one))
                assertEquals(emptyList(), told)
            }
        }
        assertEquals(listOf(a.accountId), told)
        told.clear()
        val two = NativeSave(listOf(NativeChange.NewItem(noteRow("Two"))))
        a.locked { database ->
            database.transaction {
                assertIs<NativeSaveAnswer.Saved>(save.inTransaction(database, a.accountId, two))
                rollback()
            }
        }
        assertEquals(emptyList(), told)
    }

    @Test
    fun `a newer stream to the same device replaces the running session`() = runBlocking {
        val counter = AtomicLong()
        val first = link(a, b, counter)
        awaitQuiet(counter, first)
        val second = link(a, b, counter)
        awaitQuiet(counter, first, second)
        assertEquals(NativeSessionEnd.Replaced, first.ends[a.name])
        assertTrue(a.sessions.isOpen(a.accountId, b.device))
        b.saved(NativeChange.NewItem(noteRow("Over the second")))
        awaitQuiet(counter, first, second)
        assertSynced(a, b)
        (first.jobs + second.jobs).forEach { it.cancelAndJoin() }
    }

    @Test
    fun `a device that removed itself stops, keeps no session, takes nothing and writes nothing`() {
        val item = noteRow("Before")
        a.saved(NativeChange.NewItem(item))
        settle(listOf(a, b))
        assertEquals(
            NativeHostAnswer.Refused(StatementRefusal.LostOnItself),
            runBlocking { b.removeDevice(b.device, lost = true) },
        )
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            awaitQuiet(counter, ab)
            assertTrue(b.sessions.isOpen(b.accountId, a.device))
            assertIs<NativeHostAnswer.Signed>(b.removeDevice(b.device))
            assertFalse(b.sessions.isOpen(b.accountId, a.device))
            awaitQuiet(counter, ab)
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        // What it holds is a kept copy: its rows have ids of their own.
        val collection = Id.parseHex(assertNotNull(a.cipher(item.cipherId)).data_.collectionIds.single())
        val kept = com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptIds.of(b.primitives, b.token)
            .item(collection, checkNotNull(ItemIds.item(item.cipherId)))
        assertNull(b.cipher(item.cipherId))
        // It writes nothing.
        val refused = b.save(NativeChange.Parts(kept, listOf(NativePartChange.Set("/name", text("After")))))
        assertIs<NativeSaveAnswer.Refused>(refused)
        println("A device that removed itself: a save is ${refused.reason}.")
        // It takes nothing: what A writes after does not reach it, by hand either.
        val later = noteRow("Later")
        a.saved(NativeChange.NewItem(later))
        val bundles = handOverByHand(a, b).bundles
        bundles.forEach { takeByHand(b, a, it) }
        assertNull(b.cipher(later.cipherId))
        // What it holds still shows.
        assertEquals("Before", assertNotNull(b.cipher(kept)).data_.name)
    }

    @Test
    fun `a peer that keeps sending headers its rows do not name is refused until the session ends`() = runBlocking {
        val items = listOf(noteRow("Its row"), noteRow("Not named"))
        items.forEach { a.saved(NativeChange.NewItem(it)) }
        val bundle = handOverByHand(a, b).bundles.single()
        val (row, stray) = bundle.entries.filter { it.payload != null }
        val unnamed = NamedHeader(stray.header, checkNotNull(stray.deviceAdd))
        val bad = bundle.copy(entries = listOf(row.copy(named = List(UNNAMED) { unnamed })))
        val link = MemoryLink(counter = AtomicLong())
        val ended = async { b.sessions.run(b.accountId, a.device, link.b) }
        // A, by hand: the module's session over the other end of the stream.
        val peer = Session(primitives = a.primitives)
        val view = checkNotNull(a.locked { NativeHanding(a.primitives).view(it, a.accountId, b.device, a.now) })
        suspend fun give(outs: List<SessionOut>) =
            outs.filterIsInstance<SessionOut.Send>().flatMap { it.frames }.forEach { link.a.write(it) }
        give(peer.open(view, now = 0))
        give(peer.receiveFrame(checkNotNull(link.a.read()), now = 1))
        repeat(REFUSED_LIMIT / UNNAMED + 1) { give(peer.send(listOf(bad), emptyList())) }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Refused), withTimeout(30_000) { ended.await() })
        // B took the entry of the row, and nothing of the header it does not name.
        assertEquals(1, items.count { b.cipher(it.cipherId) != null })
        assertEquals(0L, b.inboxCount())
    }

    @Test
    fun `a change of the state that gives the peer nothing sends nothing, and asks for no more`() = runBlocking {
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        awaitQuiet(counter, ab)
        var made = 0
        a.beforeSend = { if (it == b.device) made++ }
        val written = counter.get()
        repeat(CHANGES) { a.sessions.changed(a.accountId) }
        awaitQuiet(counter, ab)
        assertEquals(written, counter.get(), "An empty hand-over is not sent.")
        assertTrue(made in 1..CHANGES, "One hand-over for each change, not more: $made")
        assertTrue(a.sessions.isSettled(a.accountId, b.device))
        assertTrue(b.sessions.isSettled(b.accountId, a.device))
        ab.jobs.forEach { it.cancelAndJoin() }
    }

    @Test
    fun `a session settles once a giver handed what its peer lacks, and once the peer took it`() = runBlocking {
        val item = noteRow("Settles")
        a.saved(NativeChange.NewItem(item))
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        withTimeout(10_000) {
            while (a.device !in b.sessions.running(b.accountId) || b.device !in a.sessions.running(a.accountId)) {
                delay(5)
            }
            assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
            assertTrue(b.sessions.awaitSettled(b.accountId, a.device))
        }
        assertNotNull(b.cipher(item.cipherId))
        awaitQuiet(counter, ab)
        assertSynced(a, b)
        ab.jobs.forEach { it.cancelAndJoin() }
    }

    @Test
    fun `the rows of what a session gave go once its stream wrote it, and stay where it never did`() = runBlocking {
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val gated = GatedStream(link.a)
        val running = RunningLink(a, b, link)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, gated) }
        running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        awaitQuiet(counter, running)
        // The link stops draining as the hand-over is given.
        val once = AtomicBoolean(true)
        a.beforeSend = { if (once.getAndSet(false)) gated.hold() }
        val item = noteRow("Given, never written")
        a.saved(NativeChange.NewItem(item))
        val rows = a.outbox(b.device)
        assertTrue(rows.isNotEmpty())
        withTimeout(10_000) { gated.waiting.first { it } }
        assertEquals(rows, a.outbox(b.device))
        // The stream dies with the frames: the rows stay for the mailbox.
        link.cut()
        running.jobs.forEach { it.cancelAndJoin() }
        a.beforeSend = {}
        assertEquals(rows, a.outbox(b.device))
        assertNull(b.cipher(item.cipherId))

        // A session whose stream writes them: they go.
        val again = link(a, b, counter)
        awaitQuiet(counter, again)
        assertNotNull(b.cipher(item.cipherId))
        assertTrue(a.outbox(b.device).isEmpty())
        again.link.cut()
        again.jobs.forEach { it.cancelAndJoin() }
    }

    /**
     * A's session with B over a stream that does not drain: a save of A has frames, a hand-over
     * among them, wait for the link. Then [close] closes the session, the stream drains, and
     * nothing is written after [close] returned.
     */
    private fun assertNothingWrittenAfter(close: suspend CoroutineScope.(RunningLink) -> Unit) = runBlocking {
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val gated = GatedStream(link.a)
        val running = RunningLink(a, b, link)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, gated) }
        running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        awaitQuiet(counter, running)
        gated.hold()
        val item = noteRow("Waits for the link")
        a.saved(NativeChange.NewItem(item))
        withTimeout(10_000) { gated.waiting.first { it } }
        close(running)
        val written = link.a.written.get()
        gated.release()
        awaitQuiet(counter, running)
        assertEquals(written, link.a.written.get(), "A wrote to B's stream after it was closed.")
        assertNull(b.cipher(item.cipherId))
        running.jobs.forEach { it.cancelAndJoin() }
    }

    @Test
    fun `a frame that waits for the link when a removal is taken is not written after it`() =
        assertNothingWrittenAfter {
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
            assertFalse(a.sessions.isOpen(a.accountId, b.device))
        }

    @Test
    fun `a frame that waits for the link when a newer stream replaces the session is not written after it`() =
        assertNothingWrittenAfter {
            val newer = MemoryLink(counter = AtomicLong())
            // The newer stream's session replaces the one before as it starts.
            val job = launch { a.sessions.run(a.accountId, b.device, newer.a) }
            withTimeout(10_000) {
                while (!a.sessions.isOpen(a.accountId, b.device) || newer.a.written.get() == 0L) yield()
            }
            job.cancelAndJoin()
        }

    /**
     * A's session with B over a stream whose writes are held after they were called, after the
     * session's last look at whether it is closed, with a save's frames waiting; with [flush], B's
     * side went first, so that A's session ended by itself and flushes them. Then a removal of B
     * is taken on another coroutine. A write held where a cancellation reaches it gives the stream
     * nothing; one held where it does not ([nonCancellable]) keeps the removal from returning
     * until it is let go. After the removal returned, the stream takes nothing more.
     */
    private fun assertRemovalWhileWriteHeld(
        nonCancellable: Boolean,
        flush: Boolean,
    ) = runBlocking {
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a, nonCancellable)
        val running = RunningLink(a, b, link)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, held) }
        val bSide = launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        running.jobs += bSide
        awaitQuiet(counter, running)
        held.hold()
        val item = noteRow("Held in the write")
        a.saved(NativeChange.NewItem(item))
        withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
        if (flush) {
            // B's side goes, and the stream with it: A's session ends by itself and flushes.
            bSide.cancelAndJoin()
            withTimeout(WAIT_MILLIS) { while (!a.sessions.isFlushing(a.accountId, b.device)) delay(POLL_MILLIS) }
        }
        val before = link.a.written.get()
        val removal = async(Dispatchers.Default) { a.removeDevice(b.device) }
        // A failure lets go of what it holds: a held write would keep the test from ending.
        try {
            if (nonCancellable) {
                // The removal's transaction is over, and it still does not return.
                withTimeout(WAIT_MILLIS) { while (a.sessions.isOpen(a.accountId, b.device)) delay(POLL_MILLIS) }
                a.manager.mutate("after the removal") { }.bind()
                val early = withTimeoutOrNull(HELD_MILLIS) { removal.await() }
                assertNull(early, "The removal returned while a write was held.")
                held.release()
            }
            assertIs<NativeHostAnswer.Signed>(withTimeout(WAIT_MILLIS) { removal.await() })
            val atReturn = link.a.written.get()
            assertEquals(if (nonCancellable) before + 1 else before, atReturn)
            held.release()
            awaitQuiet(counter)
            assertEquals(atReturn, link.a.written.get(), "A wrote to B's stream after the removal returned.")
            assertEquals(0, held.held.value)
            assertNull(b.cipher(item.cipherId))
        } finally {
            held.release()
            removal.cancel()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a write held after its check when a removal is taken gives the stream nothing, and the removal returns`() =
        assertRemovalWhileWriteHeld(nonCancellable = false, flush = false)

    @Test
    fun `a removal returns only once a write that does not take a cancellation is over, and nothing goes after`() =
        assertRemovalWhileWriteHeld(nonCancellable = true, flush = false)

    @Test
    fun `a write held while a session that ended by itself flushes gives the stream nothing after a removal`() =
        assertRemovalWhileWriteHeld(nonCancellable = false, flush = true)

    @Test
    fun `a removal taken while a session flushes returns only once a write that takes no cancellation is over`() =
        assertRemovalWhileWriteHeld(nonCancellable = true, flush = true)

    @Test
    fun `a removal whose listener throws after a writer was cancelled still returns only once that writer is over`() =
        runBlocking {
            val counter = AtomicLong()
            val link = MemoryLink(counter = counter)
            val held = HeldWriteStream(link.a, nonCancellable = true)
            val running = RunningLink(a, b, link)
            running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, held) }
            running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
            awaitQuiet(counter, running)
            // Told after the sessions were closed, in the removal's transaction: it throws.
            val stop = a.sessions.addKeptListener { _, _, _ -> error("A listener that throws.") }
            held.hold()
            a.saved(NativeChange.NewItem(noteRow("Held in the write")))
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val removal = async(Dispatchers.Default) { runCatching { a.removeDevice(b.device) } }
            try {
                // The session was closed and its writer cancelled; the transaction then failed.
                withTimeout(WAIT_MILLIS) { while (a.sessions.isOpen(a.accountId, b.device)) delay(POLL_MILLIS) }
                a.manager.mutate("after the removal") { }.bind()
                val early = withTimeoutOrNull(HELD_MILLIS) { removal.await() }
                assertNull(early, "The removal returned while the writer it cancelled was still writing.")
                held.release()
                val failed = withTimeout(WAIT_MILLIS) { removal.await() }
                assertTrue(failed.isFailure, "$failed")
                assertEquals(0, held.held.value)
                // Rolled back: B is still a device of the account.
                assertTrue(a.locked { AccountState.of(a.store().statementHoldings()).isActive(b.device) })
            } finally {
                stop()
                held.release()
                removal.cancel()
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }

    @Test
    fun `a session whose own judge takes the removal of its peer ends, and does not wait for itself`() = runBlocking {
        // C removes B; B, by hand, hands A that removal in their session.
        assertIs<NativeHostAnswer.Signed>(c.removeDevice(b.device))
        val bundles = handOverByHand(c, a).bundles
        val link = MemoryLink(counter = AtomicLong())
        val ended = async { a.sessions.run(a.accountId, b.device, link.b) }
        val peer = Session(primitives = b.primitives)
        val view = checkNotNull(b.locked { NativeHanding(b.primitives).view(it, b.accountId, a.device, b.now) })
        suspend fun give(outs: List<SessionOut>) =
            outs.filterIsInstance<SessionOut.Send>().flatMap { it.frames }.forEach { link.a.write(it) }
        give(peer.open(view, now = 0))
        give(peer.receiveFrame(checkNotNull(link.a.read()), now = 1))
        give(peer.send(bundles, emptyList()))
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), withTimeout(WAIT_MILLIS) { ended.await() })
        assertFalse(a.sessions.isOpen(a.accountId, b.device))
    }

    @Test
    fun `a session is not settled between two frames of one message of its peer`() = runBlocking {
        val link = MemoryLink(counter = AtomicLong())
        val running = async { a.sessions.run(a.accountId, b.device, link.b) }
        // B, by hand: the module's session over the other end of the stream.
        val peer = Session(primitives = b.primitives)
        val view = checkNotNull(b.locked { NativeHanding(b.primitives).view(it, b.accountId, a.device, b.now) })
        suspend fun give(frames: List<ByteArray>) = frames.forEach { link.a.write(it) }
        give(peer.open(view, now = 0).filterIsInstance<SessionOut.Send>().flatMap { it.frames })
        withTimeout(WAIT_MILLIS) {
            while (b.device !in a.sessions.running(a.accountId)) delay(POLL_MILLIS)
            assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
        }
        val big = Bundle(statements = listOf(PublicBytes(ByteArray(BIG_STATEMENT) { 7 })))
        val frames = peer.send(listOf(big), emptyList()).filterIsInstance<SessionOut.Send>().flatMap { it.frames }
        assertTrue(frames.size > 1)
        give(frames.take(1))
        assertNull(
            withTimeoutOrNull(HELD_MILLIS) { a.sessions.awaitSettled(a.accountId, b.device) },
            "A was settled with a part of its peer's message joined and the rest to come.",
        )
        assertFalse(a.sessions.isSettled(a.accountId, b.device))
        running.cancelAndJoin()
    }

    @Test
    fun `a frame the reader queued is work under way until the driver handled it`() = runBlocking {
        // On one thread: between the reader's queueing a frame and its next read, the driver
        // has not run.
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val seen = mutableListOf<Boolean>()
        var watching = false
        val watched = object : ByteStream by link.a {
            var queued = false

            override suspend fun read(): ByteArray? {
                if (watching && queued) seen += a.sessions.isSettled(a.accountId, b.device)
                return link.a.read().also { queued = it != null }
            }
        }
        val running = RunningLink(a, b, link)
        running.jobs += launch { a.sessions.run(a.accountId, b.device, watched) }
        running.jobs += launch { b.sessions.run(b.accountId, a.device, link.b) }
        awaitQuiet(counter, running)
        withTimeout(10_000) { assertTrue(a.sessions.awaitSettled(a.accountId, b.device)) }
        assertTrue(a.sessions.isSettled(a.accountId, b.device))
        watching = true
        // B's save: its frames reach A, settled and idle.
        val save = NativeAccountSave(b.manager, testNativeCrypto, b.clock, b.sessions)
        val fromB = NativeSave(listOf(NativeChange.NewItem(noteRow("From B"))))
        assertIs<NativeSaveAnswer.Saved>(save(b.accountId, fromB).bind())
        awaitQuiet(counter, running)
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.none { it }, "A was settled with a frame queued: $seen")
        running.jobs.forEach { it.cancelAndJoin() }
    }

    @Test
    fun `a peer that writes and reads nothing makes no more frames wait than the reader's mark`() = runBlocking {
        val link = MemoryLink(counter = AtomicLong())
        val reads = AtomicLong()
        val counted = object : ByteStream by link.b {
            override suspend fun read(): ByteArray? = link.b.read().also { if (it != null) reads.incrementAndGet() }
        }
        // A's driver waits for the lock from its first step: what the peer writes waits for it.
        val held = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            a.manager.mutate("hold") {
                held.complete(Unit)
                gate.await()
            }.bind()
        }
        held.await()
        val running = async { a.sessions.run(a.accountId, b.device, counted) }
        try {
            // B, by hand: its Hello, then messages of a type A skips, and it reads nothing.
            val view = checkNotNull(b.locked { NativeHanding(b.primitives).view(it, b.accountId, a.device, b.now) })
            Session(primitives = b.primitives).open(view, now = 0)
                .filterIsInstance<SessionOut.Send>().flatMap { it.frames }
                .forEach { link.a.write(it) }
            val writer = FrameWriter()
            // The Hello was message 1 of the peer's stream: these go on from 2.
            writer.frames(MessageBytes(UNKNOWN_TYPE, ByteArray(1)))
            repeat(PEER_FRAMES) { writer.frames(MessageBytes(UNKNOWN_TYPE, ByteArray(8))).forEach { link.a.write(it) } }
            withTimeout(WAIT_MILLIS) {
                val readerHeld = { a.sessions.readQueue(a.accountId, b.device)?.third == true }
                while (reads.get() <= READER_MARK_FRAMES + 1 && !readerHeld()) {
                    delay(POLL_MILLIS)
                }
            }
            gate.complete(Unit)
            withTimeout(WAIT_MILLIS) {
                while (reads.get() < PEER_FRAMES + 1 || a.sessions.readQueue(a.accountId, b.device)?.first != 0L) {
                    delay(POLL_MILLIS)
                }
            }
            val most = checkNotNull(a.sessions.readQueue(a.accountId, b.device)).second
            assertTrue(most <= READER_MARK_FRAMES + 1, "$most frames waited for the driver at once.")
        } finally {
            gate.complete(Unit)
            holder.join()
            running.cancelAndJoin()
        }
    }

    private companion object {
        /** A message type the build does not know: the session skips it. */
        const val UNKNOWN_TYPE = 0x7f

        /** What a peer that reads nothing writes. */
        const val PEER_FRAMES = 2_000

        /** How long a test waits for what must come. */
        const val WAIT_MILLIS = 30_000L

        /** How long a test looks for what must not come: a removal that returns while a write is held. */
        const val HELD_MILLIS = 500L

        const val POLL_MILLIS = 5L

        /** A statement of more than one frame. */
        const val BIG_STATEMENT = 70_000

        /** The headers its row does not name that each bundle of the peer carries. */
        const val UNNAMED = 100

        const val CHANGES = 5
    }
}
