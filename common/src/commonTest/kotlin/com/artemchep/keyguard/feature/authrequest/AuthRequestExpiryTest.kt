package com.artemchep.keyguard.feature.authrequest

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AuthRequestExpiryTest {
    private val start = Instant.parse("2026-12-01T10:00:00Z")

    /** The time of the test scheduler, starting at [start]. */
    private fun TestScope.testClock() = object : Clock {
        override fun now(): Instant = start + testScheduler.currentTime.milliseconds
    }

    @Test
    fun `renders at once and again at each distinct future expiration`() = runTest {
        val expirations = listOf(
            start - 1.minutes,
            start + 2.minutes,
            start + 1.minutes,
            start + 2.minutes,
        )

        val renders = renderUntilExpired(expirations, testClock()) { now -> now }
            .toList()

        val expected = listOf(
            start,
            start + 1.minutes,
            start + 2.minutes,
        )
        assertEquals(expected, renders)
    }

    @Test
    fun `renders once without future expirations`() = runTest {
        val renders = renderUntilExpired(listOf(start), testClock()) { now -> now }
            .toList()

        assertEquals(listOf(start), renders)
    }
}
