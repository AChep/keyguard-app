package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Keeps access tokens in memory only, so that a refresh never rewrites the
 * stored account. Each grant refreshes one request at a time, so that two
 * requests of the same account do not both refresh; other grants do not
 * wait for it.
 */
internal class GoogleAccessTokenCache(
    private val clock: Clock,
) {
    private class Slot {
        val mutex = Mutex()

        /** Guarded by [mutex]. */
        var accessToken: String? = null

        /** Guarded by [mutex]. */
        var expiresAt: Instant = Instant.DISTANT_PAST
    }

    private val slotsMutex = Mutex()

    private val slots = HashMap<String, Slot>()

    suspend fun put(
        key: String,
        tokens: GoogleOAuthTokens,
    ) {
        val slot = slot(key)
        slot.mutex.withLock { slot.store(tokens) }
    }

    /**
     * Returns a cached token that stays valid for a while, or a fresh one
     * from [refresh]. With [forceRefresh], the server has rejected the
     * cached token, which [refresh] gets as its argument.
     */
    suspend fun get(
        key: String,
        forceRefresh: Boolean,
        refresh: suspend (rejectedToken: String?) -> GoogleOAuthTokens,
    ): String {
        val slot = slot(key)
        return slot.mutex.withLock {
            val cached = slot.accessToken
            if (!forceRefresh && cached != null && clock.now() < slot.expiresAt - EXPIRY_MARGIN) {
                return@withLock cached
            }
            slot.accessToken = null
            val tokens = refresh(cached.takeIf { forceRefresh })
            slot.store(tokens)
            tokens.accessToken
        }
    }

    private suspend fun slot(key: String) = slotsMutex.withLock {
        slots.getOrPut(key, ::Slot)
    }

    private fun Slot.store(tokens: GoogleOAuthTokens) {
        accessToken = tokens.accessToken
        expiresAt = clock.now() + (tokens.expiresIn ?: DEFAULT_LIFETIME)
    }

    private companion object {
        /** Long enough for a request to reach the server with the token. */
        private val EXPIRY_MARGIN = 60.seconds

        /** Google sends the lifetime; this is a guess for when it does not. */
        private val DEFAULT_LIFETIME = 10.minutes
    }
}
