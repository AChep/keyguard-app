package com.artemchep.keyguard.apple.model

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultItemLabelTest {
    @Test
    fun onlyTheAccountFooterHasAnActionAndLinkedText() = runTest {
        var opened = false
        val handlers = mutableMapOf<String, () -> Unit>()
        val text = buildAnnotatedString {
            append("Saved to ")
            withStyle(SpanStyle()) { append("🔑 Work") }
        }
        val (account, date) = buildVaultItemSnapshots(
            items = listOf(
                VaultViewItem.Label(id = "account", text = text, onClick = { opened = true }),
                VaultViewItem.Label(id = "revision", text = AnnotatedString("Last modified")),
            ),
            leContext = LeContext(),
            actionHandlers = handlers,
        )
        assertEquals(VaultItemKind.LABEL, account.kind)
        assertEquals(text.text, account.text)
        assertEquals(listOf(9, text.length), account.labelLinkRanges)
        handlers.getValue(assertNotNull(account.clickActionId)).invoke()
        assertTrue(opened)
        assertNull(date.clickActionId)
        assertTrue(date.labelLinkRanges.isEmpty())
    }
}
