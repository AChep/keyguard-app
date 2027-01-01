@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.detail

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.screen.assertFocusedHasText
import com.artemchep.keyguard.feature.home.vault.screen.focusSecondRow
import com.artemchep.keyguard.feature.home.vault.screen.forEachVaultListSize
import com.artemchep.keyguard.feature.home.vault.screen.itemField
import com.artemchep.keyguard.feature.home.vault.screen.itemFieldAction
import com.artemchep.keyguard.feature.home.vault.screen.itemFieldTexts
import com.artemchep.keyguard.feature.home.vault.screen.queueRoute
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.press
import com.artemchep.keyguard.feature.send.view.SendViewScreenContent
import com.artemchep.keyguard.feature.send.view.SendViewState
import com.artemchep.keyguard.test.createSend
import com.artemchep.keyguard.ui.LocalComposeWindow
import com.artemchep.keyguard.ui.assertFocusedFullyInView
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.menuOption
import com.artemchep.keyguard.ui.sceneWindow
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SendViewKeyboardSceneTest {
    @Test
    fun aSendRestoresItsFieldAfterTheMenuAndAfterAnotherScreen() = forEachVaultListSize { size ->
        val fields = buildList {
            add(VaultViewItem.Section(id = "header", text = "Shared item"))
            repeat(40) { add(itemField("Field $it")) }
        }
        val route = SendTestRoute(detail(fields))
        focusSecondRow()
        queueRoute(route)
        repeat(2) { frame() }
        assertEquals(itemFieldTexts("Field 0"), scene.focusedTexts(), size)
        press(Key.Enter)
        assertNotNull(scene.menuOption(itemFieldAction("Field 0")), size)
        press(Key.DirectionDown)
        assertFocusedHasText(itemFieldAction("Field 0"), size)
        press(Key.Escape)
        assertEquals(itemFieldTexts("Field 0"), scene.focusedTexts(), size)

        repeat(20) { press(Key.DirectionDown) }
        assertEquals(itemFieldTexts("Field 20"), scene.focusedTexts(), size)
        val entry = router("vault").entries.last()
        val saved = assertNotNull(entry.viewMemory.scrollPosition)
        assertTrue(saved.itemIndex > 0, size)
        queueRoute(screen("send-details"))
        repeat(2) { frame() }
        // A returning producer clears its old rows while it revalidates access.
        route.state = SendViewState()
        press(Key.Escape)
        repeat(2) { frame() }
        assertFalse(hasText("Field 20"), size)
        route.state = detail(fields)
        repeat(4) { frame() }
        assertEquals(itemFieldTexts("Field 20"), scene.focusedTexts(), size)
        scene.assertFocusedFullyInView()
        assertEquals(saved, entry.viewMemory.scrollPosition, size)
    }

    @Test
    fun aPolicyHiddenNoteDoesNotExposeItsContentOrOfferReveal() = forEachVaultListSize { size ->
        val note = VaultViewItem.Note(
            id = "note",
            content = VaultViewItem.Note.Content.Text("Sensitive value"),
            visibility = Visibility(concealed = true, hidden = true),
        )
        queueRoute(SendTestRoute(detail(listOf(note))))
        repeat(3) { frame() }
        assertTrue(hasText("Hidden"), size)
        assertFalse(hasText(note.content.text), size)
        assertFalse(hasText("Reveal a secure note"), size)
    }

    @Test
    fun aMissingOrPendingSendHasNoCopyButton() = forEachVaultListSize { size ->
        val route = SendTestRoute(SendViewState(SendViewState.Content.NotFound))
        queueRoute(route)
        repeat(2) { frame() }
        assertTrue(hasText("Item not found"), size)
        assertFalse(hasText("Copy send"), size)
        route.state = detail(listOf(itemField("Message")))
        repeat(2) { frame() }
        assertFalse(hasText("Copy send"), size)
        route.state = detail(listOf(itemField("Message")), onCopy = {})
        repeat(2) { frame() }
        assertTrue(hasText("Copy send"), size)
    }

    private fun detail(
        fields: List<VaultViewItem>,
        onCopy: (() -> Unit)? = null,
    ) = SendViewState(
        SendViewState.Content.Cipher(
            data = createSend(),
            icon = VaultItemIcon.VectorIcon(Icons.Outlined.Email),
            synced = true,
            onCopy = onCopy,
            onShare = onCopy,
            onEdit = {},
            actions = emptyList(),
            items = fields,
        ),
    )

    private class SendTestRoute(initial: SendViewState) : Route {
        var state by mutableStateOf(initial)

        @Composable
        override fun Content() {
            CompositionLocalProvider(LocalComposeWindow provides sceneWindow) {
                WizardPreview { SendViewScreenContent(state) }
            }
        }
    }
}
