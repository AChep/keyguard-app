package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionTypes
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.session.IDLE_LIMIT_MILLIS
import com.artemchep.keyguard.provider.nativeaccount.history.encryptedHistoryDriver
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.testNaming
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NativeNetworkTest {
    @Test
    fun `a small change crosses a slow asymmetric link without a clean round`() = networkTest {
        val a = device()
        val b = pair(a)
        val item = noteRow("Before")
        a.saved(NativeChange.NewItem(item))
        assertTrue(exchange(a, b).settled)
        for (profile in NetworkProfile.constrained) {
            a.edit(item.cipherId, profile.name)
            val window = exchange(a, b, profile)
            assertTrue(window.settled, window.toString())
            assertEquals(profile.name, b.cipher(item.cipherId)?.data_?.notes, window.toString())
            assertTrue(window.peakQueued <= profile.bufferFrames)
            assertComplete(a, b)
        }
    }

    @Test
    fun `short visits commit successive slices across encrypted database reopens`() = networkTest {
        val a = device()
        val file = a.blobRoot.resolve("receiver.sqlite").toFile()
        var b = device(pairDevice(a, "B", encryptedHistoryDriver(file)))
        val notes = List(400) { noteRow("Pending $it", notes = "small") }
        a.saved(*notes.map { NativeChange.NewItem(it) }.toTypedArray())
        val remaining = mutableListOf<Long>()
        val windows = mutableListOf<Window>()
        for (i in 1..10) {
            val result = exchange(a, b, NetworkProfile.intermittent, windowMs = 1_800, seed = i)
            windows += result
            a.restart()
            val committed = b.store().headerCount()
            b = reopen(b, file)
            assertEquals(committed, b.store().headerCount(), "visit $i")
            b.checkAgainstRebuild()
            remaining += a.store().headerCount() - b.store().headerCount()
            if (result.settled) break
            offline(15_000)
        }
        val evidence = "missing=$remaining windows=$windows"
        assertTrue(windows.size > 1 && windows.last().settled, evidence)
        assertTrue(remaining.first() in 1L until notes.size.toLong(), evidence)
        assertTrue(remaining.zipWithNext().all { (before, after) -> after < before || before == 0L }, evidence)
        assertEquals(0L, remaining.last(), evidence)
        assertComplete(a, b)
    }

    @Test
    fun `a silent direction is bounded and a later visit can repair an accepted write`() = networkTest {
        val a = device()
        val b = pair(a)
        val note = noteRow("After the outage")
        a.saved(NativeChange.NewItem(note))
        val result = exchange(a, b, windowMs = 360_000, uploadStall = Stall(0))
        assertFalse(result.settled, result.toString())
        assertTrue(NativeSessionEnd.Closed(CloseWhy.Idle) in result.ends, result.toString())
        val bound = IDLE_LIMIT_MILLIS + NativeSessions.TICK_MILLIS + 5_000
        assertTrue(result.durationMs in IDLE_LIMIT_MILLIS..bound, result.toString())
        assertTrue(result.trace.none { it.fromA })
        assertEquals(null, b.cipher(note.cipherId))
        assertTrue(exchange(a, b, NetworkProfile.poor).settled)
        assertNotNull(b.cipher(note.cipherId))
        assertComplete(a, b)
    }

    @Test
    fun `a blocked upload still lets the peer save in the other direction`() = networkTest {
        val a = device()
        val b = pair(a)
        val left = noteRow("Blocked", notes = "b".repeat(120_000))
        val right = noteRow("Delivered")
        a.saved(NativeChange.NewItem(left))
        b.saved(NativeChange.NewItem(right))
        val profile = NetworkProfile.mobile.copy(bufferFrames = 1)
        val result = exchange(a, b, profile, windowMs = 5_000, uploadStall = Stall(3))
        assertEquals("deadline", result.stop, result.toString())
        assertEquals(1, result.peakQueued)
        assertTrue(result.peakWriter > 1)
        assertEquals(right.name, a.cipher(right.cipherId)?.data_?.name)
        assertEquals(null, b.cipher(left.cipherId))
        a.restart()
        b.restart()
        val retry = exchange(a, b, profile)
        assertTrue(retry.settled, retry.toString())
        assertEquals(left.name, b.cipher(left.cipherId)?.data_?.name)
        assertComplete(a, b)
    }

    @Test
    fun `the peer has time to supply its tip before a cold connection sends history back`() = networkTest {
        val a = device()
        val b = pair(a)
        val item = noteRow("Original")
        a.saved(NativeChange.NewItem(item))
        assertTrue(exchange(a, b).settled)
        a.edit(item.cipherId, "Remote edit")
        val checkpoint = NetworkCheckpoint(a, b)
        val fast = NetworkProfile("timed", 1_000_000, 1_000_000, 0)
        for (gap in listOf(200L, 249L, 251L, 500L, 2_000L)) {
            checkpoint.restore()
            // After Hello and Ends. A frame takes one virtual millisecond on this profile.
            val result = exchange(a, b, fast, uploadStall = Stall(2, gap - 1))
            val frames = result.trace.filter { it.fromA }
            val ends = frames.first { it.type == SessionTypes.ENDS }
            val bundle = frames.first { it.type == SessionTypes.BUNDLE }
            assertEquals(gap, bundle.atMs - ends.atMs, result.toString())
            if (gap < 250) assertEquals(0, result.returnedRows, result.toString())
            assertTrue(result.settled, result.toString())
            assertEquals("Remote edit", b.cipher(item.cipherId)?.data_?.notes)
            assertComplete(a, b)
        }
    }

    @Test
    fun `a late payload answer is useful on either side of the two second grace`() = networkTest {
        val a = device()
        val b = pair(a)
        assertTrue(exchange(a, b).settled)
        for (wait in listOf(1_900L, 2_100L, 5_000L, 15_000L)) {
            val note = noteRow("Needs payload $wait")
            a.saved(NativeChange.NewItem(note))
            handOverByHand(a, b).bundles.forEach { bundle ->
                takeByHand(b, a, bundle.copy(entries = bundle.entries.map { it.copy(payload = null) }))
            }
            val result = exchange(a, b, uploadStall = Stall(1, wait))
            assertTrue(
                b.givenMessages.any { (_, message) ->
                    message is SessionMessage.BundlePart && message.bundle.asks.any { it.kind == AskKind.Payload }
                },
                result.toString(),
            )
            assertTrue(result.settled && result.durationMs >= wait, "wait=$wait $result")
            assertEquals(note.name, b.cipher(note.cipherId)?.data_?.name, result.toString())
            assertComplete(a, b)
        }
    }

    @Test
    fun `a new edit on each device during catch-up survives the rest of the old plan`() = networkTest {
        val a = device()
        val b = pair(a)
        val old = noteRow("Original")
        a.saved(NativeChange.NewItem(old))
        assertTrue(exchange(a, b).settled)
        val backlog = List(400) { noteRow("While offline $it") }
        val local = noteRow("Saved during catch-up")
        a.saved(*backlog.map { NativeChange.NewItem(it) }.toTypedArray())
        var pendingAtSave = 0L
        b.onArrival = {
            val count = b.store().headerCount()
            if (pendingAtSave == 0L && count in 2..400) {
                pendingAtSave = a.store().headerCount() - count
                a.edit(old.cipherId, "During catch-up")
                b.saved(NativeChange.NewItem(local))
            }
        }
        val result = exchange(a, b, NetworkProfile.mobile, windowMs = 90_000)
        assertTrue(pendingAtSave in 1L..399L, result.toString())
        assertTrue(result.settled, result.toString())
        assertEquals("During catch-up", b.cipher(old.cipherId)?.data_?.notes)
        assertEquals(local.name, a.cipher(local.cipherId)?.data_?.name)
        assertEquals(403L, b.store().headerCount())
        assertComplete(a, b)
    }

    @Test
    fun `a complete first message of a multipart bundle publishes nothing by itself`() = networkTest {
        val a = device()
        val b = pair(a)
        val notes = List(8) { noteRow("Part $it", notes = "x".repeat(180_000)) }
        // Model a peer sending one legacy multipart bundle, independent of local pacing.
        a.sliceRows = notes.size
        a.restart()
        a.saved(*notes.map { NativeChange.NewItem(it) }.toTypedArray())
        val checkpoint = NetworkCheckpoint(a, b)
        val baseline = exchange(a, b)
        assertTrue(baseline.settled)
        val parts = a.givenMessages.map { it.second }.filterIsInstance<SessionMessage.BundlePart>()
        val first = parts.first()
        assertTrue(first.more && first.bundle.entries.isNotEmpty())
        val frames = FrameWriter().frames(SessionMessages.write(first, testNaming)).size
        val boundary = baseline.trace.withIndex()
            .filter { it.value.fromA && it.value.type == SessionTypes.BUNDLE }[frames - 1].index + 1
        for (cut in listOf(boundary - 1, boundary, boundary + 1, baseline.trace.size - 1)) {
            checkpoint.restore()
            val partial = exchange(a, b, cutAfter = cut)
            assertEquals(baseline.trace.take(cut), partial.trace)
            b.restart()
            assertEquals(0L, b.store().headerCount(), "cut=$cut")
            assertTrue(notes.none { b.cipher(it.cipherId) != null })
            b.checkAgainstRebuild()
            assertTrue(exchange(a, b).settled)
            assertEquals(8L, b.store().headerCount())
            assertComplete(a, b)
        }
    }

    @Test
    fun `every delivered frame boundary can be followed by a cold restart`() = networkTest {
        val a = device()
        val b = pair(a)
        val left = noteRow("Left", notes = "l".repeat(90_000))
        val right = noteRow("Right", notes = "r".repeat(50_000))
        a.saved(NativeChange.NewItem(left))
        b.saved(NativeChange.NewItem(right))
        val checkpoint = NetworkCheckpoint(a, b)
        val baseline = exchange(a, b)
        assertTrue(baseline.settled)
        assertComplete(a, b)
        val expected = a.synced()
        for (direction in listOf(false, true)) {
            val frames = baseline.trace.filter { it.fromA == direction }
            assertTrue(frames.any { it.type == SessionTypes.HELLO })
            assertTrue(frames.any { it.type == SessionTypes.ENDS })
            assertTrue(frames.count { it.type == SessionTypes.BUNDLE } > 1)
        }
        for (cut in 0..baseline.trace.size) {
            checkpoint.restore()
            val result = exchange(a, b, cutAfter = cut)
            assertEquals(baseline.trace.take(cut), result.trace, "cut=$cut")
            assertFalse(result.settled)
            listOf(a, b).forEach {
                it.restart()
                it.checkAgainstRebuild()
            }
            val recovery = exchange(a, b, NetworkProfile.mobile)
            assertTrue(recovery.settled, "cut=$cut $recovery")
            assertComplete(a, b)
            assertTrue(expected == b.synced(), "cut=$cut disagrees with uninterrupted history")
        }
    }
}
