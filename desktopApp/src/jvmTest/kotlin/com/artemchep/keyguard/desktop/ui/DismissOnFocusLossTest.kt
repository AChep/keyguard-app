package com.artemchep.keyguard.desktop.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DismissOnFocusLossTest {
    @Test
    fun `a window that has never had focus stays`() {
        val focusLoss = DismissOnFocusLoss()
        assertFalse(focusLoss.onFocusLost(promptActive = false))
        assertFalse(focusLoss.shouldDismissAfterGrace(promptActive = false))
    }

    @Test
    fun `losing focus to another app closes the window`() {
        val focusLoss = DismissOnFocusLoss()
        focusLoss.onFocusGained()
        assertTrue(focusLoss.onFocusLost(promptActive = false))
    }

    @Test
    fun `losing focus after the activation closes the window`() {
        val focusLoss = DismissOnFocusLoss()
        focusLoss.onActivated()
        assertTrue(focusLoss.onFocusLost(promptActive = false))
    }

    @Test
    fun `the focus that came back after a prompt keeps the window`() {
        val focusLoss = DismissOnFocusLoss()
        focusLoss.onFocusGained()
        assertFalse(focusLoss.onFocusLost(promptActive = true))
        focusLoss.onFocusGained()
        assertFalse(focusLoss.shouldDismissAfterGrace(promptActive = false))
        // The user leaves after the prompt.
        assertTrue(focusLoss.onFocusLost(promptActive = false))
    }

    @Test
    fun `the focus that did not come back after a prompt closes the window`() {
        val focusLoss = DismissOnFocusLoss()
        focusLoss.onFocusGained()
        assertFalse(focusLoss.onFocusLost(promptActive = true))
        assertTrue(focusLoss.shouldDismissAfterGrace(promptActive = false))
    }

    @Test
    fun `a new prompt at the end of the grace keeps the window`() {
        val focusLoss = DismissOnFocusLoss()
        focusLoss.onFocusGained()
        focusLoss.onFocusLost(promptActive = true)
        assertFalse(focusLoss.shouldDismissAfterGrace(promptActive = true))
        // The window still waits for the new prompt to end.
        assertTrue(focusLoss.shouldDismissAfterGrace(promptActive = false))
    }
}
