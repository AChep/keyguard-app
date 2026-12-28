@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.mouseClick
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a screen reader, the mouse and the keyboard get from the rows with a control. */
class ToggleItemSceneTest {
    @Test
    fun `a row reports its role and its state`() = kinds.forEach { kind ->
        var on by mutableStateOf(false)
        withScene({ kind.Row(on) { on = it } }) {
            assertEquals(kind.off, stateOf(TITLE))
            on = true
            draw()
            assertEquals(kind.on, stateOf(TITLE))
        }
    }

    @Test
    fun `a checkbox reports that some of its boxes are checked`() = withScene(
        {
            Column {
                CheckboxItem(
                    title = { Text("Some") },
                    checked = false,
                    indeterminate = true,
                    onCheckedChange = {},
                )
                CheckboxItem(
                    title = { Text("All") },
                    checked = true,
                    indeterminate = true,
                    onCheckedChange = {},
                )
            }
        },
    ) {
        assertEquals(State(Role.Checkbox, toggle = ToggleableState.Indeterminate), stateOf("Some"))
        assertEquals(State(Role.Checkbox, toggle = ToggleableState.On), stateOf("All"))
    }

    @Test
    fun `a click on the row or on its control changes it once`() = kinds.forEach { kind ->
        val changes = mutableListOf<Boolean>()
        withScene({ kind.Row(false) { changes += it } }) {
            val row = nodeWithText(TITLE).boundsInRoot
            listOf(
                row.center,
                Offset(row.left + CONTROL_INSET, row.center.y),
                Offset(row.right - CONTROL_INSET, row.center.y),
            ).forEach { position ->
                mouseClick(position)
                assertEquals(listOf(true), changes, "$kind at $position")
                changes.clear()
            }
        }
    }

    @Test
    fun `the row is the only target`() = kinds.forEach { kind ->
        val changes = mutableListOf<Boolean>()
        withScene(
            {
                Column {
                    kind.Row(false) { changes += it }
                    FlatItemSimpleExpressive(title = { Text(NEXT) }, onClick = {})
                }
            },
        ) {
            // A control with its own semantics would be a second node here.
            assertEquals(1, allNodes().count { it.stateOrNull() != null }, "$kind")
            press(Key.Tab)
            assertEquals(listOf(TITLE, TEXT), focusedTexts(), "$kind")
            press(Key.Spacebar)
            assertEquals(listOf(true), changes, "$kind")
            press(Key.Tab)
            assertEquals(listOf(NEXT), focusedTexts(), "$kind")
        }
    }

    @Test
    fun `a row without a callback only reports its state`() = kinds.forEach { kind ->
        withScene(
            {
                Column {
                    kind.Row(true, null)
                    FlatItemSimpleExpressive(title = { Text(NEXT) }, onClick = {})
                }
            },
        ) {
            val row = nodeWithText(TITLE)
            assertEquals(kind.on, row.stateOrNull(), "$kind")
            assertTrue(SemanticsProperties.Disabled in row.config, "$kind")
            assertTrue(SemanticsActions.OnClick !in row.config, "$kind")
            press(Key.Tab)
            assertEquals(listOf(NEXT), focusedTexts(), "$kind")
        }
    }

    @Test
    fun `a boolean field of a vault item names its state`() = withScene(
        {
            Column {
                listOf("On" to true, "Off" to false).forEach { (title, value) ->
                    VaultViewSwitchItem(
                        item = VaultViewItem.Switch(
                            id = title,
                            title = title,
                            value = value,
                        ),
                    )
                }
            }
        },
    ) {
        listOf("On" to Res.string.yes, "Off" to Res.string.no).forEach { (title, value) ->
            val config = nodeWithText(title).config
            val expected = runBlocking { getString(value) }
            assertEquals(expected, config.getOrNull(SemanticsProperties.StateDescription))
            // A click opens the menu, so there is nothing to toggle.
            assertEquals(null, stateOf(title))
        }
    }

    private data class State(
        val role: Role?,
        val toggle: ToggleableState? = null,
        val selected: Boolean? = null,
    )

    /** A row to test, and what it reports. */
    private class Kind(
        val name: String,
        val off: State,
        val on: State,
        val content: @Composable (on: Boolean, onChange: ((Boolean) -> Unit)?) -> Unit,
    ) {
        @Composable
        fun Row(
            on: Boolean,
            onChange: ((Boolean) -> Unit)?,
        ) = content(on, onChange)

        override fun toString() = name
    }

    private val kinds = listOf(
        Kind(
            name = "SwitchItem",
            off = State(Role.Switch, toggle = ToggleableState.Off),
            on = State(Role.Switch, toggle = ToggleableState.On),
        ) { on, onChange ->
            SwitchItem(
                title = { Text(TITLE) },
                text = { Text(TEXT) },
                checked = on,
                onCheckedChange = onChange,
            )
        },
        Kind(
            name = "CheckboxItem",
            off = State(Role.Checkbox, toggle = ToggleableState.Off),
            on = State(Role.Checkbox, toggle = ToggleableState.On),
        ) { on, onChange ->
            CheckboxItem(
                title = { Text(TITLE) },
                text = { Text(TEXT) },
                checked = on,
                onCheckedChange = onChange,
            )
        },
        Kind(
            name = "CheckboxItem with an icon",
            off = State(Role.Checkbox, toggle = ToggleableState.Off),
            on = State(Role.Checkbox, toggle = ToggleableState.On),
        ) { on, onChange ->
            CheckboxItem(
                leading = { IconBox(main = Icons.Outlined.Key) },
                title = { Text(TITLE) },
                text = { Text(TEXT) },
                checked = on,
                onCheckedChange = onChange,
            )
        },
        Kind(
            name = "RadioItem",
            off = State(Role.RadioButton, selected = false),
            on = State(Role.RadioButton, selected = true),
        ) { on, onChange ->
            RadioItem(
                title = { Text(TITLE) },
                text = { Text(TEXT) },
                selected = on,
                onClick = onChange?.let { { it(!on) } },
            )
        },
    )

    private fun ImageComposeScene.stateOf(title: String) = nodeWithText(title).stateOrNull()

    private fun SemanticsNode.stateOrNull(): State? = State(
        role = config.getOrNull(SemanticsProperties.Role),
        toggle = config.getOrNull(SemanticsProperties.ToggleableState),
        selected = config.getOrNull(SemanticsProperties.Selected),
    ).takeIf { it != State(role = null) }

    private fun ImageComposeScene.allNodes(): List<SemanticsNode> =
        semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

    private companion object {
        const val TITLE = "Title"
        const val TEXT = "Text"
        const val NEXT = "Next"

        /** From the edge of a row to a point on the control. */
        const val CONTROL_INSET = 28f
    }
}
