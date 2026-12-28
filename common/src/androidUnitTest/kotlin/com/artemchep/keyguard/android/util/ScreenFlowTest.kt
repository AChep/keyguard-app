package com.artemchep.keyguard.android.util

import com.artemchep.keyguard.common.model.Screen
import com.artemchep.keyguard.common.util.flow.observerFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenFlowTest {
    @Test
    fun `a failed initial screen query unregisters the receiver`() = runScreenTest {
        val receiver = CountingReceiver()
        val failure = IllegalStateException("Display unavailable")
        val flow = observerFlow<Screen> {
            registerScreenReceiver(receiver::register, receiver::unregister) {
                assertEquals(1, receiver.registrations)
                throw failure
            }
        }

        val thrown = assertFailsWith<IllegalStateException> { flow.collect() }
        assertEquals(failure.message, thrown.message)
        assertEquals(1, receiver.unregistrations)
    }

    @Test
    fun `a cleanup failure does not replace cancellation during the initial emission`() {
        val failure = CancellationException("Cancelled")
        val cleanupFailure = IllegalArgumentException("Unregister failed")

        val thrown = assertFailsWith<CancellationException> {
            registerScreenReceiver(
                register = {},
                unregister = { throw cleanupFailure },
                emitInitial = { throw failure },
            )
        }

        assertSame(failure, thrown)
        assertSame(cleanupFailure, thrown.suppressedExceptions.single())
    }

    @Test
    fun `failed registration skips the query and cleanup`() {
        val receiver = CountingReceiver()
        val failure = SecurityException("Registration failed")

        val thrown = assertFailsWith<SecurityException> {
            registerScreenReceiver(
                register = { throw failure },
                unregister = receiver::unregister,
                emitInitial = { error("Receiver was never registered") },
            )
        }

        assertSame(failure, thrown)
        assertEquals(0, receiver.unregistrations)
    }

    @Test
    fun `a successful initial query leaves cleanup to cancellation`() = runScreenTest {
        val receiver = CountingReceiver()
        val screens = mutableListOf<Screen>()
        val flow = observerFlow<Screen> { emit ->
            registerScreenReceiver(receiver::register, receiver::unregister) {
                emit(Screen.On)
            }
        }
        val job = launch { flow.collect { screens += it } }
        runCurrent()

        assertEquals(listOf<Screen>(Screen.On), screens)
        assertEquals(1, receiver.registrations)
        assertEquals(0, receiver.unregistrations)
        job.cancelAndJoin()
        assertEquals(1, receiver.unregistrations)
    }

    private fun runScreenTest(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class CountingReceiver {
        var registrations = 0
        var unregistrations = 0

        fun register() {
            registrations++
        }

        fun unregister() {
            unregistrations++
        }
    }
}
