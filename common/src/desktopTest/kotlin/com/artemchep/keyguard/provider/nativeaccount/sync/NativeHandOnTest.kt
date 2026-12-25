package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.NamedHeader
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.ASKS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.session.Session
import com.artemchep.keyguard.feature.nativeaccount.session.SessionOut
import com.artemchep.keyguard.feature.nativeaccount.session.SessionView
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.wentWell
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountPass
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStored
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.intakeOf
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.share.useUp
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/**
 * A session tracks the peer's rows, missing payloads and outstanding requests. It must retry
 * unanswered requests after a change and wait for pending work before settling. Erased payloads
 * stay local, and reaching the session limit must allow the next session to resume.
 */
@Suppress("TooManyFunctions", "LargeClass")
class NativeHandOnTest {
    private fun SyncDevice.entryIds(): Set<Id> =
        rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1).mapTo(HashSet(), Id::parseHex)

    private fun SyncDevice.heldPayloads(): Set<Id> =
        rows("SELECT hex(entryId) FROM nativePayload WHERE accountId = ? AND state = 'held'", 1)
            .mapTo(HashSet(), Id::parseHex)

    private fun SyncDevice.view(peer: SyncDevice): SessionView =
        checkNotNull(locked { NativeHanding(primitives).view(it, accountId, peer.device, now) })

    private fun SyncDevice.edited(
        cipherId: String,
        notes: String,
    ) = saved(NativeChange.Parts(cipherId, listOf(NativePartChange.Set("/notes", text(notes)))))

    /** The rows this device plans toward [peer], whose ends are [ends], with [peerHas] recorded. */
    private fun SyncDevice.planned(
        peer: SyncDevice,
        ends: Ends,
        peerHas: PeerHas,
    ): List<Id> = locked { db ->
        checkNotNull(NativeHanding(primitives).plan(db, accountId, peer.device, ends, emptySet(), peerHas)).plan.rows
    }

    /** [bundles] with no payload in any row: a giver that did not hold them. */
    private fun withoutPayloads(bundles: List<Bundle>): List<Bundle> =
        bundles.map { bundle -> bundle.copy(entries = bundle.entries.map { it.copy(payload = null) }) }

    /** [c] saves an item, and [to] takes its entries from [c] by hand without their payloads. Returns the entries. */
    private fun savedWithoutPayloads(
        c: SyncDevice,
        vararg to: SyncDevice,
    ): Set<Id> {
        val before = c.entryIds()
        c.saved(NativeChange.NewItem(noteRow("From ${c.name}", notes = "Its payload")))
        val new = c.entryIds() - before
        to.forEach { device ->
            withoutPayloads(handOverByHand(c, device).bundles).forEach { takeByHand(device, c, it) }
        }
        to.forEach { device -> assertTrue(new.none { it in device.heldPayloads() }) }
        return new
    }

    /**
     * The other end of a session with a real device, by hand: the module's machine with [view],
     * which reads every frame, collects each bundle it is handed whole, and sends what the test
     * gives it, nothing more.
     */
    private class HandPeer(
        private val link: MemoryLink,
        private val view: SessionView,
    ) {
        val session = Session(primitives = testEnrolment.primitives)
        val handed = java.util.concurrent.CopyOnWriteArrayList<Bundle>()
        private var now = 0L

        suspend fun give(outs: List<SessionOut>) =
            outs.filterIsInstance<SessionOut.Send>().flatMap { it.frames }.forEach { link.a.write(it) }

        suspend fun open() = give(session.open(view, now = 0))

        /** Sends [bundles] with [lacking], as the machine makes them; returns how many frames went. */
        suspend fun send(
            bundles: List<Bundle>,
            lacking: List<Ask>,
        ): Int {
            val outs = session.send(bundles, lacking)
            give(outs)
            return outs.filterIsInstance<SessionOut.Send>().sumOf { it.frames.size }
        }

        /** Shows [ends] as its own from now on; returns how many frames went. */
        suspend fun show(
            ends: Ends,
            primitives: com.artemchep.keyguard.feature.nativeaccount.codec.Primitives,
        ): Int {
            val outs = session.stateChanged(SessionView(true, ends, ends.digest(primitives)))
            give(outs)
            return outs.filterIsInstance<SessionOut.Send>().sumOf { it.frames.size }
        }

        fun CoroutineScope.read(): Job = launch {
            while (true) {
                val frame = link.a.read() ?: break
                val outs = session.receiveFrame(frame, now = ++now)
                outs.filterIsInstance<SessionOut.Judge>().forEach { handed += it.bundle }
                give(outs)
            }
        }
    }

    private fun SyncDevice.plansTo(peer: Id): List<NativeHandOverPlan> {
        val plans = java.util.concurrent.CopyOnWriteArrayList<NativeHandOverPlan>()
        onPlanned = { to, plan -> if (to == peer) plans += plan }
        return plans
    }

    /** The header ids of the rows of [bundles], with whether each carried its payload. */
    private fun rowsOf(
        device: SyncDevice,
        bundles: List<Bundle>,
    ): List<Pair<Id, Boolean>> {
        val arrivals = NativeArrivals(device.primitives)
        return bundles.flatMap { bundle -> arrivals.read(bundle).rows.map { it.header.id to (it.payload != null) } }
    }

    // -------------------------------------------------------------------- tracking peer holdings

    @Test
    fun `a header the peer handed by its id alone is still handed to it as a row`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val item = noteRow("Many changes")
        val before = a.entryIds()
        a.saved(NativeChange.NewItem(item))
        repeat(CHANGES) { a.edited(item.cipherId, "$it") }
        val chain = a.entryIds() - before
        val named = chain.first()
        val fromB = b.entryIds().let { all ->
            b.saved(NativeChange.NewItem(noteRow("From B")))
            (b.entryIds() - all).single()
        }
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        // B, by hand, with ends that show nothing: A hands it all it holds.
        val peer = HandPeer(link, SessionView(true, Ends.None, Ends.None.digest(b.primitives)))
        val running = async { a.sessions.run(a.accountId, b.device, link.b) }
        peer.open()
        // Before its ends: a row of its own chain, and with it, by its id alone, an entry of A's.
        val rowBytes = b.locked { PublicBytes(checkNotNull(b.store().headerBytes(fromB))) }
        val namedBytes = a.locked {
            a.store().let { checkNotNull(it.headerBytes(named)) to checkNotNull(it.statementBytes(a.device)) }
        }
        val row = BundleEntry(
            header = rowBytes,
            named = listOf(NamedHeader(PublicBytes(namedBytes.first), PublicBytes(namedBytes.second))),
        )
        peer.give(peer.session.send(listOf(Bundle(entries = listOf(row))), emptyList()))
        val reader = with(peer) { read() }
        withTimeout(WAIT_MILLIS) {
            while (!rowsOf(a, peer.handed).map { it.first }.containsAll(chain - named)) delay(POLL_MILLIS)
        }
        awaitQuiet(counter)
        val handed = rowsOf(a, peer.handed).map { it.first }
        assertTrue(named in handed, "The header the peer had by its id alone was not handed as a row.")
        running.cancelAndJoin()
        reader.cancelAndJoin()
    }

    @Test
    fun `a row given without its payload does not go again, and the payload goes later by the peer's ask`() =
        runBlocking {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val c = pairDevice(a, "C")
            settle(listOf(a, b, c))
            val entries = savedWithoutPayloads(c, a)
            a.askGraceMillis = SHORT_GRACE_MILLIS
            a.restart()
            val link = MemoryLink(counter = AtomicLong())
            val peer = HandPeer(link, b.view(a))
            var slices = 0
            a.beforeSend = { to -> if (to == b.device) slices += 1 }
            val running = async { a.sessions.run(a.accountId, b.device, link.b) }
            peer.open()
            val reader = with(peer) { read() }
            withTimeout(WAIT_MILLIS) {
                while (!rowsOf(a, peer.handed).map { it.first }.containsAll(entries)) delay(POLL_MILLIS)
                assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
            }
            assertTrue(rowsOf(a, peer.handed).filter { it.first in entries }.none { it.second })
            // B asks for the payloads, as its arrival would: A tries them, cannot answer, and keeps them.
            val asks = entries.map { Ask(AskKind.Payload, it) }
            val tried = slices
            peer.send(listOf(Bundle(asks = asks)), asks)
            withTimeout(WAIT_MILLIS) {
                while (slices == tried) delay(POLL_MILLIS)
                assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
            }
            assertEquals(0, peer.handed.sumOf { it.payloads.size })
            // A takes the payloads from C, by hand, and is told: the kept asks are answered, the rows do not go again.
            handOverByHand(c, a, asks).bundles.forEach { takeByHand(a, c, it) }
            assertTrue(entries.all { it in a.heldPayloads() })
            val resting = slices
            a.sessions.changed(a.accountId)
            withTimeout(WAIT_MILLIS) {
                while (slices == resting) delay(POLL_MILLIS)
                assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
            }
            assertEquals(entries.size, peer.handed.sumOf { it.payloads.size })
            val rows = rowsOf(a, peer.handed).filter { it.first in entries }
            assertEquals(entries.size, rows.size, "A row went again: $rows")
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }

    @Test
    fun `a plan with no row left of what the peer lacks records its stops, a row without its payload too`() =
        runBlocking {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val c = pairDevice(a, "C")
            settle(listOf(a, b, c))
            // A holds C's new entries without their payloads, and many of its own.
            savedWithoutPayloads(c, a)
            val item = noteRow("A chain")
            a.saved(NativeChange.NewItem(item))
            repeat(CHANGES) { a.edited(item.cipherId, "$it") }
            a.sliceRows = SMALL_SLICE
            a.restart()
            val plans = java.util.concurrent.CopyOnWriteArrayList<NativeHandOverPlan>()
            var holdsBeforeTurn = 0
            a.beforeSliceTurn = { holdsBeforeTurn = a.lockHolds.count }
            a.givenMessages.clear()
            a.onPlanned = { to, plan ->
                if (to == b.device) {
                    if (plans.isEmpty()) {
                        assertEquals(1, a.lockHolds.count - holdsBeforeTurn)
                        assertTrue(
                            a.givenMessages.any { (peer, message) ->
                                peer == to && message is SessionMessage.BundlePart
                            },
                            "The first slice must be queued in the same hold that made its plan.",
                        )
                    }
                    plans += plan
                }
            }
            val link = MemoryLink(counter = AtomicLong())
            // B, by hand, shows no ends: A walks every chain it holds.
            val peer = HandPeer(link, SessionView(true, Ends.None, Ends.None.digest(b.primitives)))
            val running = async { a.sessions.run(a.accountId, b.device, link.b) }
            peer.open()
            val reader = with(peer) { read() }
            withTimeout(WAIT_MILLIS) {
                while (plans.isEmpty() || plans.last().hasMore || !a.sessions.isIdle(a.accountId, b.device)) {
                    delay(POLL_MILLIS)
                }
            }
            val first = plans.last()
            assertTrue(first.plan.rows.size > SMALL_SLICE, "${first.plan.rows.size} rows planned.")
            assertTrue(first.plan.walkedFrom.isNotEmpty())
            val made = plans.size
            // Nothing changed for B: the next plan walks from no end.
            a.sessions.changed(a.accountId)
            withTimeout(WAIT_MILLIS) { while (plans.size == made) delay(POLL_MILLIS) }
            assertEquals(emptyList(), plans.last().plan.walkedFrom, "The walks were not stopped.")
            assertEquals(emptyList(), plans.last().plan.rows)
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }

    @Test
    fun `a late answer to an ask is held by its id alone, and a row the peer handed unasked stops a walk`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val item = noteRow("A chain")
        val before = a.entryIds()
        a.saved(NativeChange.NewItem(item))
        repeat(CHANGES) { a.edited(item.cipherId, "$it") }
        val chain = (a.entryIds() - before)
        val ends = b.view(a).ends
        val all = a.planned(b, ends, PeerHas())
        val ordered = all.filter { it in chain }
        val middle = ordered[ordered.size / 2]
        val headerBytes = a.locked { PublicBytes(checkNotNull(a.store().headerBytes(middle))) }
        val read = NativeArrivals(a.primitives).read(Bundle(entries = listOf(BundleEntry(headerBytes))))
        // An ask this device sent in the session, closed since: the row answers it.
        val answered = PeerHas().also { read.handedTo(it, setOf(Ask(AskKind.Header, middle))) }
        val plannedAfterAnswer = a.planned(b, ends, answered)
        assertEquals(all, plannedAfterAnswer, "A late answer left something out.")
        // Unasked, the peer holds it as an entry of its chain: the walk stops there.
        val unasked = PeerHas().also { read.handedTo(it, emptySet()) }
        val plannedAfterRow = a.planned(b, ends, unasked)
        assertEquals(ordered.dropWhile { it != middle }.drop(1), plannedAfterRow.filter { it in chain })
    }

    // -------------------------------------------------------------------- retrying unanswered requests

    @Test
    fun `an ask the giver could not answer is answered once it can be, in the same session`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        // A and B hold C's new entries without their payloads.
        val entries = savedWithoutPayloads(c, a, b)
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        awaitQuiet(counter, ab)
        assertTrue(entries.none { it in b.heldPayloads() })
        // A gets the payloads from C a while later, and is told.
        handOverByHand(c, a, entries.map { Ask(AskKind.Payload, it) }).bundles.forEach { takeByHand(a, c, it) }
        a.sessions.changed(a.accountId)
        awaitQuiet(counter, ab)
        assertTrue(entries.all { it in b.heldPayloads() }, "B's ask of A was forgotten.")
        assertTrue(a.sessions.isOpen(a.accountId, b.device))
        ab.jobs.forEach { it.cancelAndJoin() }
    }

    @Test
    fun `an ask a planned row would answer is answered after that plan is dropped and the next does not plan it`() =
        runBlocking {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val c = pairDevice(a, "C")
            val item = noteRow("Many changes")
            a.saved(NativeChange.NewItem(item))
            repeat(CHANGES * 3) { a.edited(item.cipherId, "$it") }
            a.sliceRows = SMALL_SLICE
            a.restart()
            val far = a.planned(b, Ends.None, PeerHas()).last()
            val plans = a.plansTo(b.device)
            val ask = Ask(AskKind.Header, far)
            val link = MemoryLink(counter = AtomicLong())
            val peer = HandPeer(link, SessionView(true, Ends.None, Ends.None.digest(b.primitives)))
            suspend fun queued(frames: Int) = withTimeout(WAIT_MILLIS) {
                while (checkNotNull(a.sessions.readQueue(a.accountId, b.device)).first < frames) delay(1)
            }
            var slices = 0
            a.beforeSend = { to ->
                if (to == b.device) {
                    slices += 1
                    when (slices) {
                        // B asks for the header of the last row planned: the next slice tries it.
                        1 -> queued(peer.send(listOf(Bundle(asks = listOf(ask))), listOf(ask)))

                        // B shows every entry A holds before a removal forces a new plan.
                        2 -> queued(peer.show(a.view(b).ends, b.primitives))

                        3 -> assertIs<NativeHostAnswer.Signed>(a.removeDevice(c.device))
                    }
                }
            }
            val running = async { a.sessions.run(a.accountId, b.device, link.b) }
            peer.open()
            val reader = with(peer) { read() }
            withTimeout(WAIT_MILLIS) {
                while (slices < 3 || !a.sessions.isSettled(a.accountId, b.device)) delay(POLL_MILLIS)
            }
            assertTrue(far in plans.first().plan.rows)
            assertTrue(plans.any { it.stateNumber > plans.first().stateNumber && it.plan.rows.isEmpty() })
            assertTrue(far in rowsOf(a, peer.handed).map { it.first }, "The ask was forgotten.")
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }

    @Test
    fun `every kept ask is tried again after a change, the session not settled before, and none without one`() =
        runBlocking {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val c = pairDevice(a, "C")
            settle(listOf(a, b, c))
            val before = c.entryIds()
            c.saved(*Array(MANY_ASKS) { NativeChange.NewItem(noteRow("Item $it", notes = "Its payload")) })
            val entries = c.entryIds() - before
            assertEquals(MANY_ASKS, entries.size)
            // A and B hold the entries without their payloads.
            listOf(a, b).forEach { to ->
                withoutPayloads(handOverByHand(c, to).bundles).forEach { takeByHand(to, c, it) }
            }
            a.askGraceMillis = SHORT_GRACE_MILLIS
            a.restart()
            val link = MemoryLink(counter = AtomicLong())
            val peer = HandPeer(link, b.view(a))
            var slices = 0
            a.beforeSend = { to -> if (to == b.device) slices += 1 }
            val running = async { a.sessions.run(a.accountId, b.device, link.b) }
            peer.open()
            val reader = with(peer) { read() }
            val asks = entries.map { Ask(AskKind.Payload, it) }
            peer.send(listOf(Bundle(asks = asks)), asks)
            // A tries each and keeps it: it holds none of the payloads.
            withTimeout(WAIT_MILLIS) {
                while (slices < 2 || !a.sessions.awaitSettled(a.accountId, b.device)) delay(POLL_MILLIS)
            }
            assertEquals(0, peer.handed.sumOf { it.payloads.size })
            val restingSlices = slices
            // A gets every payload; between its slices it is not settled while kept asks wait to be tried again.
            val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, Boolean>>()
            a.beforeSliceTurn = { to ->
                if (to == b.device) {
                    withTimeout(WAIT_MILLIS) {
                        while (checkNotNull(a.sessions.backlog(a.accountId, to)).first > 0) delay(1)
                    }
                    seen += peer.handed.sumOf { it.payloads.size } to a.sessions.isSettled(a.accountId, to)
                }
            }
            handOverByHand(c, a, asks).bundles.forEach { takeByHand(a, c, it) }
            assertEquals(restingSlices, slices, "A made a slice with no change.")
            a.sessions.changed(a.accountId)
            withTimeout(WAIT_MILLIS) {
                while (slices == restingSlices) delay(POLL_MILLIS)
                assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
            }
            assertEquals(MANY_ASKS, peer.handed.sumOf { it.payloads.size }, "Kept asks were not all tried again.")
            assertTrue(seen.none { (handed, settled) -> settled && handed < MANY_ASKS }, "Settled early: $seen")
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }

    // -------------------------------------------------------------------- pending changes

    @Test
    fun `a change is work under way from its post until the driver handled it`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        awaitQuiet(counter, ab)
        withTimeout(WAIT_MILLIS) { assertTrue(a.sessions.awaitSettled(a.accountId, b.device)) }
        assertTrue(a.sessions.isSettled(a.accountId, b.device))
        // On one thread: the driver has not run between the post and this look.
        a.sessions.changed(a.accountId)
        assertFalse(a.sessions.isSettled(a.accountId, b.device), "Settled with a change not handled.")
        withTimeout(WAIT_MILLIS) { assertTrue(a.sessions.awaitSettled(a.accountId, b.device)) }
        ab.jobs.forEach { it.cancelAndJoin() }
    }

    // -------------------------------------------------------------------- session settlement

    @Test
    fun `a sync that ends once the giver is settled ends with the payload it asked for`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        // Equal ends; only B holds the payloads.
        val entries = savedWithoutPayloads(c, a)
        settle(listOf(b, c))
        assertTrue(entries.all { it in b.heldPayloads() })
        // The grace outlasts the test: only the answer settles A.
        a.askGraceMillis = WAIT_MILLIS * 2
        a.restart()
        // B's answer is held until A, with its ask sent and nothing else to do, was seen not settled.
        val answer = CompletableDeferred<Unit>()
        b.beforeSend = { to -> if (to == a.device) answer.await() }
        var asked = 0
        a.beforeSend = { to -> if (to == b.device) asked += 1 }
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        withTimeout(WAIT_MILLIS) {
            while (asked == 0 || !a.sessions.isIdle(a.accountId, b.device)) delay(POLL_MILLIS)
        }
        assertFalse(a.sessions.isSettled(a.accountId, b.device), "A was settled with its ask open.")
        answer.complete(Unit)
        withTimeout(WAIT_MILLIS) { assertTrue(a.sessions.awaitSettled(a.accountId, b.device)) }
        // The sync of one account lets its link go as soon as A is settled.
        ab.link.cut()
        ab.jobs.forEach { it.cancelAndJoin() }
        assertTrue(entries.all { it in a.heldPayloads() }, "A was settled before the answer to its ask came.")
    }

    @Test
    fun `a peer that never answers an ask lets the session settle after the grace`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val entries = savedWithoutPayloads(c, a, b)
        a.askGraceMillis = GRACE_MILLIS
        a.restart()
        val link = MemoryLink(counter = AtomicLong())
        val peer = HandPeer(link, b.view(a))
        val running = async { a.sessions.run(a.accountId, b.device, link.b) }
        peer.open()
        val reader = with(peer) { read() }
        val started = System.nanoTime()
        withTimeout(WAIT_MILLIS) {
            while (b.device !in a.sessions.running(a.accountId)) delay(POLL_MILLIS)
            // B's machine owes its hand-overs; A's ask is in what it was handed.
            while (peer.handed.none { bundle -> bundle.asks.any { it.entry in entries } }) {
                delay(POLL_MILLIS)
            }
            assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
        }
        val waited = (System.nanoTime() - started) / 1_000_000
        assertTrue(waited >= GRACE_MILLIS / 2, "Settled after $waited ms, within the grace.")
        running.cancelAndJoin()
        reader.cancelAndJoin()
    }

    // -------------------------------------------------------------------- erased payloads

    @Test
    fun `a payload erased before a slice is made never reaches the peer`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val counter = AtomicLong()
        val ab = link(a, b, counter)
        awaitQuiet(counter, ab)
        val before = a.entryIds()
        val plans = a.plansTo(b.device)
        var erased: Set<Id>? = null
        a.beforeSend = { peer ->
            if (peer == b.device && erased == null) {
                val new = a.entryIds() - before
                erased = new
                a.locked { database ->
                    database.transaction {
                        val store = a.store()
                        new.forEach { store.erasePayload(it, a.now) }
                        NativeAccountPass(database, store, a.primitives).run(NativeStored(erased = new), a.now)
                    }
                }
            }
        }
        a.saved(NativeChange.NewItem(noteRow("Erased on its way", notes = "Gone")))
        awaitQuiet(counter, ab)
        val gone = assertNotNull(erased)
        assertTrue(gone.isNotEmpty())
        assertEquals(a.stateNumber(), plans.first().stateNumber)
        assertTrue(gone.none { it in b.heldPayloads() }, "B was given a payload A had erased.")
        ab.jobs.forEach { it.cancelAndJoin() }
    }

    // -------------------------------------------------------------------- session limits

    @Test
    fun `a session that recorded as much of its peer as it may ends, blames nobody, and the next goes on`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        repeat(2) { round -> a.saved(*Array(ITEMS) { NativeChange.NewItem(noteRow("A $round $it")) }) }
        a.idsLimit = SMALL_IDS_LIMIT
        a.restart()
        runBlocking {
            val counter = AtomicLong()
            val ab = link(a, b, counter)
            withTimeout(WAIT_MILLIS) { while (ab.ends[a.name] == null) delay(POLL_MILLIS) }
            assertEquals(NativeSessionEnd.Spent, ab.ends[a.name])
            withTimeout(WAIT_MILLIS) { while (ab.ends[b.name] == null) delay(POLL_MILLIS) }
            assertEquals(NativeSessionEnd.Closed(CloseWhy.PeerBye), ab.ends[b.name])
            ab.jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue(NativeSessionEnd.Spent.wentWell, "A session that recorded all it may is not to blame.")
        // New sessions start from the ends, and go on where the last stopped.
        settle(listOf(a, b))
        assertSynced(a, b)
    }

    @Test
    fun `a statement spared and handed beside a row is one id of the session's limit`() {
        // At the limit the session goes on; one id below it, it ends.
        for (below in 0..1) {
            val (a, b) = besideSpared()
            a.idsLimit = a.idsOfFirstHandOver(b) - below
            a.restart()
            runBlocking {
                val counter = AtomicLong()
                val ab = link(a, b, counter)
                awaitQuiet(counter, ab)
                val expected = if (below == 0) null else NativeSessionEnd.Spent
                assertEquals(expected, ab.ends[a.name], "One id below the limit: $below")
                ab.jobs.forEach { it.cancelAndJoin() }
            }
            a.driver.close()
            b.driver.close()
        }
    }

    /**
     * A, B and C, devices of the host, and a fourth added after C, settled. C writes an item,
     * which A alone takes, and A signs one statement more. A's hand-over to B spares C's
     * `deviceAdd`, which B is proven to hold, and hands it beside C's row. Returns A and B.
     */
    private fun besideSpared(): Pair<SyncDevice, SyncDevice> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        // C's `deviceAdd` lies behind the tip both show, so the list names it.
        addDevice(a)
        settle(listOf(a, b, c))
        c.saved(NativeChange.NewItem(noteRow("From C")))
        handOverByHand(c, a).bundles.forEach { takeByHand(a, c, it) }
        addDevice(a)
        c.driver.close()
        val made = a.offerTo(b.device, b.endsToward(a), emptyList())
        val beside = made.bundles.flatMap { it.entries }.mapNotNull { it.deviceAdd }
        assertTrue(beside.isNotEmpty() && made.ids.spared.any { it in made.ids.statements }, "C's add is not spared.")
        return a to b
    }

    /**
     * The ids a session of [this] device records of its first hand-over to [peer], each once,
     * counted here apart from `give.PeerHas`: what it hands and spares, its rows, the headers by
     * id, the payloads, the stops of its walks, and the records and asks its bundles carry.
     */
    private fun SyncDevice.idsOfFirstHandOver(peer: SyncDevice): Int {
        val ends = peer.endsToward(this)
        val made = offerTo(peer.device, ends, emptyList())
        val ids = made.ids
        val records = made.bundles.sumOf { it.names.size + it.boxes.size + it.asks.size }
        val plan = locked { NativeHanding(primitives).plan(it, accountId, peer.device, ends, emptySet(), PeerHas()) }
        val stops = checkNotNull(plan).plan.walkedFrom.size
        return (ids.statements + ids.spared).toSet().size + ids.entries.size + ids.named.size + ids.payloads.size +
            stops + records
    }

    // -------------------------------------------------------------------- statement asks

    /**
     * A, B and C, devices of the host. C signs Y and B takes it; B signs Z, which names Y. A takes
     * Z alone: it lacks Y, which Z names. Returns A, B and Y.
     */
    private fun lackingOne(): Triple<SyncDevice, SyncDevice, Id> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val y = addDevice(c)
        settle(listOf(b, c))
        val z = addDevice(b)
        val bytes = b.locked { PublicBytes(checkNotNull(b.store().statementBytes(z))) }
        takeByHand(a, b, Bundle(statements = listOf(bytes)))
        val held = a.locked { a.store().statements().statements.keys }
        assertTrue(z in held, "A does not hold Z.")
        assertTrue(y !in held, "A holds Y.")
        c.driver.close()
        return Triple(a, b, y)
    }

    /** The ids of the statements [bundles] carry, read as [device] reads them. */
    private fun statementsIn(
        device: SyncDevice,
        bundles: List<Bundle>,
    ): List<Id> = bundles.flatMap { NativeArrivals(device.primitives).read(it).statements.map { s -> s.id } }

    /**
     * A lacks Y. A peer, by hand, shows A its own ends: their row of the host is A's, so A asks it
     * for nothing, and hands it nothing by its ends. The peer asks A for A's own `deviceAdd` by its
     * id: A hands that statement, and nothing more. Then the peer shows ends whose row of the host
     * differs: A asks it for Y.
     */
    @Test
    fun `a statement is asked for where the peer's row differs, and an ask for one is answered with it alone`() =
        runBlocking {
            val (a, b, y) = lackingOne()
            a.restart()
            val link = MemoryLink(counter = AtomicLong())
            val own = a.view(b).ends
            val peer = HandPeer(link, SessionView(true, own, own.digest(a.primitives)))
            val running = async { a.sessions.run(a.accountId, b.device, link.b) }
            peer.open()
            val reader = with(peer) { read() }
            withTimeout(WAIT_MILLIS) {
                while (!a.sessions.isOpen(a.accountId, b.device)) delay(POLL_MILLIS)
                assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
            }
            assertEquals(emptyList(), peer.handed.flatMap { it.asks }, "A asked a peer that holds what it holds.")
            peer.send(listOf(Bundle(asks = listOf(Ask(AskKind.Statement, a.device)))), emptyList())
            withTimeout(WAIT_MILLIS) { while (a.device !in statementsIn(a, peer.handed)) delay(POLL_MILLIS) }
            assertEquals(listOf(a.device), statementsIn(a, peer.handed))
            // Ends whose row of the host differs: B's, which hold Y.
            peer.show(b.view(a).ends, a.primitives)
            withTimeout(WAIT_MILLIS) {
                while (peer.handed.none { Ask(AskKind.Statement, y) in it.asks }) delay(POLL_MILLIS)
            }
            running.cancelAndJoin()
            reader.cancelAndJoin()
            b.driver.close()
        }

    /**
     * As above, but A's build is below the account's minimum: it still asks the peer for Y, and
     * answers no ask, for a statement neither.
     */
    @Test
    fun `a device below the minimum asks for a statement, and answers none`() = runBlocking {
        val (a, b, y) = lackingOne()
        takeByHand(a, a, Bundle(statements = listOf(a.laterBuildSettings(2uL))))
        assertTrue(a.locked { a.store().isBelowMinimum() })
        a.restart()
        val link = MemoryLink(counter = AtomicLong())
        val theirs = b.view(a).ends
        val peer = HandPeer(link, SessionView(true, theirs, theirs.digest(a.primitives)))
        val running = async { a.sessions.run(a.accountId, b.device, link.b) }
        peer.open()
        val reader = with(peer) { read() }
        withTimeout(WAIT_MILLIS) {
            while (peer.handed.none { Ask(AskKind.Statement, y) in it.asks }) delay(POLL_MILLIS)
        }
        peer.send(listOf(Bundle(asks = listOf(Ask(AskKind.Statement, a.device)))), emptyList())
        withTimeout(WAIT_MILLIS) { assertTrue(a.sessions.awaitSettled(a.accountId, b.device)) }
        assertEquals(emptyList(), statementsIn(a, peer.handed), "A device below the minimum answered.")
        running.cancelAndJoin()
        reader.cancelAndJoin()
        b.driver.close()
    }

    // -------------------------------------------------------------------- statement ask limits

    /**
     * A session of [device] with a peer played by hand as [peer] shows [ends]; [block] once it is
     * settled. Where it is to [end] by itself, it is waited for instead.
     */
    private suspend fun CoroutineScope.handSession(
        device: SyncDevice,
        peer: Id,
        ends: Ends,
        end: Boolean = false,
        block: suspend (HandPeer) -> Unit = {},
    ): NativeSessionEnd {
        val link = MemoryLink(counter = AtomicLong())
        val hand = HandPeer(link, SessionView(true, ends, ends.digest(device.primitives)))
        val running = async { device.sessions.run(device.accountId, peer, link.b) }
        hand.open()
        val reader = with(hand) { read() }
        try {
            withTimeout(WAIT_MILLIS) {
                if (end) {
                    running.join()
                } else {
                    while (!device.sessions.isOpen(device.accountId, peer)) delay(POLL_MILLIS)
                    assertTrue(device.sessions.awaitSettled(device.accountId, peer))
                }
            }
            block(hand)
        } finally {
            if (!running.isCompleted) running.cancelAndJoin()
            reader.cancelAndJoin()
        }
        return if (running.isCancelled) NativeSessionEnd.StreamEnded else running.await()
    }

    /**
     * A guest's device asks the host's for two statements in one bundle; the guest's person has
     * room left today for the first alone. The first goes; the second is not sent, as the guest's
     * share is used up but for a byte.
     */
    @Test
    fun `a live answer goes only where it fits what the asker's person has left today`() = runBlocking {
        val host = shareableHost("H")
        val guest = inviteGuest(host, "G")
        settle(listOf(host, guest))
        val (first, second) = host.locked {
            host.store().statements().statements.keys.filter { it != host.device }.sorted().take(2)
        }
        val size = host.locked { checkNotNull(host.store().statementBytes(first)).size.toLong() }
        host.intakeLimits = IntakeLimits(answers = size + 1)
        host.restart()
        handSession(host, guest.device, host.view(guest).ends) { peer ->
            val asks = listOf(Ask(AskKind.Statement, first), Ask(AskKind.Statement, second))
            peer.send(listOf(Bundle(asks = asks)), emptyList())
            withTimeout(WAIT_MILLIS) { while (first !in statementsIn(host, peer.handed)) delay(POLL_MILLIS) }
            withTimeout(WAIT_MILLIS) { assertTrue(host.sessions.awaitSettled(host.accountId, guest.device)) }
            assertEquals(listOf(first), statementsIn(host, peer.handed), "An answer went past the share.")
        }
        guest.driver.close()
    }

    @Test
    fun `a known statement carried with a row costs no answer bytes when asked for again`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        a.saved(NativeChange.NewItem(noteRow("By A")))
        val peerHas = PeerHas().also { it.addStatement(a.device) }
        val ask = Ask(AskKind.Statement, a.device)
        val made = a.locked { db ->
            db.transactionWithResult {
                val handing = NativeHanding(a.primitives)
                val plan = checkNotNull(handing.plan(db, a.accountId, b.device, Ends.None, emptySet(), peerHas))
                checkNotNull(handing.slice(db, a.accountId, plan, SMALL_SLICE, listOf(ask), peerHas, answersLeft = 1))
            }
        }
        assertTrue(made.ids.entries.isNotEmpty())
        assertTrue(a.device in made.ids.statements)
        assertTrue(ask in made.answered)
        assertEquals(0L, made.answerBytes)
    }

    @Test
    fun `an ask waiting for the lock uses the new day's share for both admission and charge`() = runBlocking<Unit> {
        val host = shareableHost("H")
        val guest = inviteGuest(host, "G")
        try {
            settle(listOf(host, guest))
            val id = host.device
            val size = host.locked { checkNotNull(host.store().statementBytes(id)).size.toLong() }
            handSession(host, guest.device, host.view(guest).ends) { peer ->
                host.useUp(guest.person, IntakeKind.Answers, host.intakeLimits.answers)
                val admittedOn = CompletableDeferred<Long>()
                host.beforeSend = {
                    host.beforeSend = {}
                    host.now += 1.days
                    admittedOn.complete(intakeDay(host.now))
                }
                host.onGiven = { message ->
                    if (message is SessionMessage.BundlePart) {
                        host.onGiven = {}
                        host.now += 1.days
                    }
                }
                peer.send(listOf(Bundle(asks = listOf(Ask(AskKind.Statement, id)))), emptyList())
                withTimeout(WAIT_MILLIS) {
                    admittedOn.await()
                    assertTrue(host.sessions.awaitSettled(host.accountId, guest.device))
                }
                val day = admittedOn.await()
                val used = host.locked { NativeIntakeStore(it, host.accountId).used(day) }
                assertEquals(size, used.used(guest.person, IntakeKind.Answers))
                assertEquals(day + 1, intakeDay(host.now))
                assertEquals(0L, host.intakeOf(guest.person, IntakeKind.Answers))
                withTimeout(WAIT_MILLIS) { while (id !in statementsIn(host, peer.handed)) delay(POLL_MILLIS) }
            }
        } finally {
            guest.driver.close()
        }
    }

    @Test
    fun `a session charges its answer even when the mailbox answered just before its turn`() = runBlocking {
        val host = shareableHost("H")
        val guest = inviteGuest(host, "G")
        try {
            settle(listOf(host, guest))
            val id = host.device
            val size = host.locked { checkNotNull(host.store().statementBytes(id)).size.toLong() }
            val ask = Bundle(asks = listOf(Ask(AskKind.Statement, id)))
            val mail = TestMail()
            NativeLeaveRunner(host, mail).use { runner ->
                handSession(host, guest.device, host.view(guest).ends) { peer ->
                    host.beforeSend = {
                        host.beforeSend = {}
                        mail.put(guest, host, listOf(makeItem(guest, host, ask)))
                        assertEquals(1, runner.fetchRound().taken)
                        assertEquals(size, host.intakeOf(guest.person, IntakeKind.Answers))
                    }
                    peer.send(listOf(ask), emptyList())
                    withTimeout(WAIT_MILLIS) { while (id !in statementsIn(host, peer.handed)) delay(POLL_MILLIS) }
                    assertEquals(2 * size, host.intakeOf(guest.person, IntakeKind.Answers))
                }
            }
            handSession(host, guest.device, host.view(guest).ends) { peer ->
                peer.send(listOf(ask), emptyList())
                withTimeout(WAIT_MILLIS) { while (id !in statementsIn(host, peer.handed)) delay(POLL_MILLIS) }
            }
            assertEquals(3 * size, host.intakeOf(guest.person, IntakeKind.Answers))
        } finally {
            guest.driver.close()
        }
    }

    @Test
    fun `a private device can ask again in another session without a charge`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val own = a.view(b).ends
        handSession(a, b.device, own) { peer ->
            peer.send(listOf(Bundle(asks = listOf(Ask(AskKind.Statement, a.device)))), emptyList())
            withTimeout(WAIT_MILLIS) { while (a.device !in statementsIn(a, peer.handed)) delay(POLL_MILLIS) }
        }
        handSession(a, b.device, own) { peer ->
            val asks = listOf(Ask(AskKind.Statement, a.device), Ask(AskKind.Statement, b.device))
            peer.send(listOf(Bundle(asks = asks)), emptyList())
            withTimeout(WAIT_MILLIS) { while (b.device !in statementsIn(a, peer.handed)) delay(POLL_MILLIS) }
            assertEquals(setOf(a.device, b.device), statementsIn(a, peer.handed).toSet())
            assertEquals(0L, a.intakeOf(b.person, IntakeKind.Answers))
        }
        b.driver.close()
    }

    /**
     * A lacks Y, and more headers than a session keeps asks open, none of which B holds. Its first
     * slice asks for Y and for as many headers as fit beside it, goes, and Y counts as asked. The
     * next session asks first for the headers the first did not.
     */
    @Test
    fun `a repair larger than a session's asks goes a page at a time, the next session from where it stopped`() =
        runBlocking {
            val (a, b, y) = lackingOne()
            // An item of the account's collection names more headers that A lacks than a session keeps asks.
            val missing = a.lackHeaders(ASKS_LIMIT + 1)
            val theirs = b.view(a).ends
            val lacking = a.locked { db ->
                checkNotNull(NativeHanding(a.primitives).plan(db, a.accountId, b.device, theirs, emptySet(), PeerHas()))
                    .plan.lacking
            }
            assertTrue(lacking.size > ASKS_LIMIT, "A does not ask for the headers: ${lacking.size}.")
            a.restart()
            // Y is the last ask of the first slice: its statement asks follow the others.
            val first = askedOf(a, b.device, theirs) { Ask(AskKind.Statement, y) in it }
            val headers = first.filter { it.kind == AskKind.Header }.map { it.entry }
            assertEquals(ASKS_LIMIT - 1, headers.size, "The first page does not fill the room beside Y.")
            val due = a.locked { db ->
                val giverState = a.store().giverState()
                val inbox = waitingStatements(db, a.accountId, Statements(a.primitives))
                val now = a.now.toEpochMilliseconds()
                val prepared = assertNotNull(a.sessions.statementAsks.prepare(a.accountId, giverState, inbox))
                assertFalse(prepared.isDue(b.device, now), "The mailbox would repeat the session's ask.")
                prepared.toward(b.device, now, peerRows = theirs.statements)
            }
            assertEquals(emptyList(), due.asks.due, "The ask the session sent was not recorded.")
            // The next session, of the same run of the app: the headers not asked yet come first.
            val left = missing.toSet() - headers.toSet()
            assertEquals(2, left.size)
            val second = askedOf(a, b.device, theirs) { it.size >= ASKS_LIMIT }
            assertEquals(ASKS_LIMIT, second.size)
            assertTrue(second.map { it.entry }.containsAll(left), "The next session asked the same page again.")
            b.driver.close()
        }

    /**
     * A, B and C: C saves an item, A takes its entries without their payloads, and B takes them
     * whole. A lacks [ASKS_LIMIT] headers too, which nobody holds: its asks for them come before
     * those for the payloads, and fill what a session keeps open.
     * Returns A, B and the entries.
     */
    private fun fullBeforePayloads(): Triple<SyncDevice, SyncDevice, Set<Id>> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val entries = savedWithoutPayloads(c, a)
        settle(listOf(b, c))
        assertTrue(entries.all { it in b.heldPayloads() })
        c.driver.close()
        a.lackHeaders(ASKS_LIMIT)
        // The asks written by hand are not what a rebuild makes.
        a.checkArrivals = false
        return Triple(a, b, entries)
    }

    /**
     * A's first session asks B for the headers, as many as it keeps open, and none of them is
     * answered: it settles, and ends, blaming nobody. The next session, of the same run of the
     * app, asks from after the last header: for the payloads, which B gives.
     */
    @Test
    fun `a settled session with no room for more asks ends, and the next asks for the rest`() = runBlocking {
        val (a, b, entries) = fullBeforePayloads()
        a.askGraceMillis = GRACE_MILLIS
        // Its first page starts at the first ask: the headers.
        a.random = FIRST
        a.restart()
        val counter = AtomicLong()
        val rotating = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        a.beforeRotation = {
            rotating.complete(Unit)
            proceed.await()
        }
        val first = link(a, b, counter)
        withTimeout(WAIT_MILLIS) { rotating.await() }
        // A one-shot sync must keep its lease for the next page.
        assertFalse(a.sessions.isSettled(a.accountId, b.device))
        val settled = async { a.sessions.awaitSettled(a.accountId, b.device) }
        proceed.complete(Unit)
        val end = withTimeoutOrNull(WAIT_MILLIS) {
            while (first.ends[a.name] == null) delay(POLL_MILLIS)
            first.ends[a.name]
        }
        first.jobs.forEach { it.cancelAndJoin() }
        assertEquals(NativeSessionEnd.Spent, end, "The session stayed open with the payloads not asked for.")
        assertFalse(settled.await())
        assertTrue(a.sessions.hasSweep(a.accountId, b.device))
        assertTrue(entries.none { it in a.heldPayloads() })
        val next = link(a, b, counter)
        withTimeout(WAIT_MILLIS) { while (!entries.all { it in a.heldPayloads() }) delay(POLL_MILLIS) }
        next.jobs.forEach { it.cancelAndJoin() }
        b.driver.close()
    }

    @Test
    fun `retiring a peer before rotation keeps its sweep forgotten`() = runBlocking {
        val (a, b) = fullBeforePayloads()
        a.askGraceMillis = GRACE_MILLIS
        a.random = FIRST
        a.restart()
        val rotating = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        a.beforeRotation = {
            rotating.complete(Unit)
            proceed.await()
        }
        val ab = link(a, b, AtomicLong())
        withTimeout(WAIT_MILLIS) {
            rotating.await()
            // The synthetic asks in fullBeforePayloads do not come from a rebuild.
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device, checked = false))
            proceed.complete(Unit)
            while (ab.ends[a.name] == null) delay(POLL_MILLIS)
        }
        ab.jobs.forEach { it.cancelAndJoin() }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), ab.ends[a.name])
        assertFalse(a.sessions.hasSweep(a.accountId, b.device))
        b.driver.close()
    }

    /**
     * As above, but A's app starts again before each session: the first page of asks starts at
     * a random place, so that a session asks for the payloads, and B gives them.
     */
    @Test
    fun `after a restart the first page of asks starts at a random place, so that a later ask goes too`() =
        runBlocking {
            val (a, b, entries) = fullBeforePayloads()
            // Keep the normal grace so B can work through the page before answering.
            a.random = Random(SEED)
            val counter = AtomicLong()
            repeat(RESTARTS) {
                if (entries.all { it in a.heldPayloads() }) return@repeat
                a.restart()
                val ab = link(a, b, counter)
                withTimeoutOrNull(WAIT_MILLIS) {
                    while (ab.ends[a.name] == null && !entries.all { it in a.heldPayloads() }) delay(POLL_MILLIS)
                }
                ab.jobs.forEach { it.cancelAndJoin() }
            }
            assertTrue(entries.all { it in a.heldPayloads() }, "The payloads never arrived across restarts.")
            b.driver.close()
        }

    /**
     * The asks [device] sends a peer played by hand that shows [ends], in their order, in one
     * session, once they are [done]; the session still open then.
     */
    private suspend fun CoroutineScope.askedOf(
        device: SyncDevice,
        peer: Id,
        ends: Ends,
        done: (List<Ask>) -> Boolean,
    ): List<Ask> {
        val link = MemoryLink(counter = AtomicLong())
        val hand = HandPeer(link, SessionView(true, ends, ends.digest(device.primitives)))
        val running = async { device.sessions.run(device.accountId, peer, link.b) }
        hand.open()
        val reader = with(hand) { read() }
        try {
            withTimeout(WAIT_MILLIS) {
                while (!done(hand.handed.flatMap { it.asks })) {
                    if (running.isCompleted) error("The session ended: ${running.await()}")
                    delay(POLL_MILLIS)
                }
            }
            assertTrue(device.sessions.isOpen(device.accountId, peer))
            return hand.handed.flatMap { it.asks }
        } finally {
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }
    }

    /**
     * A lacks Y, and asks B for it. B hands, by hand, bytes that do not read, a statement of another
     * account, and nothing that hashes to Y: A asks nobody for the first two by their ids again,
     * and still asks for Y.
     */
    @Test
    fun `statements a session refuses for good are kept by the hash of their bytes`() = runBlocking {
        val (a, b, y) = lackingOne()
        val other = firstDevice("X")
        val foreign = other.locked { PublicBytes(checkNotNull(other.store().statementBytes(other.device))) }
        val junk = PublicBytes(ByteArray(64) { 0x5a })
        val codec = Statements(a.primitives)
        a.restart()
        handSession(a, b.device, b.view(a).ends) { peer ->
            withTimeout(WAIT_MILLIS) {
                while (peer.handed.none { Ask(AskKind.Statement, y) in it.asks }) delay(POLL_MILLIS)
            }
            peer.send(listOf(Bundle(statements = listOf(junk, foreign))), emptyList())
            val ids = setOf(codec.idOf(junk.toByteArray()), codec.idOf(foreign.toByteArray()))
            withTimeout(WAIT_MILLIS) {
                while (!a.sessions.statementAsks.notAsked(a.accountId).containsAll(ids)) delay(POLL_MILLIS)
            }
            assertTrue(y !in a.sessions.statementAsks.notAsked(a.accountId))
        }
        b.driver.close()
        other.driver.close()
    }

    // -------------------------------------------------------------------- asks that wait for a row

    /**
     * A with one item of many changes, its slices of [SMALL_SLICE] rows, keeping [FEW_ASKS] asks
     * of a peer; and the rows it plans toward a peer that shows no ends, in their order.
     */
    private fun longPlan(): Triple<SyncDevice, SyncDevice, List<Id>> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val item = noteRow("Many changes")
        a.saved(NativeChange.NewItem(item))
        repeat(CHANGES * 3) { a.edited(item.cipherId, "$it") }
        a.sliceRows = SMALL_SLICE
        a.asksLimit = FEW_ASKS
        a.restart()
        return Triple(a, b, a.planned(b, Ends.None, PeerHas()))
    }

    /** Of the payloads [asks] ask for, those [bundles] of [device] carry neither with a row nor alone. */
    private fun notGiven(
        device: SyncDevice,
        bundles: List<Bundle>,
        asks: List<Ask>,
    ): List<Id> {
        val alone = bundles.flatMap { it.payloads }
        val rows = rowsOf(device, bundles)
        return asks.map { it.entry }.filterNot { id ->
            val bytes = device.locked { device.store().payloadBytes(id) }
            id to true in rows || alone.any { bytes != null && it.toByteArray().contentEquals(bytes) }
        }
    }

    /** [peer] sends [asks] in one bundle, and waits until [device]'s session with [from] read it. */
    private suspend fun HandPeer.sendRead(
        device: SyncDevice,
        from: Id,
        asks: List<Ask>,
    ) {
        val frames = send(listOf(Bundle(asks = asks)), asks)
        withTimeout(WAIT_MILLIS) {
            while (checkNotNull(device.sessions.readQueue(device.accountId, from)).first < frames) delay(1)
        }
    }

    /**
     * A session of [a] with a peer played by hand that shows no ends: before the slice of each
     * number of [asks] goes, the peer sends those asks in a bundle, read before the next slice.
     * Returns how the session ended, or null where it settled, and the bundles the peer was handed.
     */
    private suspend fun CoroutineScope.askedBeforeSlices(
        a: SyncDevice,
        b: SyncDevice,
        asks: Map<Int, List<Ask>>,
    ): Pair<NativeSessionEnd?, List<Bundle>> {
        val link = MemoryLink(counter = AtomicLong())
        val peer = HandPeer(link, SessionView(true, Ends.None, Ends.None.digest(b.primitives)))
        var slices = 0
        a.beforeSend = { to ->
            if (to == b.device) {
                slices += 1
                asks[slices]?.let { peer.sendRead(a, b.device, it) }
            }
        }
        val running = async { a.sessions.run(a.accountId, b.device, link.b) }
        peer.open()
        val reader = with(peer) { read() }
        try {
            val last = asks.keys.max()
            withTimeout(WAIT_MILLIS) {
                while (!running.isCompleted && (slices <= last || !a.sessions.isSettled(a.accountId, b.device))) {
                    delay(POLL_MILLIS)
                }
            }
            return (if (running.isCompleted) running.await() else null) to peer.handed.toList()
        } finally {
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }
    }

    /**
     * B asks for the header of a row A planned for its last slice, again before each slice: the
     * ask waits for its row once, however often it comes. A session that keeps three asks goes
     * on, and the row goes once.
     */
    @Test
    fun `an ask for a planned row that comes again and again waits for it once`() = runBlocking {
        val (a, b, rows) = longPlan()
        val ask = Ask(AskKind.Header, rows.last())
        val (end, handed) = askedBeforeSlices(a, b, (1..FEW_ASKS + 1).associateWith { listOf(ask) })
        assertEquals(null, end, "The session ended.")
        assertEquals(1, rowsOf(a, handed).count { it.first == rows.last() })
        b.driver.close()
    }

    /**
     * B asks, before each of three slices, for the header of another row A planned for its last
     * slice: each waits for its row, the three a session keeps. One more ask ends the session:
     * asks that wait for a row count with those that wait to be tried.
     */
    @Test
    fun `asks for distinct planned rows each take a place, and one past the bound ends the session`() = runBlocking {
        val (a, b, rows) = longPlan()
        val asks = rows.takeLast(FEW_ASKS + 1).map { Ask(AskKind.Header, it) }
        val (end, _) = askedBeforeSlices(a, b, asks.withIndex().associate { (n, ask) -> n + 1 to listOf(ask) })
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Limit), end)
        b.driver.close()
    }

    /**
     * A holds the entries of C's new items, not their payloads, and B asks for the payloads of
     * three, which A cannot give: A keeps the asks. A takes the payloads: the kept asks are tried
     * once more and wait for their rows, which a later slice holds. A removes a device: the plan
     * is dropped, and the asks go back among the kept. B asks for three more: the session, which
     * keeps three asks, goes on, and every payload asked for goes.
     */
    @Test
    fun `kept asks that waited for a dropped plan's rows go back among the kept, not the fresh`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val d = pairDevice(a, "D")
        val before = c.entryIds()
        c.saved(*Array(ITEMS) { NativeChange.NewItem(noteRow("Item $it", notes = "Its payload")) })
        val entries = c.entryIds() - before
        withoutPayloads(handOverByHand(c, a).bundles).forEach { takeByHand(a, c, it) }
        a.sliceRows = TINY_SLICE
        a.asksLimit = FEW_ASKS
        a.restart()
        val planned = a.planned(b, Ends.None, PeerHas()).filter { it in entries }
        // Those planned last: a later slice of each plan holds their rows.
        val plans = a.plansTo(b.device)
        val kept = planned.takeLast(FEW_ASKS).map { Ask(AskKind.Payload, it) }
        val fresh = planned.take(FEW_ASKS).map { Ask(AskKind.Payload, it) }
        val link = MemoryLink(counter = AtomicLong())
        val peer = HandPeer(link, SessionView(true, Ends.None, Ends.None.digest(b.primitives)))
        var slices = 0
        a.beforeSend = { to ->
            if (to == b.device) {
                slices += 1
                when (slices) {
                    // The second slice tries them: A cannot give the payloads, and keeps the asks.
                    1 -> peer.sendRead(a, b.device, kept)

                    // A takes the payloads: the kept asks are tried once more, and wait for their rows.
                    3 -> {
                        val asks = entries.map { Ask(AskKind.Payload, it) }
                        handOverByHand(c, a, asks).bundles.forEach { takeByHand(a, c, it) }
                        a.sessions.changed(a.accountId)
                    }

                    // A statement: the plan is dropped. B asks for three more.
                    5 -> {
                        assertIs<NativeHostAnswer.Signed>(a.removeDevice(d.device))
                        peer.sendRead(a, b.device, fresh)
                    }
                }
            }
        }
        val running = async { a.sessions.run(a.accountId, b.device, link.b) }
        peer.open()
        val reader = with(peer) { read() }
        try {
            withTimeout(WAIT_MILLIS) {
                while (!running.isCompleted && (slices <= 5 || !a.sessions.isSettled(a.accountId, b.device))) {
                    delay(POLL_MILLIS)
                }
            }
            if (running.isCompleted) error("The session ended: ${running.await()}")
            assertTrue(plans.map { it.stateNumber }.distinct().size >= 2, "The plan did not change.")
            assertEquals(emptyList(), notGiven(a, peer.handed, kept + fresh), "A payload asked for did not go.")
        } finally {
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }
        b.driver.close()
        c.driver.close()
        d.driver.close()
    }

    /**
     * A holds the entries of C's new items, not their payloads, and keeps three asks it could
     * not answer. B asks for three payloads planned last: A keeps the asks. A takes those
     * payloads: the kept asks are tried once more and wait for their rows. B asks for three more
     * payloads A lacks, before those rows went: A keeps them, and the three that wait go, the
     * oldest. A never keeps more than three, and the rows still go with their payloads.
     */
    @Test
    fun `kept asks that wait for their rows count with the kept, and the oldest go`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val before = c.entryIds()
        c.saved(*Array(ITEMS * 2) { NativeChange.NewItem(noteRow("Item $it", notes = "Its payload")) })
        val entries = c.entryIds() - before
        withoutPayloads(handOverByHand(c, a).bundles).forEach { takeByHand(a, c, it) }
        a.sliceRows = TINY_SLICE
        a.keptLimit = FEW_ASKS
        a.restart()
        val planned = a.planned(b, Ends.None, PeerHas()).filter { it in entries }
        // Planned last: their rows go after the sixth slice.
        val first = planned.takeLast(FEW_ASKS).map { Ask(AskKind.Payload, it) }
        val second = planned.takeLast(2 * FEW_ASKS).take(FEW_ASKS).map { Ask(AskKind.Payload, it) }
        val link = MemoryLink(counter = AtomicLong())
        val peer = HandPeer(link, SessionView(true, Ends.None, Ends.None.digest(b.primitives)))
        var slices = 0
        a.beforeSend = { to ->
            if (to == b.device) {
                slices += 1
                when (slices) {
                    // The second slice tries them: A cannot give the payloads, and keeps the asks.
                    1 -> peer.sendRead(a, b.device, first)

                    // A takes the payloads: the kept asks are tried once more, and wait for their rows.
                    3 -> {
                        handOverByHand(c, a, first).bundles.forEach { takeByHand(a, c, it) }
                        a.sessions.changed(a.accountId)
                    }

                    // The sixth slice tries them: A cannot give the payloads, and keeps the asks.
                    5 -> peer.sendRead(a, b.device, second)
                }
            }
        }
        val running = async { a.sessions.run(a.accountId, b.device, link.b) }
        peer.open()
        val reader = with(peer) { read() }
        try {
            withTimeout(WAIT_MILLIS) {
                while (!running.isCompleted && (slices <= 6 || !a.sessions.isSettled(a.accountId, b.device))) {
                    delay(POLL_MILLIS)
                }
            }
            if (running.isCompleted) error("The session ended: ${running.await()}")
            val most = assertNotNull(a.sessions.mostKept(a.accountId, b.device))
            assertTrue(most <= FEW_ASKS, "A kept $most asks of B at once.")
            assertEquals(emptyList(), notGiven(a, peer.handed, first), "A payload whose row went did not go.")
        } finally {
            running.cancelAndJoin()
            reader.cancelAndJoin()
        }
        b.driver.close()
        c.driver.close()
    }

    private companion object {
        const val WAIT_MILLIS = 60_000L
        const val POLL_MILLIS = 5L
        const val CHANGES = 12
        const val ITEMS = 20
        const val GRACE_MILLIS = 400L
        const val SMALL_IDS_LIMIT = 40
        const val SHORT_GRACE_MILLIS = 50L
        const val SMALL_SLICE = 8
        const val MANY_ASKS = 600

        /** The asks of a peer a session keeps, in the tests of asks that wait for a row. */
        const val FEW_ASKS = 3

        /** A slice of a few rows, so that a plan of C's new items has several. */
        const val TINY_SLICE = 4

        /** The starts of the app a test of the first page of asks tries at most. */
        const val RESTARTS = 3

        /** The seed of the random place a first page of asks starts at. */
        const val SEED = 5

        /** A first page of asks that starts at the first ask. */
        val FIRST = object : Random() {
            override fun nextBits(bitCount: Int): Int = 0
        }
    }
}
