package com.artemchep.keyguard.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WindowSystemPromptsTest {
    @Test
    fun `nested prompts keep the window busy until the outer one ends`() = runTest {
        val prompts = WindowSystemPrompts()
        assertFalse(prompts.isActive)
        val result = prompts.track {
            prompts.track {
                assertTrue(prompts.isActive)
            }
            assertTrue(prompts.isActive)
            42
        }
        assertEquals(42, result)
        assertFalse(prompts.isActive)
    }

    @Test
    fun `a failed prompt ends`() = runTest {
        val prompts = WindowSystemPrompts()
        assertFailsWith<IllegalStateException> {
            prompts.track {
                error("Prompt failed")
            }
        }
        assertFalse(prompts.isActive)
    }

    @Test
    fun `a cancelled prompt ends`() = runTest {
        val prompts = WindowSystemPrompts()
        val started = CompletableDeferred<Unit>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            prompts.track {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        started.await()
        assertTrue(prompts.isActive)
        job.cancelAndJoin()
        assertFalse(prompts.isActive)
    }
}
