package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** A token that expires sooner than this is refreshed before connecting. */
private val REFRESH_BEFORE = 5.minutes

/**
 * Provides the account to connect to the notifications hub with.
 */
internal fun interface NotificationsHubTokenProvider {
    /**
     * Returns the [user] with an access token fit to connect: refreshed when
     * it expires soon or when [force] is `true`, the [user] itself otherwise.
     * The [user] must have a token.
     */
    suspend fun get(
        user: BitwardenToken,
        force: Boolean,
    ): BitwardenToken
}

/**
 * Refreshes the access token with [refresh] when it expires in less
 * than five minutes, or when forced.
 */
internal class NotificationsHubTokenProviderImpl(
    private val clock: Clock = Clock.System,
    private val refresh: suspend (BitwardenToken) -> BitwardenToken,
) : NotificationsHubTokenProvider {
    override suspend fun get(
        user: BitwardenToken,
        force: Boolean,
    ): BitwardenToken {
        val token = requireNotNull(user.token) {
            "The account must have a token to connect to the notifications hub."
        }
        val expiresIn = token.expirationDate - clock.now()
        if (force || expiresIn < REFRESH_BEFORE) {
            return refresh(user)
        }
        return user
    }
}
