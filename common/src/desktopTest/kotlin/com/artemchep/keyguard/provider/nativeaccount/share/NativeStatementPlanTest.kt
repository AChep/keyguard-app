package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.addDevice
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Run the same cost checks before the reference rebuild, which itself reads every item. */
class NativeStatementPlanTest {
    @Test
    fun deviceAdditionPreservesRowsOnThePairingDeviceAndOnArrival() = eachVaultRole {
        val row = noteRow("Existing")
        peer.saved(NativeChange.NewItem(row, collection.toString()))
        handOver(peer, primary)
        val source = peer.read(row.cipherId)
        val destination = primary.read(row.cipherId)
        val reads = driver.fullRebuildReads
        val writes = driver.cipherUpdates + driver.cipherRevisionUpdates
        val added = addDevice(peer)
        assertEquals(reads, driver.fullRebuildReads, role.name)
        assertEquals(writes, driver.cipherUpdates + driver.cipherRevisionUpdates, role.name)
        assertEquals(source, peer.read(row.cipherId), role.name)
        handOver(peer, primary)
        assertTrue(primary.state().isActive(added), role.name)
        assertEquals(destination, primary.read(row.cipherId), role.name)
        peer.checkAgainstRebuild()
        primary.checkAgainstRebuild()
    }

    @Test
    fun addingADeviceAndPurgingTogetherOnlyRevisitsThePurgedItem() = eachVaultRole {
        val gone = noteRow("Gone")
        val kept = noteRow("Kept")
        host.saved(
            NativeChange.NewItem(gone, collection.toString()),
            NativeChange.NewItem(kept, collection.toString()),
        )
        handOver(host, peer)
        val before = peer.read(kept.cipherId)
        val added = addDevice(host)
        val purge = assertIs<NativeHostAnswer.Signed>(host.purge(listOf(host.read(gone.cipherId))))
        val reads = driver.rebuildItemReads
        receive(host, added, purge.statements.single())
        assertEquals(1, driver.rebuildItemReads - reads, role.name)
        assertTrue(peer.state().isActive(added), role.name)
        assertNull(peer.cipher(gone.cipherId), role.name)
        assertEquals(before, peer.read(kept.cipherId), role.name)
        peer.checkAgainstRebuild()
    }

    @Test
    fun ownCutRechecksOnlyTheChangedItemBeforeProjectingTheCopy() = eachVaultRole {
        val first = noteRow("First")
        val other = noteRow("Other")
        peer.saved(
            NativeChange.NewItem(first, collection.toString()),
            NativeChange.NewItem(other, collection.toString()),
        )
        handOver(peer, host)
        val before = host.read(other.cipherId)
        val name = NativePartChange.Set("/name", text("Later"))
        peer.saved(NativeChange.Parts(first.cipherId, listOf(name)))
        val cut = host.hostRemove(RemovalTarget.DeviceCut(peer.device))
        val reads = driver.rebuildItemReads
        receive(host, cut)
        assertEquals(1, driver.rebuildItemReads - reads, role.name)
        assertNull(peer.cipher(first.cipherId), role.name)
        assertEquals("First", peer.keptRowOf(collection, first.cipherId)?.name, role.name)
        assertEquals("Other", peer.keptRowOf(collection, other.cipherId)?.name, role.name)
        assertEquals(before, host.read(other.cipherId), role.name)
        peer.checkAgainstRebuild()
    }

    @Test
    fun heldFilesLimitPayloadChecksToIndexedItems() = eachVaultRole { checkFile(missing = false) }

    @Test
    fun missingFileListingChecksAllEligiblePayloads() = eachVaultRole { checkFile(missing = true) }

    private fun NativeVaultFixture.checkFile(missing: Boolean) {
        val notes = List(24) { noteRow("Note $it") }
        peer.saved(*notes.map { NativeChange.NewItem(it, collection.toString()) }.toTypedArray())
        val file = peer.addItemWithFiles("File", collection, "a.bin" to byteArrayOf(1, 2, 3))
        val remote = assertIs<BitwardenCipher.Attachment.Remote>(file.attachments.single())
        val blob = assertNotNull(nativeBlobIdOf(remote.url))
        if (missing) peer.database.nativeBlobItemQueries.deleteByBlobId(peer.accountId, blob.toByteArray())
        val stop = stop()
        val reads = driver.rebuildItemReads
        val before = driver.payloadOpens
        receive(primary, stop)
        // One winner per item and the shared collection name, plus the checks at freeze.
        val items = notes.size + 1 + if (role == VaultRole.PRIVATE) 0 else 1
        assertEquals(items + if (missing) items else 1, driver.payloadOpens - before, role.name)
        assertEquals(reads, driver.rebuildItemReads, role.name)
        assertEquals(setOf(blob), peer.copiesOf(collection).single().blobs, role.name)
        peer.checkAgainstRebuild()
    }
}
