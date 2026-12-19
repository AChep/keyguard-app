package com.artemchep.keyguard.android.util

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class AppResumeEventsTest {
    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)

        override val lifecycle: Lifecycle
            get() = registry
    }

    @Test
    fun `emits on each resume but not for the current state`() = runTest(UnconfinedTestDispatcher()) {
        val owner = TestLifecycleOwner()
        owner.registry.currentState = Lifecycle.State.RESUMED

        var events = 0
        val job = launch {
            owner.lifecycle.resumeEvents().collect { events += 1 }
        }
        assertEquals(0, events)

        owner.registry.currentState = Lifecycle.State.STARTED
        assertEquals(0, events)
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(1, events)

        owner.registry.currentState = Lifecycle.State.CREATED
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(2, events)
        job.cancel()
    }
}
