package com.artemchep.keyguard.common.model

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A request of another device to log in with an account, waiting
 * for this device to approve or deny it.
 */
data class DAuthRequest(
    val id: String,
    val accountId: AccountId,
    /** The type of the requesting device, as named by the server. */
    val deviceType: String?,
    val ipAddress: String?,
    val creationDate: Instant,
    /** Set once a device has answered the request. */
    val responseDate: Instant?,
    /**
     * The fingerprint phrase of the public key of the request. The
     * requesting device shows the same phrase.
     */
    val fingerprint: String,
) {
    companion object {
        /** The servers stop accepting an answer after this time. */
        val LIFETIME = 15.minutes
    }

    val expirationDate: Instant
        get() = creationDate + LIFETIME

    fun isExpired(now: Instant): Boolean = now >= expirationDate

    val isAnswered: Boolean
        get() = responseDate != null
}
