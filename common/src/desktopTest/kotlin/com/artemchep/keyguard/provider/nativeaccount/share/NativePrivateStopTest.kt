package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NativePrivateStopTest {
    @Test
    fun `own cut excludes a later edit while the copy keeps its folder and favourite`() = VaultRole.PRIVATE.withVault {
        // More than a page across two writers. The copy shares B's scan but still needs A's entries.
        val others = List(256) { noteRow("From A $it") }
        primary.saved(*others.map { NativeChange.NewItem(it) }.toTypedArray())
        handOver(primary, peer)
        peer.saved(*Array(256) { NativeChange.NewItem(noteRow("From B $it")) })
        val item = noteRow("Included")
        peer.saved(NativeChange.NewItem(item))
        handOver(peer, primary)
        val cut = primary.hostRemove(RemovalTarget.DeviceCut(peer.device))
        renameOnPeer(item.cipherId, "Offline")
        val folder = BitwardenFolder(
            accountId = "",
            folderId = newCipherId(),
            revisionDate = peer.now,
            service = BitwardenService(),
            name = "Work",
        )
        peer.saved(NativeChange.NewFolder(folder))
        val view = listOf(
            NativePartChange.Set("/folderId", text(folder.folderId)),
            NativePartChange.Set("/favorite", "true"),
        )
        peer.saved(NativeChange.View(item.cipherId, view))
        val pages = driver.rebuildChainPages
        receive(primary, cut)
        assertEquals(3, driver.rebuildChainPages - pages) // A, B and B's private part, once each.
        assertEquals("From A 0", peer.keptRowOf(collection, others.first().cipherId)?.name)
        val copy = assertNotNull(peer.keptRowOf(collection, item.cipherId))
        assertEquals("Included", copy.name)
        assertEquals(folder.folderId, copy.folderId)
        assertTrue(copy.favorite)
        assertEquals(0, dueOnPeer())
        peer.checkAgainstRebuild()
    }
}
