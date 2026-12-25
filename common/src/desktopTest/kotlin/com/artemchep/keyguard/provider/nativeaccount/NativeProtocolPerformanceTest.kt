package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.Wire
import com.artemchep.keyguard.provider.nativeaccount.share.addItemWithFiles
import com.artemchep.keyguard.provider.nativeaccount.share.createCollection
import com.artemchep.keyguard.provider.nativeaccount.share.grant
import com.artemchep.keyguard.provider.nativeaccount.share.heldBlobs
import com.artemchep.keyguard.provider.nativeaccount.share.intakeOf
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.recordedLink
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivalAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeChangedChains
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Ordinary desktop tests. Count database work separately from fixture setup and reference rebuilds. */
class NativeProtocolPerformanceTest {
    @Test
    fun `editing one row in a thousand item vault reads only its own history`() = runBlocking {
        val reads = CountingDriver(openDriver())
        val writer = firstDevice(driver = reads)
        val row = noteRow("Edited")
        writer.commit(listOf(NativeChange.NewItem(row)))
        repeat(8) { batch ->
            writer.commit(List(128) { NativeChange.NewItem(noteRow("Other $batch-$it")) })
        }
        reads.headers = 0
        writer.commit(listOf(edit(row.cipherId, "New")))
        assertTrue(reads.headers < 20, "A single edit read ${reads.headers} headers")
        assertEquals("New", writer.cipher(row.cipherId)?.data_?.notes)
        writer.checkAgainstRebuild()
    }

    @Test
    fun `four peers share a single lookup of the ends for one change`() {
        val reads = CountingDriver(openDriver())
        val writer = firstDevice(driver = reads)
        val peers = List(4) { pairDevice(writer, "Peer $it") }
        writer.saved(*Array(128) { NativeChange.NewItem(noteRow("Item $it")) })
        val handing = NativeHanding(writer.primitives)
        val change = NativeChangedChains(writer.accountId)
        fun ends(
            peer: SyncDevice,
            cache: NativeChangedChains?,
        ) = writer.locked { db ->
            db.transactionWithResult {
                checkNotNull(handing.viewAt(db, writer.accountId, peer.device, writer.now, cache)).view.ends
            }
        }
        val expected = peers.map { ends(it, null) }
        reads.endReads = 0
        assertEquals(expected, peers.map { ends(it, change) })
        assertEquals(1, reads.endReads)
    }

    @Test
    fun `a slice reads small rows together and falls back for a large row`() {
        val reads = CountingDriver(openDriver())
        val writer = firstDevice(driver = reads)
        val reader = pairDevice(writer, "Reader")
        settle(listOf(writer, reader))
        val large = noteRow("Large", notes = "x".repeat(8192))
        val rows = List(32) { noteRow("Item $it") } + large
        writer.saved(*rows.map { NativeChange.NewItem(it) }.toTypedArray())
        reads.payloadOpens = 0
        reads.sealedHeaderReads = 0
        val bundles = handOverByHand(writer, reader).bundles
        assertEquals(1, reads.payloadOpens)
        assertEquals(1, reads.sealedHeaderReads)
        for (bundle in bundles) takeByHand(reader, writer, bundle)
        for (row in rows) assertEquals(row.name, reader.cipher(row.cipherId)?.data_?.name)
        assertEquals(large.notes, reader.cipher(large.cipherId)?.data_?.notes)
    }

    @Test
    fun `receiving a batch of notes reads one collection key per bundle`() {
        val writer = firstDevice()
        val reads = CountingDriver(openDriver())
        val reader = pairDevice(writer, "Reader", reads)
        settle(listOf(writer, reader))
        val rows = List(96) { noteRow("Item $it") }
        writer.saved(*rows.map { NativeChange.NewItem(it) }.toTypedArray())
        val bundles = handOverByHand(writer, reader).bundles
        assertTrue(bundles.size in 1..4)
        val arrivals = NativeArrivals(reader.primitives)
        reads.keyReads = 0
        reads.changedFactWrites = 0
        reads.askDeletes = 0
        for (bundle in bundles) {
            val read = arrivals.read(bundle)
            val answer = reader.lockedTakingRemovals { db, removals ->
                arrivals.takeIn(db, reader.accountId, writer.device, read, emptySet(), reader.now, removals)
            }
            assertEquals(0, assertIs<NativeArrivalAnswer.Taken>(answer).refused)
        }
        assertEquals(bundles.size, reads.keyReads)
        assertEquals(bundles.size, reads.changedFactWrites)
        assertEquals(bundles.size, reads.askDeletes)
        for (row in rows) assertEquals(row.name, reader.cipher(row.cipherId)?.data_?.name)
        reader.checkAgainstRebuild()
    }

    @Test
    fun `automatic intake batches deep history and skips known empty listings across files`() = runBlocking {
        val host = shareableHost()
        val work = host.createCollection("Work")
        val reads = CountingDriver(openDriver())
        val guest = inviteGuest(host, "Guest", reads)
        host.grant(work, guest.person, GrantLevel.View)
        val count = 8
        val files = Array(count) { "$it.bin" to Random(it).nextBytes(256) }
        val item = host.addItemWithFiles("Files", work, *files)
        repeat(250) { host.commit(listOf(edit(item.cipherId, "Edit $it"))) }
        guest.blobsOn = false
        guest.restart()
        settle(listOf(host, guest))
        guest.blobsOn = true
        guest.restart()
        assertEquals(count, guest.blobs.wantedByRule(guest.accountId).size)
        // Keep the fixture's full rebuild out of the SQL counters. Check explicitly after transfer.
        guest.checkArrivals = false
        val paid = guest.intakeOf(host.person, IntakeKind.Entries)
        reads.payloadOpens = 0
        reads.metadataLookups = 0
        reads.keyReads = 0
        val running = recordedLink(host, guest, AtomicLong(), Wire())
        try {
            withTimeout(15_000) {
                while (guest.heldBlobs().size < count) delay(10)
            }
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        // One initial history walk in four batches, then only the listing itself per file.
        assertEquals(0, reads.metadataLookups)
        assertTrue(reads.payloadOpens <= 4 * count + 4, "Payload reads: ${reads.payloadOpens}")
        assertTrue(reads.keyReads <= 4 * count, "Key reads: ${reads.keyReads}")
        assertEquals(host.heldBlobs(), guest.heldBlobs())
        assertEquals(count * nativeBlobStoredSize(256L), guest.intakeOf(host.person, IntakeKind.Entries) - paid)
        assertEquals("Edit 249", guest.cipher(item.cipherId)?.data_?.notes)
        guest.checkAgainstRebuild()
    }

    private fun edit(
        id: String,
        value: String,
    ) = NativeChange.Parts(id, listOf(NativePartChange.Set("/notes", text(value))))

    private suspend fun SyncDevice.commit(changes: List<NativeChange>) {
        val save = NativeAccountSave(manager, testNativeCrypto, clock, sessions)
        assertIs<NativeSaveAnswer.Saved>(save(accountId, NativeSave(changes)).bind())
    }
}
