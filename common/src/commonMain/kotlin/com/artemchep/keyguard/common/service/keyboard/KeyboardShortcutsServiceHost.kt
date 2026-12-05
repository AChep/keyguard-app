package com.artemchep.keyguard.common.service.keyboard

import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.platform.WindowId

interface KeyboardShortcutsServiceHost {
    fun register(windowId: WindowId, block: (KeyPress) -> Boolean): () -> Unit
}
