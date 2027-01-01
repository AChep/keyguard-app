package com.artemchep.keyguard.apple.model

import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultItemColorizeTest {
    @Test
    fun valuesUseProducerFlagRatherThanTitleOrFont() = runTest {
        val items = listOf(
            VaultViewItem.Value(id = "key", title = "Key", value = "a9!", colorize = true),
            VaultViewItem.Value(id = "ordinary", title = "Password", value = "a9!", monospace = true),
        )
        val snapshots = project(items)
        assertTrue(snapshots[0].colorize)
        assertFalse(snapshots[1].colorize)
        assertEquals(items.map { it.value }, snapshots.map { it.text })
    }

    @Test
    fun regexUriColoringIsForwardedWithoutChangingThePattern() = runTest {
        val pattern = "^https://example\\.com/[0-9]+$"
        val snapshots = project(
            listOf(
                VaultViewItem.Uri(id = "regex", title = AnnotatedString(pattern), icon = {}, colorize = true),
                VaultViewItem.Uri(id = "web", title = AnnotatedString("https://example.com"), icon = {}),
            ),
        )
        assertTrue(snapshots[0].colorize)
        assertEquals(pattern, snapshots[0].title)
        assertFalse(snapshots[1].colorize)
    }

    @Test
    fun colorMetadataDoesNotBypassConcealmentOrPolicy() = runTest {
        val secret = VaultViewItem.Value(
            id = "secret",
            title = "Password",
            value = "synthetic-9!",
            colorize = true,
            visibility = Visibility(concealed = true),
        )
        val locked = secret.copy(id = "locked", visibility = Visibility(concealed = true, hidden = true))
        val reveals = DetailReveals(null)
        val handlers = mutableMapOf<String, () -> Unit>()
        suspend fun snapshot() = buildVaultItemSnapshots(
            items = listOf(secret, locked),
            leContext = LeContext(),
            actionHandlers = handlers,
            reveals = reveals,
        )

        val hidden = snapshot()
        assertTrue(hidden.all { it.colorize && it.concealed })
        assertTrue(hidden.all { it.text == null && !it.isVisible })
        assertEquals("secret:reveal", hidden[0].revealActionId)
        assertTrue(hidden[1].revealLocked)
        assertNull(hidden[1].revealActionId)

        assertEquals(setOf("secret:reveal"), handlers.keys)
        handlers.getValue("secret:reveal").invoke()
        val revealed = snapshot()
        assertEquals(secret.value, revealed[0].text)
        assertTrue(revealed[0].isVisible)
        assertNull(revealed[1].text)
        assertFalse(revealed[1].isVisible)
        handlers.getValue("secret:reveal").invoke()
        assertNull(snapshot()[0].text)
    }

    private suspend fun project(items: List<VaultViewItem>) = buildVaultItemSnapshots(
        items = items,
        leContext = LeContext(),
        actionHandlers = mutableMapOf(),
    )
}
