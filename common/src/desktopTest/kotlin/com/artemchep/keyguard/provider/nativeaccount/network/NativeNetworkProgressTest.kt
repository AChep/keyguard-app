package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionTypes
import com.artemchep.keyguard.provider.nativeaccount.history.encryptedHistoryDriver
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testNaming
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeNetworkProgressTest {
    // Compare encodings in memory only. Transport 1 requires the registration
    // even when the receiver's signer row matches. Never strip named headers.
    @Test
    fun `a named header keeps the writer registration even if the row omits its own copy`() = networkTest {
        val a = device()
        val b = pair(a)
        val first = noteRow("First", notes = "Small")
        a.saved(NativeChange.NewItem(first))
        assertTrue(exchange(a, b).settled)
        val added = a.entryBundle()
        a.saved(NativeChange.NewItem(noteRow("Next")))
        assertTrue(exchange(a, b).settled)
        a.edit(first.cipherId, "Offline edit")
        assertTrue(exchange(a, b).settled)
        val edited = a.entryBundle()
        assertTrue(added.entries.single().named.isEmpty())
        assertTrue(edited.entries.single().named.isNotEmpty())
        assertNotNull(edited.entries.single().deviceAdd)
        assertTrue(framedBytes(added) - framedBytes(added.withoutOwnRegistration()) > 10_000)
        assertEquals(framedBytes(edited), framedBytes(edited.withoutOwnRegistration()))
        assertComplete(a, b)
    }

    private fun SyncDevice.entryBundle(): Bundle = givenMessages
        .mapNotNull { (_, message) -> (message as? SessionMessage.BundlePart)?.bundle }
        .single { it.entries.isNotEmpty() }

    private fun Bundle.withoutOwnRegistration() = copy(entries = listOf(entries.single().copy(deviceAdd = null)))

    private fun framedBytes(bundle: Bundle): Int {
        val part = SessionMessage.BundlePart(bundle, more = false)
        return FrameWriter().frames(SessionMessages.write(part, testNaming)).sumOf { it.size }
    }

    @Test
    fun `a short visit commits the note before the records and reconnect delivers the recovery box`() = networkTest {
        val a = device()
        val b = pair(a)
        val note = noteRow("Visible")
        a.saved(NativeChange.NewItem(note))
        val first = exchange(a, b, NetworkProfile.poor, windowMs = 5_000)
        assertEquals("deadline", first.stop, first.toString())
        assertEquals(note.name, b.cipher(note.cipherId)?.data_?.name, first.toString())
        val bundles = a.givenMessages.mapNotNull { (_, message) -> (message as? SessionMessage.BundlePart)?.bundle }
        assertNotNull(bundles.first().entries.single().deviceAdd)
        assertTrue(bundles.first().names.isEmpty() && bundles.first().boxes.isEmpty())
        assertTrue(bundles[1].names.isNotEmpty() && bundles[1].boxes.isNotEmpty())
        assertNull(b.store().let { it.recoveryBoxBytes(it.person) })
        a.restart()
        b.restart()
        assertTrue(exchange(a, b, NetworkProfile.poor, windowMs = 5_000).settled)
        assertContentEquals(
            assertNotNull(a.store().let { it.nameRecordBytes(it.person) }),
            assertNotNull(b.store().let { it.nameRecordBytes(it.person) }),
        )
        assertContentEquals(
            assertNotNull(a.store().let { it.recoveryBoxBytes(it.person) }),
            assertNotNull(b.store().let { it.recoveryBoxBytes(it.person) }),
        )
        assertComplete(a, b)
    }

    @Test
    fun `a late matching edit cancels the unqueued part of a fallback walk`() = networkTest {
        val a = device()
        val b = pair(a)
        val notes = List(512) { noteRow("Existing $it") }
        a.checkArrivals = false
        b.checkArrivals = false
        for (batch in notes.chunked(128)) a.saved(*batch.map { NativeChange.NewItem(it) }.toTypedArray())
        assertTrue(exchange(a, b).settled)
        val id = notes.first().cipherId
        a.edit(id, "Delayed")
        // A quick opening and then a paused upload. Repair starts while the edit
        // is in flight. The return stream has room for just one unread frame.
        val profile = NetworkProfile("delayed", 128, 1_000_000, 0, bufferFrames = 1)
        val w = exchange(a, b, profile, uploadStall = Stall(2, 1_500))
        assertTrue(w.settled, w.toString())
        assertTrue(w.returnedRows in 1 until notes.size, w.toString())
        assertTrue(w.download < 128 * 1024, w.toString())
        assertEquals("Delayed", b.cipher(id)?.data_?.notes)
        assertComplete(a, b)
    }

    @Test
    fun `an edit forwarded by a third device has the same return budget as a direct edit`() = networkTest {
        val a = device()
        val b = pair(a)
        val c = pair(a, "C")
        assertTrue(exchange(a, b).settled)
        assertTrue(exchange(a, c).settled)
        assertTrue(exchange(a, b).settled)
        val notes = List(128) { noteRow("Old $it") }
        c.saved(*notes.map { NativeChange.NewItem(it) }.toTypedArray())
        assertTrue(exchange(c, a).settled)
        assertTrue(exchange(a, b).settled)
        assertComplete(a, b, c)

        val id = notes.first().cipherId
        c.edit(id, "Forwarded")
        assertTrue(exchange(c, a).settled)
        val checkpoint = NetworkCheckpoint(a, b)
        for (profile in listOf(NetworkProfile.healthy) + NetworkProfile.constrained) {
            checkpoint.restore()
            val w = exchange(a, b, profile, windowMs = 15_000)
            assertTrue(w.settled && w.download <= 32 * 1024, w.toString())
            assertEquals(0, w.returnedRows, w.toString())
            assertEquals("Forwarded", b.cipher(id)?.data_?.notes)
            assertComplete(a, b, c)
        }
    }

    @Test
    fun `a restored writer recovers the last missing row even if it goes silent after Ends`() = networkTest {
        val a = device()
        val b = pair(a)
        a.saved(*Array(32) { NativeChange.NewItem(noteRow("Shared $it")) })
        assertTrue(exchange(a, b).settled)
        val backup = assertNotNull(a.testAccount)
        backup.backUp()
        val lost = noteRow("Last row")
        a.saved(NativeChange.NewItem(lost))
        assertTrue(exchange(a, b).settled)
        backup.restore()
        a.restart()
        assertTrue(exchange(a, b).settled)
        assertComplete(a, b)

        backup.restore()
        a.restart()
        val fork = noteRow("New branch")
        a.saved(NativeChange.NewItem(fork))
        val checkpoint = NetworkCheckpoint(a, b)
        fun recovered() = a.cipher(lost.cipherId)?.data_?.name == lost.name
        val silent = exchange(a, b, windowMs = 5_000, uploadStall = Stall(2), recovered = ::recovered)
        assertEquals("deadline", silent.stop)
        assertTrue(assertNotNull(silent.firstRecoveredMs, silent.toString()) < 5_000)
        assertNull(b.cipher(fork.cipherId))
        a.checkAgainstRebuild()
        for (profile in listOf(NetworkProfile.healthy, NetworkProfile.poor, NetworkProfile.edge)) {
            checkpoint.restore()
            val w = exchange(a, b, profile, windowMs = 45_000, recovered = ::recovered)
            assertTrue(w.settled, w.toString())
            assertNotNull(w.firstRecoveredMs)
            assertNotNull(b.cipher(fork.cipherId))
            assertComplete(a, b)
        }
    }

    @Test
    fun `an interrupted wait cannot acknowledge an outstanding mailbox row`() = networkTest {
        val a = device()
        val b = pair(a)
        val item = noteRow("Old")
        a.saved(NativeChange.NewItem(item))
        assertTrue(exchange(a, b).settled)
        val tip = b.store().chains().single().let { b.store().countingEnds(it).single() }
        val outbox = NativeOutbox(b.database, b.accountId)
        b.database.transaction { outbox.add(a.device, NativeOutboxIds(entries = listOf(tip)), 0L) }
        a.edit(item.cipherId, "Next")
        val w = exchange(a, b, windowMs = 150, uploadStall = Stall(2))
        assertTrue(w.trace.any { it.fromA && it.type == SessionTypes.ENDS })
        assertFalse(w.settled)
        assertTrue(tip in outbox.rows(a.device).entries)
        assertTrue(exchange(a, b).settled)
        assertTrue(outbox.rows(a.device).isEmpty)
        assertComplete(a, b)
    }

    @Test
    fun `small and mixed first batches survive short visits and encrypted reopen`() = networkTest {
        val a = device()
        val file = a.blobRoot.resolve("short.sqlite").toFile()
        var b = device(pairDevice(a, "B", encryptedHistoryDriver(file)))
        val notes = List(240) { noteRow("Entry $it", notes = if (it % 8 == 0) "m".repeat(2_048) else "Small") }
        a.saved(*notes.map { NativeChange.NewItem(it) }.toTypedArray())
        for (seconds in listOf(15, 10, 30)) {
            val start = b.store().headerCount()
            val w = exchange(a, b, NetworkProfile.poor, windowMs = seconds * 1_000L)
            assertEquals("deadline", w.stop, w.toString())
            assertTrue(assertNotNull(w.firstCommitMs, w.toString()) < 10_000)
            val first = w.trace.first { it.fromA && it.type == SessionTypes.BUNDLE }
            assertTrue(first.size <= 28 * 1_024 + 6, first.toString())
            val count = b.store().headerCount()
            b = reopen(b, file)
            assertTrue(count > start && count == b.store().headerCount())
            assertEquals(notes.first().notes, b.cipher(notes.first().cipherId)?.data_?.notes)
            b.checkAgainstRebuild()
            a.restart()
        }
    }

    @Test
    fun `a large note cannot hold up a small note on another chain`() = networkTest {
        val a = device()
        val b = pair(a)
        val c = pair(a, "C")
        assertTrue(exchange(a, b).settled)
        assertTrue(exchange(a, c).settled)
        val large = noteRow("Large", notes = "x".repeat(180_000))
        val small = noteRow("Small")
        a.saved(NativeChange.NewItem(large))
        c.saved(NativeChange.NewItem(small))
        assertTrue(exchange(c, a).settled)
        val w = exchange(a, b, NetworkProfile.poor, windowMs = 15_000)
        assertNull(b.cipher(large.cipherId))
        assertNotNull(b.cipher(small.cipherId), w.toString())
        b.restart()
        b.checkAgainstRebuild()
        assertTrue(exchange(a, b, NetworkProfile.poor, windowMs = 90_000).settled)
        assertComplete(a, b, c)
    }
}
