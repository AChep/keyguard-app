package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class NotificationsHubPolicyTest {
    private val transient = NotificationsHubFailure.Transient(
        code = BitwardenService.Error.CODE_UNKNOWN,
        cause = null,
    )

    private val rejected = NotificationsHubFailure.Rejected(
        code = 403,
        cause = null,
    )

    private val unauthorized = NotificationsHubFailure.Unauthorized

    private fun failed(failure: NotificationsHubFailure) =
        NotificationsHubAttempt.Failed(failure)

    private fun refreshFailed(failure: NotificationsHubFailure) =
        NotificationsHubAttempt.RefreshFailed(failure)

    private fun ended(
        connectedFor: Duration,
        failure: NotificationsHubFailure,
    ) = NotificationsHubAttempt.Ended(
        connectedFor = connectedFor,
        failure = failure,
    )

    private fun transientDecision(
        delay: Duration,
        refreshToken: Boolean = false,
    ) = NotificationsHubDecision(
        delay = delay,
        refreshToken = refreshToken,
        wakeOnAccountChange = false,
    )

    private fun rejectedDecision(
        delay: Duration,
    ) = NotificationsHubDecision(
        delay = delay,
        refreshToken = false,
        wakeOnAccountChange = true,
    )

    @Test
    fun `transient delays double and cap at five minutes`() {
        val policy = testPolicy()

        val delays = List(11) {
            policy.next(failed(transient))
        }

        val expected = listOf(
            1.seconds,
            2.seconds,
            4.seconds,
            8.seconds,
            16.seconds,
            32.seconds,
            64.seconds,
            128.seconds,
            256.seconds,
            5.minutes,
            5.minutes,
        ).map { transientDecision(it) }
        assertEquals(expected, delays)
    }

    @Test
    fun `transient delays use the jitter`() {
        val policy = NotificationsHubPolicy(
            provideRandomDouble = { 1.0 },
        )

        assertEquals(1_200.milliseconds, policy.next(failed(transient)).delay)
    }

    @Test
    fun `rejected delays double and cap at fifteen minutes`() {
        val policy = testPolicy()

        val delays = List(4) {
            policy.next(failed(rejected))
        }

        val expected = listOf(
            5.minutes,
            10.minutes,
            15.minutes,
            15.minutes,
        ).map { rejectedDecision(it) }
        assertEquals(expected, delays)
    }

    @Test
    fun `unauthorized forces one token refresh per streak`() {
        val policy = testPolicy()

        assertEquals(
            transientDecision(1.seconds, refreshToken = true),
            policy.next(failed(unauthorized)),
        )
        assertEquals(
            rejectedDecision(5.minutes),
            policy.next(failed(unauthorized)),
        )
        assertEquals(
            rejectedDecision(10.minutes),
            policy.next(failed(unauthorized)),
        )
    }

    @Test
    fun `a 401 of a token refresh never forces another refresh`() {
        val policy = testPolicy()

        assertEquals(
            rejectedDecision(5.minutes),
            policy.next(refreshFailed(unauthorized)),
        )
        // The streak still has its forced refresh for a 401 of the hub.
        assertEquals(
            transientDecision(1.seconds, refreshToken = true),
            policy.next(failed(unauthorized)),
        )
    }

    @Test
    fun `a forced refresh that fails transiently is forced again`() {
        val policy = testPolicy()

        assertEquals(
            transientDecision(1.seconds, refreshToken = true),
            policy.next(failed(unauthorized)),
        )
        assertEquals(
            transientDecision(2.seconds, refreshToken = true),
            policy.next(refreshFailed(transient)),
        )
        assertEquals(
            transientDecision(4.seconds, refreshToken = true),
            policy.next(refreshFailed(transient)),
        )
        // The refresh went through, then the hub failed on its own.
        assertEquals(
            transientDecision(8.seconds),
            policy.next(failed(transient)),
        )
    }

    @Test
    fun `a transient failure of an automatic refresh does not force a refresh`() {
        val policy = testPolicy()

        assertEquals(
            transientDecision(1.seconds),
            policy.next(refreshFailed(transient)),
        )
        assertEquals(
            transientDecision(2.seconds),
            policy.next(refreshFailed(transient)),
        )
    }

    @Test
    fun `transient and rejected backoffs are independent`() {
        val policy = testPolicy()

        assertEquals(transientDecision(1.seconds), policy.next(failed(transient)))
        assertEquals(rejectedDecision(5.minutes), policy.next(failed(rejected)))
        assertEquals(transientDecision(2.seconds), policy.next(failed(transient)))
        assertEquals(rejectedDecision(10.minutes), policy.next(failed(rejected)))
    }

    @Test
    fun `stable session resets both backoffs and the forced refresh`() {
        val policy = testPolicy()
        repeat(3) { policy.next(failed(transient)) }
        policy.next(failed(unauthorized)) // forced refresh
        policy.next(failed(unauthorized)) // rejected, 5 min
        policy.next(failed(rejected)) // rejected, 10 min

        assertEquals(
            transientDecision(1.seconds, refreshToken = true),
            policy.next(ended(60.seconds, unauthorized)),
        )
        assertEquals(
            rejectedDecision(5.minutes),
            policy.next(failed(rejected)),
        )
    }

    @Test
    fun `short session does not reset the backoffs or the forced refresh`() {
        val policy = testPolicy()
        repeat(3) { policy.next(failed(transient)) }
        policy.next(failed(unauthorized)) // forced refresh, 8 s
        policy.next(failed(rejected)) // rejected, 5 min

        assertEquals(
            transientDecision(16.seconds),
            policy.next(ended(59.seconds, transient)),
        )
        assertEquals(
            rejectedDecision(10.minutes),
            policy.next(ended(59.seconds, unauthorized)),
        )
    }

    @Test
    fun `rejected close after a stable session uses the first rejected delay`() {
        val policy = testPolicy()
        policy.next(failed(rejected))
        policy.next(failed(rejected))

        assertEquals(
            rejectedDecision(5.minutes),
            policy.next(ended(5.minutes, rejected)),
        )
    }
}
