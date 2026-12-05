package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.test.createBitwardenToken
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class NotificationsHubTokenProviderTest {
    private val now = Instant.fromEpochSeconds(1_700_000_000L)

    private val clock = object : Clock {
        override fun now(): Instant = now
    }

    private val refreshed = mutableListOf<BitwardenToken>()

    private val provider = NotificationsHubTokenProviderImpl(
        clock = clock,
        refresh = { user ->
            refreshed += user
            user.withAccessToken("refreshed")
        },
    )

    private fun user(expiresIn: Duration) = createBitwardenToken(
        expirationDate = now + expiresIn,
    )

    @Test
    fun `a token that expires in five minutes or more is not refreshed`() = runTest {
        listOf(5.minutes, 10.minutes, 1.hours).forEach { expiresIn ->
            val user = user(expiresIn)

            assertSame(user, provider.get(user, force = false))
        }
        assertTrue(refreshed.isEmpty())
    }

    @Test
    fun `a token that expires in less than five minutes is refreshed`() = runTest {
        listOf(5.minutes - 1.seconds, 1.minutes, Duration.ZERO, -1.hours).forEach { expiresIn ->
            val user = user(expiresIn)

            val result = provider.get(user, force = false)

            assertEquals("refreshed", result.token?.accessToken)
            assertSame(user, refreshed.last())
        }
        assertEquals(4, refreshed.size)
    }

    @Test
    fun `a forced refresh refreshes a fresh token`() = runTest {
        val user = user(1.hours)

        val result = provider.get(user, force = true)

        assertEquals("refreshed", result.token?.accessToken)
        assertEquals(listOf(user), refreshed)
    }
}
