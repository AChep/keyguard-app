package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VaultItemDividerTest {
    @Test
    fun aDividerStartsAnUntitledSection() = runTest {
        val snapshot = buildVaultItemSnapshots(
            items = listOf(
                VaultViewItem.Divider(id = "divider"),
            ),
            leContext = LeContext(),
            actionHandlers = mutableMapOf(),
        ).single()

        assertEquals(VaultItemKind.SECTION, snapshot.kind)
        assertNull(snapshot.title)
    }
}
