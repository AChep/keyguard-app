package com.artemchep.keyguard.feature.navigation.keyboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

private val showDelay = 300.milliseconds

/**
 * Shows the hints of the shortcuts, like the numbers of the home navigation
 * items, once the main modifier is held on its own for 300 ms: Cmd on macOS,
 * Ctrl elsewhere. Any other key hides them until the modifier is pressed
 * again. It only observes the key events of a window.
 */
class ShortcutHints(
    private val scope: CoroutineScope,
    private val platform: Platform = CurrentPlatform,
) {
    private enum class Phase {
        Released,
        Held,

        /** Another key went down while the modifier is held. */
        Cancelled,
    }

    private val _visible = mutableStateOf(false)

    val visible: State<Boolean> get() = _visible

    private var phase = Phase.Released

    private var showJob: Job? = null

    private val mainModifierKeys = when (platform) {
        is Platform.Desktop.MacOS -> setOf(Key.MetaLeft, Key.MetaRight)
        else -> setOf(Key.CtrlLeft, Key.CtrlRight)
    }

    fun onKeyEvent(event: KeyEvent) {
        val mainModifier = event.key in mainModifierKeys
        when (event.type) {
            KeyEventType.KeyDown -> {
                val heldAlone = mainModifier && !event.hasOtherModifier()
                when (phase) {
                    Phase.Released -> if (heldAlone) hold()
                    // Windows repeats the key down of a held modifier,
                    // that must not restart the delay.
                    Phase.Held -> if (!heldAlone) cancel()
                    Phase.Cancelled -> Unit
                }
            }

            KeyEventType.KeyUp -> if (mainModifier) reset()
        }
    }

    /** Hides the hints until the modifier is pressed again, e.g. when the window loses focus. */
    fun reset() {
        hide()
        phase = Phase.Released
    }

    private fun hold() {
        phase = Phase.Held
        showJob = scope.launch {
            delay(showDelay)
            _visible.value = true
        }
    }

    private fun cancel() {
        hide()
        phase = Phase.Cancelled
    }

    private fun hide() {
        showJob?.cancel()
        showJob = null
        _visible.value = false
    }

    private fun KeyEvent.hasOtherModifier(): Boolean {
        val otherPrimary = when (platform) {
            is Platform.Desktop.MacOS -> isCtrlPressed
            else -> isMetaPressed
        }
        return isShiftPressed || isAltPressed || otherPrimary
    }
}

private object HiddenShortcutHints : State<Boolean> {
    override val value: Boolean get() = false
}

/**
 * `true` while the hints of the shortcuts are visible. Only the desktop
 * main window provides them, elsewhere they never show.
 */
val LocalShortcutHintsVisible = staticCompositionLocalOf<State<Boolean>> {
    HiddenShortcutHints
}

/**
 * Provides the [hints] to the [content] of a window, and resets them when
 * the window loses focus: Cmd+Tab never sends the release of the modifier.
 */
@Composable
fun ProvideShortcutHints(
    hints: ShortcutHints,
    content: @Composable () -> Unit,
) {
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(hints, windowInfo) {
        snapshotFlow { windowInfo.isWindowFocused }
            .filter { focused -> !focused }
            .collect {
                hints.reset()
            }
    }
    CompositionLocalProvider(
        LocalShortcutHintsVisible provides hints.visible,
        content = content,
    )
}
