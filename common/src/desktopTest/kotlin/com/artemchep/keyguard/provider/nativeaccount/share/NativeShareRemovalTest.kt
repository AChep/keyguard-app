package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.link.FAST_LINK_TIMINGS
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.offerTo
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Removals that arrive between people: a `revoke` taken while frames wait for a
 * session's writer, by the host's device or by a reader's; what the revoked person's devices take
 * and write after; the cut-off; a `personRemove`, a `deviceCut` and a `collectionDelete`; and a
 * device that was offline, which hears of a removal before the entries behind it.
 */
@Suppress("TooManyFunctions") // One test for each removal, and what they share.
class NativeShareRemovalTest {
    @Test
    fun `a revoke taken by the host's device while frames wait for Ann's stream stops them, and no Family follows`() =
        assertRevokeWhileWriteHeld(nonCancellable = false)

    @Test
    fun `a revoke returns only once a write to Ann's stream that takes no cancellation is over, and nothing after`() =
        assertRevokeWhileWriteHeld(nonCancellable = true)

    /**
     * The host's device revokes Ann's grant through the app's command while its session with
     * Ann's device has a save's frames waiting, the first held in the stream's write. A write held
     * where a cancellation reaches it gives the stream nothing; one held where it does not
     * ([nonCancellable]) keeps the revoke from returning until it is let go, and its one frame
     * goes. After the revoke returned, the stream takes nothing more.
     */
    private fun assertRevokeWhileWriteHeld(nonCancellable: Boolean) = realTime {
        val cast = cast()
        settleRecorded(cast.devices)
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a, nonCancellable)
        val running = startedLink(cast.h1, cast.a1, link, held)
        try {
            awaitQuiet(counter, running)
            held.hold()
            val row = noteRow("Held for Ann")
            cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val before = link.a.written.get()
            val revoke = async(Dispatchers.Default) {
                cast.h1.hostRemoveNow(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
            }
            if (nonCancellable) {
                // The revoke's transaction is over, and it does not return while the write is held.
                withTimeout(WAIT_MILLIS) {
                    while (cast.h1.sessions.isOpen(cast.h1.accountId, cast.a1.device)) delay(POLL_MILLIS)
                }
                cast.h1.manager.mutate("after the revoke") { }.bind()
                val early = withTimeoutOrNull(HELD_MILLIS) { revoke.await() }
                assertNull(early, "The revoke returned while a write was held.")
                held.release()
            }
            withTimeout(WAIT_MILLIS) { revoke.await() }
            // Only a frame past its last point of suspension went.
            val atReturn = link.a.written.get()
            assertEquals(if (nonCancellable) before + 1 else before, atReturn)
            held.release()
            awaitQuiet(counter)
            assertEquals(atReturn, link.a.written.get(), "H1 wrote to Ann's stream after the revoke returned.")
            assertEquals(0, held.held.value)
            withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
            assertEquals(NativeSessionEnd.Restated, running.ends[cast.h1.name])
            if (!nonCancellable) assertNull(cast.a1.cipher(row.cipherId))
        } finally {
            held.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertNothingOfFamilyAfterRevoke(cast)
    }

    @Test
    fun `a revoke taken by Ben's device while it hands Ann's something stops what waits`() = realTime {
        val cast = cast()
        settleRecorded(cast.devices)
        // An entry of Family that Ben's device holds and Ann's lacks.
        val row = noteRow("Through Ben")
        cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        handOver(cast.h1, cast.b1)
        assertNotNull(cast.b1.cipher(row.cipherId))
        val revoke = cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a)
        held.hold()
        val running = startedLink(cast.b1, cast.a1, link, held)
        try {
            // Ben's device hands Ann's the entry: its frames wait for the stream.
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val before = link.a.written.get()
            // Ben's device takes the revoke from the host's, through the arrival path.
            val bundles = handOverByHand(cast.h1, cast.b1).bundles
            val taking = async(Dispatchers.Default) { bundles.forEach { takeByHand(cast.b1, cast.h1, it) } }
            withTimeout(WAIT_MILLIS) { taking.await() }
            assertTrue(revoke in cast.b1.locked { cast.b1.store().statements().statements.keys })
            val atReturn = link.a.written.get()
            assertEquals(before, atReturn)
            held.release()
            awaitQuiet(counter)
            assertEquals(atReturn, link.a.written.get(), "Ben's device wrote to Ann's stream after it took the revoke.")
            assertNull(cast.a1.cipher(row.cipherId))
            withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
            // Ben and Ann share no collection now: Ben's device keeps no room with Ann's, which is
            // still active. Not a removal; what waited went nowhere all the same.
            assertEquals(NativeSessionEnd.NotKept, running.ends[cast.b1.name])
        } finally {
            held.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertNothingOfFamilyAfterRevoke(cast)
    }

    @Test
    fun `after a revoke the host writes under a new key Ann's devices do not hold, and her save is refused`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val before = cast.a1.familyHeld(cast)
        cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        cast.h1.hostRekey()
        settleRecorded(cast.devices)
        val row = noteRow("Under the new key")
        val saved = cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        settleRecorded(cast.devices)
        val gens = cast.h1.gensOf(saved.entries)
        assertTrue(gens.isNotEmpty())
        val newKeys = cast.b1.keyIds()
        assertTrue(newKeys.containsAll(gens), "Ben's device does not hold the key the host writes under.")
        listOf(cast.a1, cast.a2).forEach { device ->
            assertTrue(gens.none { it in device.keyIds() }, "$device holds the new key.")
            assertNull(device.cipher(row.cipherId))
        }
        assertNotNull(cast.b1.cipher(row.cipherId))
        // Ann's device takes and writes nothing more of Family, and erases nothing of it.
        val refused = cast.a1.save(NativeChange.NewItem(noteRow("Mine still?"), cast.family.toString()))
        assertIs<NativeSaveAnswer.Refused>(refused)
        // Offered all of Family as Ben's device would be, as if it held none of it.
        val offered = cast.h1.offerTo(cast.b1.device, Ends.None)
        assertTrue(offered.bundles.any { it.entries.isNotEmpty() })
        offered.bundles.forEach { takeByHand(cast.a1, cast.h1, it) }
        assertEquals(before, cast.a1.familyHeld(cast), "Ann's device took or erased something of Family.")
    }

