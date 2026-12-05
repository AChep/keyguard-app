package com.artemchep.keyguard.common.service.keyboard

import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.platform.WindowId

interface KeyboardShortcutsService {
    fun handle(windowId: WindowId, keyPress: KeyPress): Boolean
}
