@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsProperties
import com.artemchep.keyguard.ui.mouseClick
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals

class FlatItemSceneTest {
    @Test
    fun `a disabled row takes no clicks`() {
        val clicks = mutableListOf<String>()
        withScene(
            {
                Column {
                    listOf(ENABLED to true, DISABLED to false).forEach { (title, enabled) ->
                        FlatItemSimpleExpressive(
                            title = { Text(title) },
                            enabled = enabled,
                            onClick = { clicks += "$title click" },
                            onLongClick = { clicks += "$title menu" },
                        )
                    }
                }
            },
        ) {
            listOf(ENABLED, DISABLED).forEach { title ->
                val position = nodeWithText(title).boundsInRoot.center
                mouseClick(position)
                secondaryPress(position)
            }
            assertEquals(listOf("$ENABLED click", "$ENABLED menu"), clicks)
        }
    }

    @Test
    fun `only a row that is not enabled is reported as disabled`() = withScene(
        {
            Column {
                FlatItemSimpleExpressive(title = { Text(ENABLED) }, onClick = {})
                FlatItemSimpleExpressive(title = { Text(STATIC) }, enabled = true)
                FlatItemSimpleExpressive(title = { Text(DISABLED) }, enabled = false, onClick = {})
                FlatItemSimpleExpressive(title = { Text(DISABLED_STATIC) }, enabled = false)
            }
        },
    ) {
        assertEquals(
            listOf(DISABLED, DISABLED_STATIC),
            listOf(ENABLED, STATIC, DISABLED, DISABLED_STATIC).filter { isDisabled(it) },
        )
    }

    private fun ImageComposeScene.isDisabled(title: String) = SemanticsProperties.Disabled in nodeWithText(title).config

    /** Presses the secondary mouse button, which opens the menu of a row. */
    private fun ImageComposeScene.secondaryPress(position: Offset) {
        listOf(PointerEventType.Press to true, PointerEventType.Release to false).forEach { (type, pressed) ->
            sendPointerEvent(
                eventType = type,
                position = position,
                buttons = PointerButtons(isSecondaryPressed = pressed),
                button = PointerButton.Secondary,
            )
        }
    }

    private companion object {
        const val ENABLED = "Enabled"
        const val STATIC = "Static"
        const val DISABLED = "Disabled"
        const val DISABLED_STATIC = "Disabled static"
    }
}
