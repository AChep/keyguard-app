@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.confirmation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatarIcon
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.focused
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.menuOption
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A dialog's choices as rows, each with a menu of its options. */
class ConfirmationMenuItemSceneTest {
    private val chosen = mutableStateMapOf<String, String>()

    private fun item(name: String) = ConfirmationState.Item.EnumItem(
        key = name,
        value = chosen[name] ?: NONE,
        enabled = true,
        title = name,
        items = listOf(NONE, VIEW, EDIT).map { option ->
            ConfirmationState.Item.EnumItem.Item(
                key = option,
                title = option,
                selected = option == (chosen[name] ?: NONE),
                onClick = { chosen[name] = option },
            )
        },
        doc = ConfirmationState.Item.EnumItem.Doc(REMINDER, null).takeIf { chosen[name] == EDIT },
        menu = ConfirmationState.Item.EnumItem.Menu(empty = (chosen[name] ?: NONE) == NONE),
    )

    private fun ImageComposeScene.texts(): List<String> = semanticsOwners
        .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun SemanticsNode.child(text: String): SemanticsNode? = if (
        config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
    ) {
        this
    } else {
        children.firstNotNullOfOrNull { it.child(text) }
    }

    @Test
    fun `a row reads as its name and the chosen option, and the keyboard opens and chooses`() {
        withScene({ ConfirmationForm(listOf(item("Ann"), item("Ben")), onConfirm = null) }) {
            // One row for each person: only the option that is chosen shows.
            assertEquals(listOf("Ann", NONE, "Ben", NONE), texts())
            press(Key.Tab)
            assertEquals(listOf("Ann", NONE), focusedTexts())
            assertEquals(Role.DropdownList, focused()[SemanticsProperties.Role])
            press(Key.Enter)
            advanceTimeBy(400)
            assertNotNull(menuOption(EDIT))
            clickMenuOption(EDIT)
            advanceTimeBy(400)
            assertEquals(mapOf("Ann" to EDIT), chosen.toMap())
            assertNull(menuOption(VIEW))
            // What the choice means shows with it.
            assertEquals(listOf("Ann", REMINDER, EDIT, "Ben", NONE), texts())

            press(Key.Tab)
            assertEquals(listOf("Ben", NONE), focusedTexts())
            press(Key.Spacebar)
            advanceTimeBy(400)
            assertNotNull(menuOption(VIEW))
        }
    }

    @Test
    fun `twenty rows leave the dialog's buttons in reach`() {
        val people = (1..20).map { "Person $it" }
        var confirmed by mutableStateOf(0)
        withScene({
            ConfirmationDialog(
                args = ConfirmationRoute.Args(
                    title = "New collection",
                    items = listOf(ConfirmationRoute.Args.Item.EnumItem(key = "x", items = emptyList())),
                    lazyItems = true,
                    confirmLabel = "Continue",
                ),
                state = ConfirmationState(
                    sideEffects = ConfirmationState.SideEffects(),
                    items = Loadable.Ok(people.map { item(it) }),
                    onDeny = {},
                    onConfirm = { confirmed++ },
                ),
            )
        }) {
            val button = nodeWithText("Continue")
            assertTrue(button.boundsInRoot.bottom <= 700f, button.boundsInRoot.toString())
            assertTrue(button.boundsInRoot.height > 0f, button.boundsInRoot.toString())
            clickText("Continue")
            assertEquals(1, confirmed)
        }
    }

    @Composable
    private fun Narrow(
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
            Box(Modifier.size(320.dp, 400.dp)) { content() }
        }
    }

    @Test
    fun `a short name and access level fit beside an avatar on a phone`() {
        val ann = item("Ann").copy(leading = { NativePersonAvatarIcon("A", "ann", active = true) })
        withScene({
            Box(Modifier.size(328.dp, 400.dp)) {
                ConfirmationForm(listOf(ann), onConfirm = null)
            }
        }) {
            val name = textNode("Ann")
            val option = textNode(NONE)
            assertWhole(name)
            assertWhole(option)
            assertTrue(option.boundsInRoot.left >= name.boundsInRoot.right)
        }
    }

    @Test
    fun `a long option leaves room for the name and the dropdown arrow`() {
        val option = "Can view and change the items in this collection"
        val person = item("Jordan")
        val choice = person.items.first().copy(title = option)
        withScene({
            Narrow(1f) {
                ConfirmationForm(listOf(person.copy(items = listOf(choice))), onConfirm = null)
            }
        }) {
            val name = textNode("Jordan")
            val level = textNode(option)
            assertTrue(name.boundsInRoot.width > 0f)
            assertWhole(name)
            assertWhole(level)
            assertTrue(level.boundsInRoot.top >= name.boundsInRoot.bottom)
            assertTrue(level.boundsInRoot.right + 20f <= 320f)
        }
    }

    @Test
    fun `a large font puts the option under the name`() {
        listOf(1f to false, 1.6f to true).forEach { (fontScale, below) ->
            withScene({
                Narrow(fontScale) { ConfirmationForm(listOf(item("Ann")), onConfirm = null) }
            }) {
                val root = semanticsOwners.first().unmergedRootSemanticsNode
                val name = assertNotNull(root.child("Ann")).boundsInRoot
                val option = assertNotNull(root.child(NONE)).boundsInRoot
                assertEquals(below, option.top >= name.bottom, "$fontScale: $name, $option")
            }
        }
    }

    private companion object {
        const val NONE = "No access"
        const val VIEW = "Can view"
        const val EDIT = "Can edit"
        const val REMINDER = "Revoking edit access later will leave view access in place."
    }
}
