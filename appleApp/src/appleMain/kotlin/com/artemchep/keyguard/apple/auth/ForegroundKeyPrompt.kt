package com.artemchep.keyguard.apple.auth

import com.artemchep.keyguard.feature.keyguard.unlock.KeyPromptFocus
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Automatic challenges require continuous focus. FIDO2 has its own PIN and touch UI. */
internal class ForegroundKeyPrompt(private val focus: KeyPromptFocus) {
    private val active = MutableStateFlow<Job?>(null)
    val waitingForYubiKeyTouch: Flow<Boolean> = active.map { it != null }

    fun cancel() {
        active.value?.cancel()
    }

    suspend fun run(automatic: Boolean, showYubiKeyTouch: Boolean = false, challenge: suspend () -> Unit) {
        if (!automatic) return challenge()
        if (!focus.canStart(automatic)) return
        // Cancelling the prompt must not cancel the manual prompt collector.
        coroutineScope {
            launch {
                val owner = coroutineContext.job
                if (showYubiKeyTouch) active.value = owner
                val watcher = launch { focus.watch(automatic) { owner.cancel() } }
                try {
                    challenge()
                } finally {
                    watcher.cancel()
                    active.value = null
                }
            }
        }
    }
}
