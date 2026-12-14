package com.artemchep.keyguard.feature.keyguard.unlock

import com.artemchep.keyguard.platform.lifecycle.LeLifecycleState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyPromptFocusTest {
    @Test
    fun automaticPromptsWaitForFocusEvenWithASystemDialog() = runTest {
        for (systemDialog in listOf(false, true)) {
            val lifecycle = MutableStateFlow(LeLifecycleState.STARTED)
            val focus = KeyPromptFocus(lifecycle, systemDialog)
            assertFalse(focus.canStart(automatic = true))
            assertTrue(focus.canStart(automatic = false))
            val waiting = launch(start = CoroutineStart.UNDISPATCHED) { focus.awaitForeground() }
            assertTrue(waiting.isActive)
            lifecycle.value = LeLifecycleState.RESUMED
            waiting.join()
            assertTrue(focus.canStart(automatic = true))
        }
    }

    @Test
    fun losingFocusOnlyCancelsAutomaticInAppPrompts() = runTest {
        val lifecycle = MutableStateFlow(LeLifecycleState.RESUMED)
        val app = KeyPromptFocus(lifecycle)
        val system = KeyPromptFocus(lifecycle, systemDialog = true)
        var cancelled = false
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            app.watch(automatic = true) { cancelled = true }
        }
        lifecycle.value = LeLifecycleState.STARTED
        // A native result can return before the watcher resumes.
        assertFalse(app.canContinue(automatic = true))
        assertTrue(system.canContinue(automatic = true))
        assertTrue(app.canContinue(automatic = false))
        system.watch(automatic = true) { error("System dialog cancelled") }
        app.watch(automatic = false) { error("Manual prompt cancelled") }
        watcher.join()
        assertTrue(cancelled)
    }
}
