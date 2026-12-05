package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.util.ReconnectBackoff
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val DEFAULT_TRANSIENT_BASE_DELAY = 1.seconds
private val DEFAULT_TRANSIENT_MAX_DELAY = 5.minutes
private val DEFAULT_REJECTED_BASE_DELAY = 5.minutes
private val DEFAULT_REJECTED_MAX_DELAY = 15.minutes

/** A session that stayed connected this long ends a failure streak. */
private val STABLE_SESSION = 60.seconds

/**
 * The outcome of one notifications hub connection attempt.
 */
internal sealed interface NotificationsHubAttempt {
    /** Why the attempt failed, or why the session ended. */
    val failure: NotificationsHubFailure

    /** Never reached CONNECTED. */
    data class Failed(
        override val failure: NotificationsHubFailure,
    ) : NotificationsHubAttempt

    /** The token refresh before connecting failed. */
    data class RefreshFailed(
        override val failure: NotificationsHubFailure,
    ) : NotificationsHubAttempt

    /** Was CONNECTED for [connectedFor]. */
    data class Ended(
        val connectedFor: Duration,
        override val failure: NotificationsHubFailure,
    ) : NotificationsHubAttempt
}

/**
 * What to do before the next notifications hub connection attempt.
 */
internal data class NotificationsHubDecision(
    /** How long to wait before the next attempt. */
    val delay: Duration,
    /** Force a token refresh before the next attempt. */
    val refreshToken: Boolean,
    /** The wait ends early when the account row changes. */
    val wakeOnAccountChange: Boolean,
)

/**
 * Decides how long to wait before reconnecting to the notifications hub.
 *
 * Transient failures back off from [transientBaseDelay] to [transientMaxDelay];
 * rejections back off from [rejectedBaseDelay] to [rejectedMaxDelay]. The first
 * [NotificationsHubFailure.Unauthorized] of a failure streak forces a token
 * refresh; the following ones, and one from a failed token refresh, count as
 * rejections. A forced refresh that fails transiently, for example without
 * network, is forced again on the next attempt. A session that stayed
 * connected for at least a minute ends the streak.
 *
 * Pure: no clock and no coroutines. Not thread-safe, use one instance
 * per connection loop.
 */
internal class NotificationsHubPolicy(
    transientBaseDelay: Duration = DEFAULT_TRANSIENT_BASE_DELAY,
    transientMaxDelay: Duration = DEFAULT_TRANSIENT_MAX_DELAY,
    rejectedBaseDelay: Duration = DEFAULT_REJECTED_BASE_DELAY,
    rejectedMaxDelay: Duration = DEFAULT_REJECTED_MAX_DELAY,
    provideRandomDouble: () -> Double = { Random.nextDouble() },
) {
    private val transientBackoff = ReconnectBackoff(
        baseDelayMs = transientBaseDelay.inWholeMilliseconds,
        maxDelayMs = transientMaxDelay.inWholeMilliseconds,
        provideRandomDouble = provideRandomDouble,
    )

    private val rejectedBackoff = ReconnectBackoff(
        baseDelayMs = rejectedBaseDelay.inWholeMilliseconds,
        maxDelayMs = rejectedMaxDelay.inWholeMilliseconds,
        provideRandomDouble = provideRandomDouble,
    )

    /** `true` once this failure streak has used its forced token refresh. */
    private var forcedRefreshUsed = false

    /**
     * `true` if the last decision forced a token refresh, so a
     * [NotificationsHubAttempt.RefreshFailed] is of that refresh.
     */
    private var refreshRequested = false

    fun next(attempt: NotificationsHubAttempt): NotificationsHubDecision {
        if (
            attempt is NotificationsHubAttempt.Ended &&
            attempt.connectedFor >= STABLE_SESSION
        ) {
            reset()
        }
        val decision = when (attempt.failure) {
            // A forced refresh that failed transiently, for example
            // without network, is still needed. A failed automatic
            // refresh does not start forcing one.
            is NotificationsHubFailure.Transient -> transient(
                refreshToken = refreshRequested && attempt is NotificationsHubAttempt.RefreshFailed,
            )

            is NotificationsHubFailure.Unauthorized -> {
                // A 401 of a refresh never leads to another forced refresh.
                if (forcedRefreshUsed || attempt is NotificationsHubAttempt.RefreshFailed) {
                    rejected()
                } else {
                    forcedRefreshUsed = true
                    transient(refreshToken = true)
                }
            }

            is NotificationsHubFailure.Rejected -> rejected()
        }
        refreshRequested = decision.refreshToken
        return decision
    }

    private fun transient(
        refreshToken: Boolean = false,
    ) = NotificationsHubDecision(
        delay = transientBackoff.nextDelayMs().milliseconds,
        refreshToken = refreshToken,
        wakeOnAccountChange = false,
    )

    private fun rejected() = NotificationsHubDecision(
        delay = rejectedBackoff.nextDelayMs().milliseconds,
        refreshToken = false,
        wakeOnAccountChange = true,
    )

    private fun reset() {
        transientBackoff.reset()
        rejectedBackoff.reset()
        forcedRefreshUsed = false
        refreshRequested = false
    }
}
