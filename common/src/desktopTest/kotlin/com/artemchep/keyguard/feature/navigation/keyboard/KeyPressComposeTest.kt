package com.artemchep.keyguard.feature.navigation.keyboard

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.platform.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(InternalComposeUiApi::class)
class KeyPressComposeTest {
    private val macPlatforms = listOf(
        Platform.Desktop.MacOS.Jvm(majorVersion = 26),
        Platform.Desktop.MacOS.Native(majorVersion = 26),
    )

    private val mobilePlatforms = listOf(
        Platform.Mobile.Android(isChromebook = false, isWatch = false, sdk = 36),
        Platform.Mobile.Ios.Native,
    )

    private val otherPlatforms = listOf(
        Platform.Desktop.Windows,
        Platform.Desktop.Linux.native,
        Platform.Desktop.Other,
    )

    @Test
    fun `a key down keeps its key and modifiers`() {
        assertEquals(
            KeyPress(
                key = GlobalShortcutKey.C,
                isCtrlPressed = true,
                isShiftPressed = true,
                isAltPressed = true,
                isMetaPressed = true,
            ),
            KeyEvent(
                key = Key.C,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = true,
                isAltPressed = true,
                isShiftPressed = true,
            ).toKeyPress(),
        )
        assertEquals(
            KeyPress(GlobalShortcutKey.Backspace, isMetaPressed = true),
            KeyEvent(Key.Backspace, KeyEventType.KeyDown, isMetaPressed = true).toKeyPress(),
        )
    }

    @Test
    fun `every shortcut key becomes a key press`() {
        shortcutKeys.forEach { (shortcutKey, key) ->
            assertEquals(KeyPress(shortcutKey), KeyEvent(key, KeyEventType.KeyDown).toKeyPress())
        }
    }

    @Test
    fun `key up and unnamed keys are not key presses`() {
        assertNull(KeyEvent(Key.C, KeyEventType.KeyUp, isCtrlPressed = true).toKeyPress())
        assertNull(KeyEvent(Key.Escape, KeyEventType.KeyUp).toKeyPress())
        listOf(Key.NumPadEnter, Key.Semicolon, Key.CtrlLeft, Key.MetaLeft).forEach { key ->
            assertNull(KeyEvent(key, KeyEventType.KeyDown).toKeyPress())
        }
    }

    @Test
    fun `macOS treats Command as Ctrl and Backspace as Delete`() {
        macPlatforms.forEach { platform ->
            assertEquals(
                KeyShortcut(GlobalShortcutKey.Delete, isCtrlPressed = true),
                KeyPress(GlobalShortcutKey.Backspace, isMetaPressed = true).toKeyShortcut(platform),
            )
            assertEquals(
                KeyShortcut(GlobalShortcutKey.F, isCtrlPressed = true, isAltPressed = true),
                KeyPress(GlobalShortcutKey.F, isAltPressed = true, isMetaPressed = true).toKeyShortcut(platform),
            )
            // The physical Ctrl key plays no part in in-app shortcuts.
            assertEquals(
                KeyShortcut(GlobalShortcutKey.C),
                KeyPress(GlobalShortcutKey.C, isCtrlPressed = true).toKeyShortcut(platform),
            )
            assertEquals(
                KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true, isShiftPressed = true),
                KeyPress(
                    key = GlobalShortcutKey.C,
                    isCtrlPressed = true,
                    isShiftPressed = true,
                    isMetaPressed = true,
                ).toKeyShortcut(platform),
            )
            assertEquals(
                KeyShortcut(GlobalShortcutKey.Delete),
                KeyPress(GlobalShortcutKey.Delete).toKeyShortcut(platform),
            )
        }
    }

    @Test
    fun `mobile treats Backspace as Delete and keeps Ctrl`() {
        mobilePlatforms.forEach { platform ->
            assertEquals(
                KeyShortcut(GlobalShortcutKey.Delete, isCtrlPressed = true),
                KeyPress(GlobalShortcutKey.Backspace, isCtrlPressed = true).toKeyShortcut(platform),
            )
            assertEquals(
                KeyShortcut(GlobalShortcutKey.C),
                KeyPress(GlobalShortcutKey.C, isMetaPressed = true).toKeyShortcut(platform),
            )
        }
    }

    @Test
    fun `Windows and Linux keep the keys and modifiers as pressed`() {
        otherPlatforms.forEach { platform ->
            assertEquals(
                KeyShortcut(GlobalShortcutKey.Backspace, isCtrlPressed = true),
                KeyPress(GlobalShortcutKey.Backspace, isCtrlPressed = true).toKeyShortcut(platform),
            )
            assertEquals(
                KeyShortcut(GlobalShortcutKey.C),
                KeyPress(GlobalShortcutKey.C, isMetaPressed = true).toKeyShortcut(platform),
            )
            assertEquals(
                KeyShortcut(
                    key = GlobalShortcutKey.Delete,
                    isCtrlPressed = true,
                    isShiftPressed = true,
                    isAltPressed = true,
                ),
                KeyPress(
                    key = GlobalShortcutKey.Delete,
                    isCtrlPressed = true,
                    isShiftPressed = true,
                    isAltPressed = true,
                ).toKeyShortcut(platform),
            )
        }
    }

    @Test
    fun `a Compose key event triggers the shortcut of its platform`() {
        val delete = KeyShortcut(GlobalShortcutKey.Delete, isCtrlPressed = true)
        val macDelete = KeyEvent(Key.Backspace, KeyEventType.KeyDown, isMetaPressed = true).toKeyPress()
        val windowsDelete = KeyEvent(Key.Delete, KeyEventType.KeyDown, isCtrlPressed = true).toKeyPress()
        assertEquals(delete, macDelete?.toKeyShortcut(Platform.Desktop.MacOS.Jvm(majorVersion = 26)))
        assertEquals(delete, windowsDelete?.toKeyShortcut(Platform.Desktop.Windows))
    }
}
