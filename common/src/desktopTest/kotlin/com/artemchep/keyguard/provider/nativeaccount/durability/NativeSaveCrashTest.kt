package com.artemchep.keyguard.provider.nativeaccount.durability

import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.assertSynced
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import kotlin.test.Test
import kotlin.test.assertEquals

class NativeSaveCrashTest {
    @Test
    fun `death after the first entry cannot leave a partial save`() =
        exercise(CrashPoint.HISTORY_INSERTED, committed = false)

    @Test
    fun `death before the outer commit rolls back both edits`() = exercise(CrashPoint.BEFORE_COMMIT, committed = false)

    @Test
    fun `a committed edit syncs even if the writer dies at notification`() =
        exercise(CrashPoint.AFTER_COMMIT, committed = true)

    @Test
    fun `a successful save survives immediate process death`() = exercise(CrashPoint.AFTER_RETURN, committed = true)

    private fun exercise(
        point: CrashPoint,
        committed: Boolean,
    ) = withCrashProcess {
        val item = noteRow("Before", notes = "Old note")
        val other = noteRow("Unrelated")
        val folder = BitwardenFolder(
            accountId = "",
            folderId = newCipherId(),
            revisionDate = TEST_NOW,
            service = BitwardenService(),
            name = "Original",
        )
        val original = seed {
            it.saved(NativeChange.NewFolder(folder), NativeChange.NewItem(item), NativeChange.NewItem(other))
        }
        withPairedDevice(original) { peer ->
            val before = peer.synced()
            interrupt(point)
            // New handles and a fresh account in the controller process. Keep the peer offline
            // until we know the original data survived without being fetched again.
            open().use { driver ->
                driver.checkIntegrity()
                val recovered = original.reopened(driver)
                val edit = checkNotNull(recovered.cipher(item.cipherId)).data_
                assertEquals(if (committed) "After" else "Before", edit.name)
                assertEquals(if (committed) "New note" else "Old note", edit.notes)
                assertEquals("Unrelated", recovered.cipher(other.cipherId)?.data_?.name)
                val stored = recovered.database.folderQueries.getByFolderId(folder.folderId).executeAsOne()
                assertEquals(if (committed) "Renamed" else "Original", stored.data_.name)
                val after = recovered.synced()
                if (!committed) assertEquals(before, after)
                val extra = if (committed) 2 else 0
                for (table in listOf("entries", "payloads")) {
                    assertEquals(before.getValue(table).size + extra, after.getValue(table).size, table)
                }
                recovered.checkChainTips()
                recovered.checkAgainstRebuild()
            }
            val followUp = noteRow("After recovery")
            open().use { driver ->
                val recovered = original.reopened(driver)
                recovered.checkAgainstRebuild()
                settle(listOf(recovered, peer))
                assertSynced(recovered, peer)
                assertEquals(if (committed) "After" else "Before", peer.cipher(item.cipherId)?.data_?.name)
                recovered.saved(NativeChange.NewItem(followUp))
            }
            open().use { driver ->
                val reopened = original.reopened(driver)
                reopened.checkChainTips()
                assertEquals(followUp.name, reopened.cipher(followUp.cipherId)?.data_?.name)
                handOver(reopened, peer)
                assertSynced(reopened, peer)
            }
        }
    }

    // Only this device writes. Each of the collection and private chains must have exactly
    // one end, and it must be the tip the next local save will extend.
    private fun SyncDevice.checkChainTips() {
        val ends = rows(
            "SELECT hex(e.auth), hex(e.entryId) FROM nativeEntry e WHERE e.accountId = ? " +
                "AND NOT EXISTS (SELECT 1 FROM nativeEntry n WHERE n.accountId = e.accountId AND n.prev = e.entryId) " +
                "ORDER BY 1",
            2,
        )
        assertEquals(2, ends.size)
        assertEquals(ends, rows("SELECT hex(auth), hex(entryId) FROM nativeChainTip WHERE accountId = ? ORDER BY 1", 2))
    }
}
