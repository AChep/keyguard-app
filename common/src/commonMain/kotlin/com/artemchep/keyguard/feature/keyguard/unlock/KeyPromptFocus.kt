package com.artemchep.keyguard.feature.keyguard.unlock

import com.artemchep.keyguard.platform.lifecycle.LeLifecycleState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * Automatic USB prompts start in the foreground. A system dialog (Windows WebAuthn)
 * may take focus after launch. In-app prompts require focus through result delivery.
 */
class KeyPromptFocus(
    private val lifecycle: StateFlow<LeLifecycleState>,
    private val systemDialog: Boolean = false,
) {
    suspend fun awaitForeground() {
        lifecycle.first { it == LeLifecycleState.RESUMED }
    }

    fun canStart(automatic: Boolean) = !automatic || lifecycle.value == LeLifecycleState.RESUMED

    // Check again at delivery in case the native result races the focus observer.
    fun canContinue(automatic: Boolean) = systemDialog || canStart(automatic)

    suspend fun watch(automatic: Boolean, onFocusLost: () -> Unit) {
        if (!automatic || systemDialog) return
        lifecycle.first { it != LeLifecycleState.RESUMED }
        onFocusLost()
    }
}