    @Test
    fun `an entry Ann wrote outside the cut-off is void wherever the revoke is held, and one inside counts`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val inside = cast.a1.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.h1, cast.a1))
        // Written while the host's device does not hear of it.
        val outside = cast.a1.saved(NativeChange.NewItem(noteRow("Outside"), cast.family.toString())).entries
        // Ben's device takes it before it holds the revoke.
        settleRecorded(listOf(cast.a1, cast.b1))
        assertTrue(cast.b1.holdsAll(outside))
        cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        settleRecorded(cast.devices)
        cast.devices.filter { it.person != cast.cy }.forEach { device ->
            // Ann's other device was not there before the revoke, and is handed nothing of Family
            // after it: it holds the entry inside only where
            // a device handed it before that device took the revoke. A kept copy is each device's own.
            val counts = device.verdictsOf(inside)
            val lacks = device === cast.a2 && counts.isEmpty()
            assertTrue(counts == setOf("Counts") || lacks, "$device: the entry inside is $counts.")
            val held = device.verdictsOf(outside)
            assertTrue(held.isEmpty() || held == setOf("Void"), "$device: the entry outside is $held.")
        }
        assertEquals(setOf("Void"), cast.b1.verdictsOf(outside))
        assertEquals(setOf("Void"), cast.a1.verdictsOf(outside))
    }

    @Test
    fun `Ann's other device keeps an entry of Family it took before the revoke`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val inside = cast.a1.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.h1, cast.a1))
        settleRecorded(listOf(cast.a1, cast.a2))
        cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        settleRecorded(cast.devices)
        assertEquals(setOf("Counts"), cast.a2.verdictsOf(inside))
    }

    @Test
    fun `Ann's other device is handed nothing of Family once her devices hold the revoke`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val inside = cast.a1.saved(NativeChange.NewItem(noteRow("Inside"), cast.family.toString())).entries
        settleRecorded(listOf(cast.h1, cast.a1))
        cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        // Every device that holds the entry takes the revoke before Ann's other device is met.
        settleRecorded(listOf(cast.h1, cast.h2, cast.a1, cast.b1))
        settleRecorded(cast.devices)
        assertEquals(setOf("Counts"), cast.a1.verdictsOf(inside))
        assertTrue(cast.a2.verdictsOf(inside).isEmpty(), "Ann's other device was handed an entry of Family.")
    }

    @Test
    fun `a personRemove of Cy closes the sessions with Cy's device at once, and it is left its removal alone`() =
        realTime {
            val mail = TestMail()
            val cast = cast()
            settleRecorded(cast.devices)
            val counter = AtomicLong()
            val h1c1 = link(cast.h1, cast.c1, counter)
            val h2c1 = link(cast.h2, cast.c1, counter)
            val removal: Id
            try {
                awaitQuiet(counter, h1c1, h2c1)
                removal = cast.h1.hostRemoveNow(RemovalTarget.PersonRemove(cast.cy))
                assertFalse(cast.h1.sessions.isOpen(cast.h1.accountId, cast.c1.device))
                assertTrue(cast.h2.sessions.isOpen(cast.h2.accountId, cast.c1.device))
                val bundles = handOverByHand(cast.h1, cast.h2).bundles
                async(Dispatchers.Default) { bundles.forEach { takeByHand(cast.h2, cast.h1, it) } }.await()
                assertFalse(cast.h2.sessions.isOpen(cast.h2.accountId, cast.c1.device))
                withTimeout(WAIT_MILLIS) { (h1c1.jobs + h2c1.jobs).forEach { it.join() } }
                assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), h1c1.ends[cast.h1.name])
                assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), h2c1.ends[cast.h2.name])
            } finally {
                (h1c1.jobs + h2c1.jobs).forEach { it.cancelAndJoin() }
            }
            // Cy's device is not online: the host's device leaves it its removal, and nothing else.
            LinkedVault(cast.h1, mail.relay, timings = QUICK).use { vault ->
                vault.hold()
                eventually { mail.slot(cast.h1, cast.c1).isNotEmpty() && cast.h1.outbox(cast.c1.device).isEmpty() }
                val left = mail.opened(cast.h1, cast.c1)
                left.forEach { bundle ->
                    assertTrue(bundle.entries.isEmpty() && bundle.payloads.isEmpty() && bundle.names.isEmpty())
                    assertTrue(bundle.ends.isEmpty)
                    val ids = bundle.statements.mapTo(HashSet()) { statementId(cast.h1, it.toByteArray()) }
                    assertEquals(setOf(removal), ids)
                }
            }
        }

    @Test
    fun `a deviceCut of Ann's second device closes its sessions, and it is handed nothing more`() = realTime {
        val cast = cast()
        settleRecorded(cast.devices)
        val counter = AtomicLong()
        val running = link(cast.h1, cast.a2, counter)
        try {
            awaitQuiet(counter, running)
            cast.h1.hostRemoveNow(RemovalTarget.DeviceCut(cast.a2.device))
            assertFalse(cast.h1.sessions.isOpen(cast.h1.accountId, cast.a2.device))
            withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
            assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), running.ends[cast.h1.name])
        } finally {
            running.jobs.forEach { it.cancelAndJoin() }
        }
        val row = noteRow("After the cut")
        cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        val wire = Wire()
        val ends = settleRecorded(cast.devices, wire)
        assertNull(cast.a2.cipher(row.cipherId))
        assertNotNull(cast.a1.cipher(row.cipherId))
        wire.assertNothingOf(cast.h1.factsOf(cast.family), listOf(cast.a2))
        // No session with it runs: it ends at its open, as removed once the side holds the cut (Cy's
        // device, which never kept a room with it, as not kept before), and as removed on all in the end.
        val removed = NativeSessionEnd.Closed(CloseWhy.Removed)
        val withA2 = ends.flatMap { it.entries }.filter { (key, _) -> key.endsWith(">A2") }
        assertTrue(withA2.all { (_, end) -> end == removed || end == NativeSessionEnd.NotKept }, "$withA2")
        assertTrue(ends.last().filterKeys { it.endsWith(">A2") }.values.all { it == removed }, "${ends.last()}")
    }

    @Test
    fun `a collectionDelete of Work leaves Cy's device active, and hands it nothing more of Work`() {
        val cast = cast()
        settleRecorded(cast.devices)
        cast.c1.saved(NativeChange.NewItem(noteRow("Cy's work"), cast.work.toString()))
        settleRecorded(cast.devices)
        cast.h1.hostDelete(cast.work)
        val wire = Wire()
        val ends = settleRecorded(cast.devices, wire)
        assertTrue(cast.c1.device in cast.h1.state().devices.filterValues { it.active }.keys)
        assertTrue(cast.work !in cast.c1.state().collections)
        val removed = ends.flatMap { it.entries }.filter { (key, end) ->
            "C1" in key && end == NativeSessionEnd.Closed(CloseWhy.Removed)
        }
        assertEquals(emptyList(), removed)
        wire.assertNothingOf(cast.h1.factsOf(cast.work), listOf(cast.c1))
    }

    @Test
    fun `a device that was offline hears of a removal before it takes the entries behind it`() {
        val cast = cast()
        settleRecorded(cast.devices)
        // Ben's device is away while the host revokes Ann's grant and writes under the new key.
        val revoke = cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        cast.h1.hostRekey()
        val saved = cast.h1.saved(NativeChange.NewItem(noteRow("Behind the revoke"), cast.family.toString()))
        val wire = Wire()
        settleRecorded(listOf(cast.h1, cast.b1), wire)
        val toBen = wire.toward(listOf(cast.b1)).filter { it.from == cast.h1 }.map { it.message }
        val revokeAt = toBen.indexOfFirst { message ->
            message is SessionMessage.BundlePart &&
                message.bundle.statements.any { statementId(cast.h1, it.toByteArray()) == revoke }
        }
        val entryAt = toBen.indexOfFirst { message ->
            message is SessionMessage.BundlePart &&
                message.bundle.entries.any {
                    saved.entries.any { id ->
                        it.header.toByteArray().let { bytes ->
                            com.artemchep.keyguard.feature.nativeaccount.codec.Entries(cast.h1.primitives).read(bytes)
                                .let { read -> (read as Read.Ok).value.id == id }
                        }
                    }
                }
        }
        assertTrue(revokeAt >= 0 && entryAt >= 0, "revoke at $revokeAt, entry at $entryAt")
        assertTrue(revokeAt <= entryAt, "The entry went before the revoke: $revokeAt, $entryAt.")
        assertTrue(cast.b1.holdsAll(saved.entries))
    }

    // ------------------------------------------------------------------------ support

    /**
     * Once the revoke of Ann's grant is held by everyone but Ann's devices, every later session
     * gives Ann's devices nothing of Family, from a device that holds it.
     */
    private fun assertNothingOfFamilyAfterRevoke(cast: Cast) {
        listOf(cast.h2, cast.b1, cast.c1).forEach { handOver(cast.h1, it) }
        val wire = Wire()
        settleRecorded(cast.devices, wire)
        val family = cast.h1.factsOf(cast.family)
        val fromOthers = Wire().also { only ->
            only.given += wire.given.filter { it.from != cast.a1 && it.from != cast.a2 }
        }
        fromOthers.assertNothingOf(family, listOf(cast.a1, cast.a2))
    }

    private fun CoroutineScope.startedLink(
        a: SyncDevice,
        b: SyncDevice,
        link: MemoryLink,
        aEnd: HeldWriteStream,
    ): RunningLink {
        val running = RunningLink(a, b, link)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, aEnd) }
        running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        return running
    }

    private fun statementId(
        device: SyncDevice,
        bytes: ByteArray,
    ): Id = assertIs<Read.Ok<StatementObject>>(Statements(device.primitives).read(bytes)).value.id

    private companion object {
        val QUICK = FAST_LINK_TIMINGS.copy(leaveGraceMs = 200L)
        const val WAIT_MILLIS = 30_000L
        const val HELD_MILLIS = 500L
        const val POLL_MILLIS = 5L
    }
}

