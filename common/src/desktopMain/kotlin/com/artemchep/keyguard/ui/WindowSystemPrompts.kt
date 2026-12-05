package com.artemchep.keyguard.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Counts the OS prompts, such as Windows Hello or the security key
 * dialog, shown on behalf of a window. A prompt runs in another
 * process, so the window loses focus while it is up; a window that
 * closes on focus loss checks this to tell a prompt from the user
 * leaving.
 */
class WindowSystemPrompts {
    private val count = MutableStateFlow(0)

    /** `true` while at least one prompt is up. */
    val isActive: Boolean
        get() = count.value > 0

    val active: Flow<Boolean> = count.map { it > 0 }

    /** Holds a prompt for as long as the [block] runs. */
    suspend fun <T> track(block: suspend () -> T): T {
        count.update { it + 1 }
        try {
            return block()
        } finally {
            count.update { it - 1 }
        }
    }
}

/**
 * The prompts of the current window. A window that does not care
 * whether it loses focus to one gets a shared instance nobody reads.
 */
val LocalWindowSystemPrompts = staticCompositionLocalOf { WindowSystemPrompts() }
