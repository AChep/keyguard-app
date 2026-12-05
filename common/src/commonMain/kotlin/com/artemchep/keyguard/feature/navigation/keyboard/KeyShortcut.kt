package com.artemchep.keyguard.feature.navigation.keyboard

import com.artemchep.keyguard.common.model.GlobalShortcutKey

data class KeyShortcut(
    val key: GlobalShortcutKey,
    val isCtrlPressed: Boolean = false,
    val isShiftPressed: Boolean = false,
    val isAltPressed: Boolean = false,
)