/** TEST ONLY: the ids of the headers and held payloads of Family on [this] device. */
internal fun SyncDevice.familyHeld(cast: Cast): Pair<Set<String>, Set<String>> {
    val auths = cast.h1.factsOf(cast.family).auths
    val entries = entriesOf(auths)
    val payloads = rows(
        "SELECT hex(p.entryId) FROM nativePayload p JOIN nativeEntry e " +
            "ON e.accountId = p.accountId AND e.entryId = p.entryId " +
            "WHERE p.accountId = ? AND p.bytes IS NOT NULL AND e.auth IN (${auths.joinToString { "x'$it'" }})",
        1,
    ).toSet()
    return entries to payloads
}

/** TEST ONLY: the `gen` of each of [entries] [this] device holds. */
internal fun SyncDevice.gensOf(entries: Collection<Id>): Set<String> = rows(
    "SELECT hex(gen) FROM nativeEntry WHERE accountId = ? AND entryId IN (${entries.joinToString { "x'$it'" }})",
    1,
).toSet()

/** TEST ONLY: the ids of the keys [this] device stores. */
internal fun SyncDevice.keyIds(): Set<String> = rows("SELECT hex(keyId) FROM nativeKey WHERE accountId = ?", 1).toSet()

/** TEST ONLY: [this] device holds the header of each of [entries]. */
internal fun SyncDevice.holdsAll(entries: Collection<Id>): Boolean = rows(
    "SELECT count(*) FROM nativeEntry WHERE accountId = ? AND entryId IN (${entries.joinToString { "x'$it'" }})",
    1,
).single().toInt() == entries.size

/** TEST ONLY: the verdicts of those of [entries] [this] device holds. */
internal fun SyncDevice.verdictsOf(entries: Collection<Id>): Set<String> = rows(
    "SELECT verdict FROM nativeEntry WHERE accountId = ? AND entryId IN (${entries.joinToString { "x'$it'" }})",
    1,
).toSet()
