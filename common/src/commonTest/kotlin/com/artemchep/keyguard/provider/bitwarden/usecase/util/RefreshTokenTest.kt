package com.artemchep.keyguard.provider.bitwarden.usecase.util

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.util.CodeException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.test.createBitwardenToken
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class RefreshTokenTest {
    private val now = Instant.fromEpochSeconds(1_700_000_000L)

    private val clock = object : Clock {
        override fun now(): Instant = now
    }

    /** The tokens passed to the refresh, in order. */
    private val refreshed = mutableListOf<BitwardenToken>()

    /** The tokens passed to the block, in order. */
    private val calls = mutableListOf<BitwardenToken>()

    /** The virtual time of each call of the block. */
    private val callTimes = mutableListOf<ComparableTimeMark>()

    private fun user(expirationDate: Instant = now + 1.hours) = createBitwardenToken(
        expirationDate = expirationDate,
    )

    /**
     * Calls [withRefreshableAccessToken] with a refresh and a block
     * that record their calls. The [block] gets the index of the call.
     */
    private suspend fun <T> TestScope.withToken(
        user: BitwardenToken,
        block: (Int) -> T,
    ): T = withRefreshableAccessToken(
        user = user,
        clock = clock,
        refresh = { token ->
            refreshed += token
            token.copy(
                token = requireNotNull(token.token).copy(
                    accessToken = "refreshed-${refreshed.size}",
                    expirationDate = now + 1.hours,
                ),
            )
        },
        block = { token ->
            calls += token
            callTimes += testScheduler.timeSource.markNow()
            block(calls.size - 1)
        },
    )

    @Test
    fun `401 forever refreshes once and throws the second 401`() = runTest {
        val errors = List(2) { CodeException(401) }

        val e = assertFailsWith<CodeException> {
            withToken(user()) { index -> throw errors[index] }
        }

        assertSame(errors[1], e)
        assertEquals(1, refreshed.size)
        assertEquals(2, calls.size)
        assertEquals("refreshed-1", calls[1].token?.accessToken)
        // The retry waits for the first backoff step: 1 s ± 20%.
        val retryDelay = callTimes[1] - callTimes[0]
        assertTrue(retryDelay in 800.milliseconds..1_200.milliseconds, "Retry delay was $retryDelay")
    }

    @Test
    fun `401 once then success returns the result of the refreshed token`() = runTest {
        val user = user()

        val result = withToken(user) { index ->
            if (index == 0) {
                throw HttpException(HttpStatusCode.Unauthorized, "Unauthorized", null)
            }
            "result"
        }

        assertEquals("result", result)
        assertEquals(listOf(user), refreshed)
        assertEquals(2, calls.size)
        assertSame(user, calls[0])
        assertEquals("refreshed-1", calls[1].token?.accessToken)
    }

    @Test
    fun `expiry refresh does not count towards the 401 retry`() = runTest {
        val user = user(expirationDate = now - 1.hours)
        val errors = List(2) { CodeException(401) }

        val e = assertFailsWith<CodeException> {
            withToken(user) { index -> throw errors[index] }
        }

        assertSame(errors[1], e)
        assertEquals(2, refreshed.size)
        assertSame(user, refreshed[0])
        assertEquals(
            listOf("refreshed-1", "refreshed-2"),
            calls.map { it.token?.accessToken },
        )
    }

    @Test
    fun `non-401 failure is rethrown without a refresh`() = runTest {
        val error = HttpException(HttpStatusCode.InternalServerError, "Internal Server Error", null)

        val e = assertFailsWith<HttpException> {
            withToken(user()) { throw error }
        }

        assertSame(error, e)
        assertTrue(refreshed.isEmpty())
        assertEquals(1, calls.size)
    }

    @Test
    fun `failed expiry refresh is rethrown without a retry`() = runTest {
        val error = CodeException(401)
        var refreshes = 0

        val e = assertFailsWith<CodeException> {
            withRefreshableAccessToken(
                user = user(expirationDate = now - 1.hours),
                clock = clock,
                refresh = {
                    refreshes++
                    throw error
                },
                block = { "result" },
            )
        }

        assertSame(error, e)
        assertEquals(1, refreshes)
    }
}
