package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import kotlin.time.Duration

/**
 * What a [NotificationsHubSupervisor] is doing.
 */
internal sealed interface NotificationsHubStatus {
    /**
     * A connection attempt is in progress. Also the status before the
     * first attempt, while the supervisor waits for connectivity and for
     * the account to have a token.
     */
    data object Connecting : NotificationsHubStatus

    /** Connected to the hub. */
    data object Connected : NotificationsHubStatus

    /**
     * The last attempt failed, or the last session ended, with [failure].
     * The supervisor waits up to [delay] before the next attempt; the next
     * attempt still waits for connectivity and for a token.
     */
    data class Waiting(
        val delay: Duration,
        val failure: NotificationsHubFailure,
    ) : NotificationsHubStatus
}
