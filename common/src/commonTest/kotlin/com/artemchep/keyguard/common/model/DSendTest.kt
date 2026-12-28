package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DSendTest {
    @Test
    fun `expired flow emits false for sends without expiration`() = runTest {
        val send = createSend(
            expirationDate = null,
        )

        assertEquals(
            expected = listOf(false),
            actual = send.expiredFlow.toList(),
        )
    }

    @Test
    fun `expired flow emits true for already expired sends`() = runTest {
        val send = createSend(
            expirationDate = Clock.System.now() - 1.seconds,
        )

        assertEquals(
            expected = listOf(true),
            actual = send.expiredFlow.toList(),
        )
    }

    @Test
    fun `expired flow emits false then true for future expiration`() = runTest {
        val send = createSend(
            expirationDate = Clock.System.now() + 1.hours,
        )

        assertEquals(
            expected = listOf(false, true),
            actual = send.expiredFlow.toList(),
        )
        // The flow reads the real clock, so the wait is a bit shorter
        // than an hour.
        val waited = testScheduler.currentTime.milliseconds
        assertTrue(waited in 59.minutes..1.hours, "Expired after $waited")
    }
}
