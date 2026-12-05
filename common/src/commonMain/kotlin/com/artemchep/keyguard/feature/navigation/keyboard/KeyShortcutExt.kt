package com.artemchep.keyguard.feature.navigation.keyboard

import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.util.flow.combineToList
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The in-app shortcut this key press triggers on the [platform]. */
internal fun KeyPress.toKeyShortcut(platform: Platform = CurrentPlatform): KeyShortcut {
    val key = when (platform) {
        // On MacOS the Delete button is actually the
        // Backspace button.
        is Platform.Desktop.MacOS,
        is Platform.Mobile,
            -> when (key) {
            GlobalShortcutKey.Backspace -> GlobalShortcutKey.Delete
            else -> key
        }

        else -> key
    }
    val isCtrlPressed = when (platform) {
        // On MacOS all the shortcuts that use the Ctrl key
        // make more sense when they use the Command key
        // instead.
        is Platform.Desktop.MacOS -> isMetaPressed
        else -> isCtrlPressed
    }
    return KeyShortcut(
        key = key,
        isCtrlPressed = isCtrlPressed,
        isShiftPressed = isShiftPressed,
        isAltPressed = isAltPressed,
    )
}

fun RememberStateFlowScope.interceptKeyEvents(
    vararg shortcuts: Pair<KeyShortcut, Flow<(() -> Unit)?>>,
): () -> Unit {
    val interceptorFlow = shortcuts
        .map { (shortcut, callbackFlow) ->
            callbackFlow
                .map { callback ->
                    shortcut to callback
                }
        }
        .combineToList()
        .map { shortcutsToCallbacks ->
            val shortcutsToCallbacksMap = shortcutsToCallbacks
                .asSequence()
                .mapNotNull { (shortcut, callback) ->
                    callback
                        ?: return@mapNotNull null
                    shortcut to callback
                }
                .toMap()
            if (shortcutsToCallbacksMap.isEmpty()) {
                return@map null
            }

            // lambda
            interceptor@{ keyPress: KeyPress ->
                val callback = shortcutsToCallbacksMap[keyPress.toKeyShortcut()]
                    ?: return@interceptor false
                callback()
                true
            }
        }
    return interceptKeyEvent(interceptorFlow)
}
