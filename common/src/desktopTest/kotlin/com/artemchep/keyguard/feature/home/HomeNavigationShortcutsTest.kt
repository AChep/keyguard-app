package com.artemchep.keyguard.feature.home

import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.platform.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeNavigationShortcutsTest {
    private val macPlatform = Platform.Desktop.MacOS.Jvm(majorVersion = 26)

    private val otherPlatforms = listOf(
        Platform.Desktop.Windows,
        Platform.Desktop.Linux.native,
    )

    @Test
    fun `the first nine items get the digits 1 to 9`() {
        assertEquals(
            KeyShortcut(GlobalShortcutKey.Digit1, isCtrlPressed = true),
            homeNavigationShortcut(0),
        )
        assertEquals(
            KeyShortcut(GlobalShortcutKey.Digit9, isCtrlPressed = true),
            homeNavigationShortcut(8),
        )
        assertNull(homeNavigationShortcut(9))
        assertNull(homeNavigationShortcut(-1))
    }

    @Test
    fun `macOS opens an item with Cmd and not with Ctrl`() {
        assertEquals(1, KeyPress(GlobalShortcutKey.Digit2, isMetaPressed = true).toHomeNavigationIndex(macPlatform))
        assertNull(KeyPress(GlobalShortcutKey.Digit2, isCtrlPressed = true).toHomeNavigationIndex(macPlatform))
    }

    @Test
    fun `other platforms open an item with Ctrl and not with Meta`() {
        otherPlatforms.forEach { platform ->
            assertEquals(
                1,
                KeyPress(GlobalShortcutKey.Digit2, isCtrlPressed = true).toHomeNavigationIndex(platform),
                "$platform",
            )
            assertNull(
                KeyPress(GlobalShortcutKey.Digit2, isMetaPressed = true).toHomeNavigationIndex(platform),
                "$platform",
            )
        }
    }

    @Test
    fun `Alt, Shift, a plain digit and 0 open nothing`() {
        // Windows reports AltGr as Ctrl+Alt.
        (otherPlatforms + macPlatform).forEach { platform ->
            val primary = KeyPress(
                key = GlobalShortcutKey.Digit2,
                isCtrlPressed = platform !is Platform.Desktop.MacOS,
                isMetaPressed = platform is Platform.Desktop.MacOS,
            )
            listOf(
                primary.copy(isAltPressed = true),
                primary.copy(isShiftPressed = true),
                primary.copy(key = GlobalShortcutKey.Digit0),
                KeyPress(GlobalShortcutKey.Digit2),
            ).forEach { keyPress ->
                assertNull(keyPress.toHomeNavigationIndex(platform), "$platform: $keyPress")
            }
        }
    }
}
