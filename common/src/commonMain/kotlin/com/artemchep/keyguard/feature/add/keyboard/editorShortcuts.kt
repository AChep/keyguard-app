package com.artemchep.keyguard.feature.add.keyboard

import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvents
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.Flow

internal val editorSaveShortcut = KeyShortcut(
    key = GlobalShortcutKey.S,
    isCtrlPressed = true,
)

internal fun RememberStateFlowScope.editorSaveShortcuts(
    onSave: Flow<(() -> Unit)?>,
) {
    interceptKeyEvents(
        editorSaveShortcut to onSave,
        KeyShortcut(
            key = GlobalShortcutKey.Enter,
            isCtrlPressed = true,
        ) to onSave,
    )
}
