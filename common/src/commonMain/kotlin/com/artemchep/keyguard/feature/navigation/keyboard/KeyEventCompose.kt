package com.artemchep.keyguard.feature.navigation.keyboard

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import com.artemchep.keyguard.common.model.GlobalShortcutKey

// The Compose key of each logical key. Records and names global shortcuts;
// matches and names in-app ones.
internal val shortcutKeys: Map<GlobalShortcutKey, Key> =
    mapOf(
        GlobalShortcutKey.A to Key.A,
        GlobalShortcutKey.B to Key.B,
        GlobalShortcutKey.C to Key.C,
        GlobalShortcutKey.D to Key.D,
        GlobalShortcutKey.E to Key.E,
        GlobalShortcutKey.F to Key.F,
        GlobalShortcutKey.G to Key.G,
        GlobalShortcutKey.H to Key.H,
        GlobalShortcutKey.I to Key.I,
        GlobalShortcutKey.J to Key.J,
        GlobalShortcutKey.K to Key.K,
        GlobalShortcutKey.L to Key.L,
        GlobalShortcutKey.M to Key.M,
        GlobalShortcutKey.N to Key.N,
        GlobalShortcutKey.O to Key.O,
        GlobalShortcutKey.P to Key.P,
        GlobalShortcutKey.Q to Key.Q,
        GlobalShortcutKey.R to Key.R,
        GlobalShortcutKey.S to Key.S,
        GlobalShortcutKey.T to Key.T,
        GlobalShortcutKey.U to Key.U,
        GlobalShortcutKey.V to Key.V,
        GlobalShortcutKey.W to Key.W,
        GlobalShortcutKey.X to Key.X,
        GlobalShortcutKey.Y to Key.Y,
        GlobalShortcutKey.Z to Key.Z,
        GlobalShortcutKey.Digit0 to Key.Zero,
        GlobalShortcutKey.Digit1 to Key.One,
        GlobalShortcutKey.Digit2 to Key.Two,
        GlobalShortcutKey.Digit3 to Key.Three,
        GlobalShortcutKey.Digit4 to Key.Four,
        GlobalShortcutKey.Digit5 to Key.Five,
        GlobalShortcutKey.Digit6 to Key.Six,
        GlobalShortcutKey.Digit7 to Key.Seven,
        GlobalShortcutKey.Digit8 to Key.Eight,
        GlobalShortcutKey.Digit9 to Key.Nine,
        GlobalShortcutKey.Space to Key.Spacebar,
        GlobalShortcutKey.Enter to Key.Enter,
        GlobalShortcutKey.Tab to Key.Tab,
        GlobalShortcutKey.Escape to Key.Escape,
        GlobalShortcutKey.Backspace to Key.Backspace,
        GlobalShortcutKey.Delete to Key.Delete,
        GlobalShortcutKey.Insert to Key.Insert,
        GlobalShortcutKey.Home to Key.MoveHome,
        GlobalShortcutKey.End to Key.MoveEnd,
        GlobalShortcutKey.PageUp to Key.PageUp,
        GlobalShortcutKey.PageDown to Key.PageDown,
        GlobalShortcutKey.ArrowLeft to Key.DirectionLeft,
        GlobalShortcutKey.ArrowRight to Key.DirectionRight,
        GlobalShortcutKey.ArrowUp to Key.DirectionUp,
        GlobalShortcutKey.ArrowDown to Key.DirectionDown,
        GlobalShortcutKey.F1 to Key.F1,
        GlobalShortcutKey.F2 to Key.F2,
        GlobalShortcutKey.F3 to Key.F3,
        GlobalShortcutKey.F4 to Key.F4,
        GlobalShortcutKey.F5 to Key.F5,
        GlobalShortcutKey.F6 to Key.F6,
        GlobalShortcutKey.F7 to Key.F7,
        GlobalShortcutKey.F8 to Key.F8,
        GlobalShortcutKey.F9 to Key.F9,
        GlobalShortcutKey.F10 to Key.F10,
        GlobalShortcutKey.F11 to Key.F11,
        GlobalShortcutKey.F12 to Key.F12,
        GlobalShortcutKey.Backslash to Key.Backslash,
    )

private val globalShortcutKeys: Map<Key, GlobalShortcutKey> =
    shortcutKeys.entries.associate { (shortcutKey, key) -> key to shortcutKey }

/** The logical key of this Compose key, or null if [GlobalShortcutKey] does not name it. */
internal fun Key.toGlobalShortcutKey(): GlobalShortcutKey? = globalShortcutKeys[this]

/** The key press of a key-down event; null for any other event or an unnamed key. */
fun KeyEvent.toKeyPress(): KeyPress? {
    val shortcutKey = key.toGlobalShortcutKey()
    if (type != KeyEventType.KeyDown || shortcutKey == null) {
        return null
    }
    return KeyPress(
        key = shortcutKey,
        isCtrlPressed = isCtrlPressed,
        isShiftPressed = isShiftPressed,
        isAltPressed = isAltPressed,
        isMetaPressed = isMetaPressed,
    )
}

/** Ctrl, Alt or Meta is held; Shift alone does not count. */
val KeyEvent.hasShortcutModifier: Boolean
    get() = isCtrlPressed || isAltPressed || isMetaPressed

/** A key press with no modifier held, Shift included. */
val KeyEvent.isPlainKeyDown: Boolean
    get() = type == KeyEventType.KeyDown && !hasShortcutModifier && !isShiftPressed

val KeyEvent.isPlainEscape: Boolean
    get() = isPlainKeyDown && key == Key.Escape
