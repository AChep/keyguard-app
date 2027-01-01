package com.artemchep.keyguard.apple.model

import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultItemRevealTest {
    private val concealed = Visibility(concealed = true)
    private val card = VaultViewItem.Card(
        id = "card",
        elevation = 0.dp,
        data = DSecret.Card(number = "1234567812345678"),
        visibility = concealed,
    )

    @Test
    fun wifiSnapshotWithholdsThePayloadUntilApproval() = runTest {
        var requests = 0
        val row = VaultViewItem.Qr("qr", VaultViewItem.Qr.Content.Concealed { requests++ })
        val handlers = mutableMapOf<String, () -> Unit>()
        val pending = buildVaultItemSnapshots(listOf(row), LeContext(), handlers).single()
        assertEquals(VaultItemKind.QR, pending.kind)
        assertTrue(pending.concealed)
        assertFalse(pending.isVisible)
        assertNull(pending.text)
        handlers.getValue(assertNotNull(pending.revealActionId)).invoke()
        assertEquals(1, requests)

        handlers.clear()
        val approved = row.copy(content = VaultViewItem.Qr.Content.Revealed("WIFI:S:Lab;;"))
        val visible = buildVaultItemSnapshots(listOf(approved), LeContext(), handlers).single()
        assertEquals(pending.id, visible.id)
        assertTrue(visible.isVisible)
        assertEquals("WIFI:S:Lab;;", visible.text)
        assertNull(visible.revealActionId)
        assertTrue(handlers.isEmpty())
    }

    @Test
    fun localMaskingOnlyReceivesValuesAndCardNumbers() = runTest {
        val rows = listOf(
            VaultViewItem.Value(id = "value", title = null, value = "sample", visibility = concealed),
            card,
            VaultViewItem.Note(id = "note", content = VaultViewItem.Note.Content.Text("note"), visibility = concealed),
        )
        val handlers = mutableMapOf<String, () -> Unit>()
        val (value, number, note) = buildVaultItemSnapshots(rows, LeContext(), handlers)
        assertEquals("sample", value.text)
        assertTrue(value.isVisible)
        assertFalse(number.isVisible)
        assertNotNull(number.cardNumberFormatted)
        assertNotNull(number.cardNumberObscured)
        assertNull(note.text)
        assertFalse(note.isVisible)
        assertTrue(handlers.isEmpty())
    }

    @Test
    fun onlyAnAvailableCardNumberCanBeRevealedAndPolicyAlwaysTakesPrecedence() = runTest {
        val reveals = DetailReveals(null)
        val handlers = mutableMapOf<String, () -> Unit>()
        suspend fun snapshot(item: VaultViewItem.Card): VaultItemSnapshot {
            handlers.clear()
            return buildVaultItemSnapshots(listOf(item), LeContext(), handlers, reveals).single()
        }
        val pending = snapshot(card)
        assertTrue(pending.concealed)
        assertFalse(pending.isVisible)
        assertNull(pending.cardNumberFormatted)
        assertNotNull(pending.cardNumberObscured)
        handlers.getValue(assertNotNull(pending.revealActionId)).invoke()
        val revealed = snapshot(card)
        assertTrue(revealed.isVisible)
        assertNotNull(revealed.cardNumberFormatted)

        val locked = snapshot(card.copy(visibility = concealed.copy(hidden = true)))
        assertTrue(locked.revealLocked)
        assertFalse(locked.isVisible)
        assertNull(locked.cardNumberFormatted)
        assertNull(locked.revealActionId)
        assertTrue(handlers.isEmpty())

        val missing = snapshot(card.copy(data = DSecret.Card()))
        assertFalse(missing.concealed)
        assertNull(missing.cardNumberFormatted)
        assertNull(missing.revealActionId)
        assertTrue(handlers.isEmpty())
    }
}
