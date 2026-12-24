package com.artemchep.keyguard.feature.navigation.keyboard

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import com.artemchep.keyguard.platform.Platform
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class ShortcutHintsTest {
    @Test
    fun `the hints show once the modifier is held for the delay`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY - 1)
        assertFalse(visible.value, "$platform: shown before the delay")
        advanceBy(1)
        assertTrue(visible.value, "$platform")
    }

    @Test
    fun `a repeated key down of the modifier does not restart the delay`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY - 100)
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(100)
        assertTrue(visible.value, "$platform")
    }

    @Test
    fun `another key hides the hints until the modifier is pressed again`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY)
        onKeyEvent(platform.shortcut(Key.C))
        assertFalse(visible.value, "$platform: shown after a shortcut")

        // The modifier is still held.
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform: shown before the modifier is pressed again")

        onKeyEvent(platform.modifier(KeyEventType.KeyUp))
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY)
        assertTrue(visible.value, "$platform")
    }

    @Test
    fun `another key before the delay cancels the hints`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY - 100)
        onKeyEvent(platform.shortcut(Key.C))
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform")
    }

    @Test
    fun `another modifier hides the hints`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY)
        onKeyEvent(platform.shortcut(Key.ShiftLeft, shift = true))
        assertFalse(visible.value, "$platform")
    }

    @Test
    fun `the release of the modifier hides the hints`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY)
        onKeyEvent(platform.modifier(KeyEventType.KeyUp))
        assertFalse(visible.value, "$platform: shown after the release")

        // A release before the delay.
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY - 100)
        onKeyEvent(platform.modifier(KeyEventType.KeyUp))
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform: shown after an early release")
    }

    @Test
    fun `a reset hides the hints`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY)
        reset()
        assertFalse(visible.value, "$platform: shown after a reset")

        // A reset before the delay.
        onKeyEvent(platform.modifier(KeyEventType.KeyDown))
        advanceBy(DELAY - 100)
        reset()
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform: shown after an early reset")
    }

    @Test
    fun `the modifier with Alt or Shift held shows nothing`() = forEachPlatform { platform ->
        onKeyEvent(platform.modifier(KeyEventType.KeyDown, alt = true))
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform: shown with Alt")
        onKeyEvent(platform.modifier(KeyEventType.KeyUp, alt = true))

        onKeyEvent(platform.modifier(KeyEventType.KeyDown, shift = true))
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform: shown with Shift")
    }

    @Test
    fun `macOS shows the hints for Cmd and not for Ctrl`() = withHints(macPlatform) {
        onKeyEvent(keyEvent(Key.CtrlLeft, KeyEventType.KeyDown, ctrl = true))
        advanceBy(DELAY)
        assertFalse(visible.value, "Shown for Ctrl")
        onKeyEvent(keyEvent(Key.CtrlLeft, KeyEventType.KeyUp))

        // Cmd with Ctrl held.
        onKeyEvent(keyEvent(Key.MetaRight, KeyEventType.KeyDown, ctrl = true, meta = true))
        advanceBy(DELAY)
        assertFalse(visible.value, "Shown for Ctrl+Cmd")
        onKeyEvent(keyEvent(Key.MetaRight, KeyEventType.KeyUp, ctrl = true))

        onKeyEvent(keyEvent(Key.MetaRight, KeyEventType.KeyDown, meta = true))
        advanceBy(DELAY)
        assertTrue(visible.value, "Not shown for the right Cmd")
    }

    @Test
    fun `other platforms show the hints for Ctrl and not for Meta`() = forEachPlatform(
        platforms = otherPlatforms,
    ) { platform ->
        onKeyEvent(keyEvent(Key.MetaLeft, KeyEventType.KeyDown, meta = true))
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform: shown for Meta")
        onKeyEvent(keyEvent(Key.MetaLeft, KeyEventType.KeyUp))

        // Ctrl with Meta held.
        onKeyEvent(keyEvent(Key.CtrlRight, KeyEventType.KeyDown, ctrl = true, meta = true))
        advanceBy(DELAY)
        assertFalse(visible.value, "$platform: shown for Meta+Ctrl")
        onKeyEvent(keyEvent(Key.CtrlRight, KeyEventType.KeyUp, meta = true))

        onKeyEvent(keyEvent(Key.CtrlRight, KeyEventType.KeyDown, ctrl = true))
        advanceBy(DELAY)
        assertTrue(visible.value, "$platform: not shown for the right Ctrl")
    }
}

private val macPlatform = Platform.Desktop.MacOS.Jvm(majorVersion = 26)

private val otherPlatforms = listOf(
    Platform.Desktop.Windows,
    Platform.Desktop.Linux.native,
)

private fun forEachPlatform(
    platforms: List<Platform> = otherPlatforms + macPlatform,
    block: HintsScope.(Platform) -> Unit,
) = platforms.forEach { platform ->
    withHints(platform) {
        block(platform)
    }
}

private fun withHints(
    platform: Platform,
    block: HintsScope.() -> Unit,
) = runTest {
    val hints = ShortcutHints(
        scope = backgroundScope,
        platform = platform,
    )
    HintsScope(hints, this).block()
}

/** The delay of [ShortcutHints], in milliseconds. */
private const val DELAY = 300L

private class HintsScope(
    private val hints: ShortcutHints,
    private val testScope: TestScope,
) {
    val visible get() = hints.visible

    fun onKeyEvent(event: KeyEvent) = hints.onKeyEvent(event)

    fun reset() = hints.reset()

    /** Advances the virtual time by the [millis], and runs what is due then. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun advanceBy(millis: Long) {
        testScope.advanceTimeBy(millis)
        testScope.runCurrent()
    }
}

/** The main modifier of the platform: Cmd on macOS, Ctrl elsewhere. */
@OptIn(InternalComposeUiApi::class)
private fun Platform.modifier(
    type: KeyEventType,
    shift: Boolean = false,
    alt: Boolean = false,
): KeyEvent {
    val mac = this is Platform.Desktop.MacOS
    // A released modifier is not held any more.
    val held = type == KeyEventType.KeyDown
    return keyEvent(
        key = if (mac) Key.MetaLeft else Key.CtrlLeft,
        type = type,
        ctrl = held && !mac,
        meta = held && mac,
        shift = shift,
        alt = alt,
    )
}

/** The key down of the [key] with the main modifier of the platform held. */
@OptIn(InternalComposeUiApi::class)
private fun Platform.shortcut(
    key: Key,
    shift: Boolean = false,
): KeyEvent {
    val mac = this is Platform.Desktop.MacOS
    return keyEvent(
        key = key,
        type = KeyEventType.KeyDown,
        ctrl = !mac,
        meta = mac,
        shift = shift,
    )
}

@OptIn(InternalComposeUiApi::class)
private fun keyEvent(
    key: Key,
    type: KeyEventType,
    ctrl: Boolean = false,
    meta: Boolean = false,
    shift: Boolean = false,
    alt: Boolean = false,
) = KeyEvent(
    key = key,
    type = type,
    isCtrlPressed = ctrl,
    isMetaPressed = meta,
    isAltPressed = alt,
    isShiftPressed = shift,
)
