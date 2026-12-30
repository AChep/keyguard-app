package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.common.service.browser.WebAvatar
import com.artemchep.keyguard.common.service.browser.WebReceipt
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebShareSnapshotTest {
    @Test
    fun onlyConfirmedDeliveryHasAReceipt() {
        val view = WebView(WebStage.RECEIVED, receipt = WebReceipt(2, 1, 2048))
        val state = WebShareSnapshot(view, 1)
        val receipt = checkNotNull(state.receipt)
        assertEquals(2, receipt.fields)
        assertEquals(1, receipt.files)
        assertEquals("2.0 KiB", receipt.size)
        assertEquals(10, receipt.closeAfterSeconds)
        assertTrue(state.rows.isEmpty())
        assertNull(state.icon)
        assertNull(WebShareSnapshot(WebView(WebStage.UNCERTAIN), 2).receipt)
    }

    @Test
    fun onlyItemRowsCarryAnIconAndTheSameIconSurvivesScanning() {
        val avatar = WebAvatar(
            VaultItemIcon.CustomImage("image", VaultItemIcon.TextIcon("Pa")),
            ArgbColor(1),
            ArgbColor(2),
            active = true,
            reprompt = true,
        )
        val row = WebRow("Payroll", "Work", avatar = avatar)
        val pick = WebShareSnapshot(WebView(WebStage.PICK, rows = listOf(row)), 1)
        val scan = WebShareSnapshot(WebView(WebStage.SCAN, row.label, item = row, itemFirst = true), 2)
        assertEquals("png:image", pick.rows.single().icon?.key)
        assertEquals(pick.rows.single().icon?.key, scan.icon?.key)
        assertEquals("Pa", scan.icon?.initials)
        assertEquals(2, scan.icon?.accentDarkArgb)
        assertEquals(true, scan.icon?.reprompt)
        val fields = WebShareSnapshot(WebView(WebStage.SELECT, rows = listOf(WebRow("Name", "Payroll"))), 3)
        assertNull(fields.rows.single().icon)
    }

    @Test
    fun wizardCarriesOnlyTheActiveSelectionAndNavigation() {
        val rows = listOf(WebRow("Name", "Payroll"), WebRow("Notes", "••••••"))
        val first = WebShareSnapshot(WebView(WebStage.SELECT, itemFirst = true), 1)
        assertEquals(1, first.step)
        assertEquals(2, first.steps)
        assertFalse(first.connected)
        assertFalse(first.canGoBack)
        val view = WebView(
            WebStage.SELECT,
            "Payroll",
            rows,
            item = WebRow("Payroll", "Work"),
            selected = setOf(1),
            connected = true,
            back = {},
        )
        val edit = WebShareSnapshot(view, 2)
        assertEquals(2, edit.step)
        assertEquals(3, edit.steps)
        assertEquals("Work", edit.account)
        assertEquals(listOf("1"), edit.selected)
        assertTrue(edit.canGoBack)
        assertTrue(edit.connected)
        assertEquals(1, edit.summary(edit.selected).fields)
    }

    @Test
    fun duplicateLabelPreviewsKeepTheOriginalNamesAndSelectionIndices() {
        val prefix = "a".repeat(512)
        val rows = listOf(WebRow(prefix + "one", "first"), WebRow(prefix + "two", "second"))
        val snapshot = WebShareSnapshot(WebView(WebStage.SELECT, rows = rows, selected = setOf(1)), 1)
        assertTrue(snapshot.rows.all { it.labelPreview == "$prefix…" })
        assertEquals(rows.map { it.label }, snapshot.rows.map { it.label })
        assertEquals(listOf("1"), snapshot.selected)
        assertEquals(1, snapshot.summary(snapshot.selected).fields)
    }

    @Test
    fun groupedRowsKeepTheirIndicesAndCountOnlySelectedParts() {
        val view = WebView(
            stage = WebStage.SELECT,
            rows = listOf(
                WebRow("Name", "Payroll"),
                WebRow("Notes", "••••••"),
                WebRow("Notes", "", 1024),
                WebRow("Notes", "", 0),
            ),
        )
        val state = WebShareSnapshot(view, 3)
        assertEquals(3, state.revision)
        assertNull(state.rows.first().sizeLabel)
        assertEquals("••••••", state.rows[1].detail)
        assertFalse(state.summary(emptyList()).canReview)
        val selected = state.summary(listOf(state.rows[2].index, state.rows[1].index))
        assertTrue(selected.canReview)
        assertEquals(1, selected.fields)
        assertEquals(1, selected.files)
        assertEquals(state.rows[2].sizeLabel, selected.size)
        assertEquals(2, state.summary(listOf("2", "3")).files)
    }
}
