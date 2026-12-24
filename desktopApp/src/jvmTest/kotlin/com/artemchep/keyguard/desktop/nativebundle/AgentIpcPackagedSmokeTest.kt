package com.artemchep.keyguard.desktop.nativebundle

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

class AgentIpcPackagedSmokeTest {
    @Test
    fun closesConnectionWhenTimeoutDiscardsTheAcceptResult() = runTest {
        var closes = 0
        val connection = AutoCloseable { closes++ }

        assertFailsWith<TimeoutCancellationException> {
            withAcceptedSmokeConnection(
                accept = {
                    // Return a connection even though the five-second timeout has fired.
                    withContext(NonCancellable) { delay(6.seconds) }
                    connection
                },
            ) { fail("Verification must not run after timeout") }
        }
        assertEquals(1, closes)
    }

    @Test
    fun verificationRunsOutsideTheAcceptTimeout() = runTest {
        var closes = 0
        val connection = AutoCloseable { closes++ }

        withAcceptedSmokeConnection({ connection }) { accepted ->
            assertSame(connection, accepted)
            delay(6.seconds)
            assertEquals(0, closes)
        }
        assertEquals(1, closes)
    }

    @Test
    fun closeFailureIsSuppressedWhenVerificationFails() = runTest {
        val closeFailure = IllegalStateException("close")
        val verificationFailure = IllegalStateException("verify")
        val connection = AutoCloseable { throw closeFailure }

        val failure = assertFailsWith<IllegalStateException> {
            withAcceptedSmokeConnection({ connection }) { throw verificationFailure }
        }
        assertSame(verificationFailure, failure)
        assertEquals(listOf(closeFailure), failure.suppressedExceptions)
    }
}
