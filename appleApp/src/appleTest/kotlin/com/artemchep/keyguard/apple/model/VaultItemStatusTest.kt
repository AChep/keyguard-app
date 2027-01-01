package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultItemStatusTest {
    @Test
    fun onlyActionableStatusesRegisterATapAndKeepTheirOwnEmphasis() = runTest {
        val invoked = mutableListOf<String>()
        val handlers = mutableMapOf<String, () -> Unit>()
        val rows = listOf(
            VaultViewItem.Status("link.pending", "Loading…"),
            VaultViewItem.Status(
                id = "link.reveal",
                text = "Protected links",
                action = VaultViewItem.Status.Action("Reveal") { invoked += "reveal" },
                shapeState = ShapeState.END,
            ),
            VaultViewItem.Status(
                id = "item.content.link.retry",
                text = "Could not load links",
                error = true,
                action = VaultViewItem.Status.Action("Retry") { invoked += "retry" },
            ),
        )
        val snapshots = buildVaultItemSnapshots(rows, LeContext(), handlers)
        assertEquals(rows.map { it.text }, snapshots.map { it.title })
        assertTrue(snapshots.all { it.kind == VaultItemKind.STATUS })
        val (pending, reveal, retry) = snapshots
        assertNull(pending.clickActionId)
        assertTrue(pending.actions.isEmpty())
        assertNull(reveal.alertSeverity)
        assertEquals(ShapeState.END, reveal.shapeState)
        assertEquals(VaultAlertSeverity.ERROR, retry.alertSeverity)
        assertEquals("Reveal", reveal.actions.single().title)
        assertEquals("Retry", retry.actions.single().title)
        assertEquals(2, handlers.size)
        for (row in listOf(reveal, retry)) {
            val id = assertNotNull(row.clickActionId)
            assertEquals(row.actions.single().id, id)
            handlers.getValue(id).invoke()
        }
        assertEquals(listOf("reveal", "retry"), invoked)
    }
}
