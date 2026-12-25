package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.nativeSnapshot
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

class NativeDeviceStopTest {
    @Test
    fun `the copy keeps the current favourite but excludes the later edit and its time`() = eachVaultRole {
        val item = noteRow("Included")
        peer.saved(NativeChange.NewItem(item, collection.toString()))
        handOver(peer, host)
        val cut = host.hostRemove(RemovalTarget.DeviceCut(peer.device))
        val original = assertNotNull(peer.cipher(item.cipherId)).data_
        peer.now += 1.days
        peer.saved(NativeChange.View(item.cipherId, listOf(NativePartChange.Set("/favorite", "true"))))
        val marked = assertNotNull(peer.cipher(item.cipherId)).data_
        assertTrue(marked.revisionDate > original.revisionDate, role.name)
        peer.now += 1.days
        renameOnPeer(item.cipherId, "Excluded")
        assertTrue(assertNotNull(peer.cipher(item.cipherId)).data_.revisionDate > marked.revisionDate, role.name)
        receive(host, cut)
        val copy = assertNotNull(peer.keptRowOf(collection, item.cipherId), role.name)
        assertEquals(original.name, copy.name, role.name)
        assertTrue(copy.favorite, role.name)
        assertEquals(marked.revisionDate, copy.revisionDate, role.name)
        peer.checkAgainstRebuild()
    }

    @Test
    fun `own removal clears due dates without resolving the live collection again`() = eachVaultRole {
        val notes = List(32) { noteRow("Note $it") }
        peer.saved(*notes.map { NativeChange.NewItem(it, collection.toString()) }.toTypedArray())
        val item = notes.first().cipherId
        renameOnPeer(item, "Second")
        renameOnPeer(item, "Third")
        assertTrue(dueOnPeer() > 0, role.name)
        val stop = stop()
        val reads = driver.rebuildItemReads
        receive(primary, stop)
        assertEquals(reads, driver.rebuildItemReads, role.name)
        assertEquals(0, dueOnPeer(), role.name)
        assertNull(peer.cipher(item))
        assertEquals(notes.size, peer.keptRows(collection).size, role.name)
        assertEquals("Third", peer.keptRowOf(collection, item)?.name, role.name)
        peer.checkAgainstRebuild()
    }

    @Test
    fun `a cancellation after the live rows disappear rolls back the entire stop`() = eachVaultRole {
        val item = noteRow("Before")
        peer.saved(NativeChange.NewItem(item, collection.toString()))
        renameOnPeer(item.cipherId, "After")
        val stop = stop()
        val before = nativeSnapshot(peer.driver, peer.accountId)
        val revision = peer.read(item.cipherId)
        assertFailsWith<CancellationException> {
            receive(primary, stop) {
                if (peer.cipher(item.cipherId) == null) throw CancellationException()
            }
        }
        assertEquals(before, nativeSnapshot(peer.driver, peer.accountId), role.name)
        assertEquals(revision, peer.read(item.cipherId), role.name)
        assertNull(peer.store().statementBytes(stop))
        receive(primary, stop)
        assertEquals("After", peer.keptRowOf(collection, item.cipherId)?.name, role.name)
        peer.checkAgainstRebuild()
    }

    @Test
    fun `a purge earlier in the same arrival is already in force at the stop`() = eachVaultRole {
        val gone = noteRow("Delete")
        val other = noteRow("Keep")
        host.saved(
            NativeChange.NewItem(gone, collection.toString()),
            NativeChange.NewItem(other, collection.toString()),
        )
        handOver(host, peer)
        val purge = assertIs<NativeHostAnswer.Signed>(host.purge(listOf(host.read(gone.cipherId))))
        val removal = if (primary === host) stop() else host.hostRemove(RemovalTarget.DeviceCut(peer.device))
        receive(host, purge.statements.single(), removal)
        assertNull(peer.keptRowOf(collection, gone.cipherId), role.name)
        assertEquals("Keep", peer.keptRowOf(collection, other.cipherId)?.name, role.name)
        peer.checkAgainstRebuild()
    }

    @Test
    fun `a stop with an old row model rebuilds the live facts too`() = eachVaultRole {
        val item = noteRow("Before")
        peer.saved(NativeChange.NewItem(item, collection.toString()))
        val stop = stop()
        peer.locked {
            peer.store().recordRowsModel(-1L)
            peer.driver.execute(null, "UPDATE nativeEntry SET collection = NULL, verdict = NULL", 0)
        }
        receive(primary, stop)
        assertEquals("Before", peer.keptRowOf(collection, item.cipherId)?.name, role.name)
        peer.checkAgainstRebuild()
    }

    @Test
    fun `a stopped device erases purged bytes but can open its kept attachment`() = eachVaultRole {
        val gone = noteRow("Gone")
        peer.saved(NativeChange.NewItem(gone, collection.toString()))
        val bytes = kotlin.random.Random(13).nextBytes(3000)
        val file = peer.addItemWithFiles("Keep", collection, "file.bin" to bytes)
        val entries = peer.entriesOf(collection, gone.cipherId)
        if (role == VaultRole.GUEST) {
            handOver(peer, host)
            val purge = assertIs<NativeHostAnswer.Signed>(host.purge(listOf(host.read(gone.cipherId))))
            receive(host, purge.statements.single())
        } else {
            assertIs<NativeHostAnswer.Signed>(peer.purge(listOf(peer.read(gone.cipherId))))
        }
        receive(primary, stop())
        assertNull(peer.keptRowOf(collection, gone.cipherId))
        assertTrue(entries.isNotEmpty() && peer.payloadsOf(entries).values.all { it.startsWith("erased|") })
        peer.checkAgainstRebuild()
        peer.clockPass(peer.now + 32.days)
        val kept = assertNotNull(peer.keptRowOf(collection, file.cipherId))
        val remote = assertIs<BitwardenCipher.Attachment.Remote>(kept.attachments.single())
        assertNotEquals(file.attachments.single().id, remote.id)
        val blob = assertNotNull(nativeBlobIdOf(remote.url))
        val key = Base64.decode(assertNotNull(remote.keyBase64))
        runBlocking {
            peer.blobs.sweep(peer.accountId)
            peer.blobs.open(peer.accountId, blob, key).buffered().use { assertContentEquals(bytes, it.readByteArray()) }
        }
        assertTrue(peer.discardCopy(collection))
        assertEquals(0, peer.copyCount())
    }
}
