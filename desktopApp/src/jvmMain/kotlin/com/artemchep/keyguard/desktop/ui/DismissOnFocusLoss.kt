package com.artemchep.keyguard.desktop.ui

/**
 * Decides when a popup that closes on focus loss should close. Losing
 * focus to an OS prompt that the window has shown is not the user
 * leaving: the window waits for the prompt to end and for the OS to
 * give the focus back.
 *
 * Not thread safe, call it from the event dispatch thread.
 */
internal class DismissOnFocusLoss {
    private var hasBeenFocused = false
    private var lostToPrompt = false

    fun onActivated() {
        hasBeenFocused = true
    }

    fun onFocusGained() {
        hasBeenFocused = true
        lostToPrompt = false
    }

    /** @return `true` if the window should close now */
    fun onFocusLost(promptActive: Boolean): Boolean {
        // Focus can not be lost by a window that has never had it.
        if (!hasBeenFocused) {
            return false
        }
        if (promptActive) {
            lostToPrompt = true
        }
        return !promptActive
    }

    /**
     * Called once the OS has had the time to give the focus back
     * after the prompts have ended.
     *
     * @return `true` if the focus has not come back and the window
     * should close
     */
    fun shouldDismissAfterGrace(promptActive: Boolean): Boolean =
        lostToPrompt && !promptActive
}
