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
    /** Identifies the requesting device, which may send several requests. */
    val requestDeviceIdentifier: String?,
    /** The type of the requesting device, as named by the server. */
    val deviceType: String?,
    val ipAddress: String?,
    val creationDate: Instant,
    /** Set once a device has answered the request. */
    val responseDate: Instant?,
    /** Whether a device has approved the request. */
    val approved: Boolean,
    /**
     * The public key of the requesting device, base64 encoded. An
     * approval encrypts the user key to it.
     */
    val publicKey: String,
    /**
     * The fingerprint phrase of the [publicKey]. The requesting
     * device shows the same phrase.
     */
    val fingerprint: String,
) {
    companion object {
        /** The servers stop accepting an answer after this time. */
        val LIFETIME = 15.minutes
    }

    enum class Status {
        PENDING,
        EXPIRED,

        /**
         * The server now reports another public key, so the phrase
         * the user compared no longer proves who gets the user key.
         */
        CHANGED,

        /** The device asked again, and waits for its newer request only. */
        SUPERSEDED,

        /**
         * The server no longer lists the request as pending: a device
         * answered it, or the server dropped it.
         */
        CLOSED,
    }

    val expirationDate: Instant
        get() = creationDate + LIFETIME

    fun isExpired(now: Instant): Boolean = now >= expirationDate

    val isAnswered: Boolean
        get() = responseDate != null || approved

    /**
     * Whether the request shown to the user can still be answered,
     * given the [pending] requests the server lists for its account
     * now, see [filterPending].
     */
    fun status(
        pending: List<DAuthRequest>,
        now: Instant,
    ): Status {
        val latest = pending.firstOrNull { request -> request.id == id }
        return when {
            latest != null && latest.publicKey != publicKey -> Status.CHANGED
            isExpired(now) -> Status.EXPIRED
            latest != null -> Status.PENDING
            pending.any { request -> request.supersedes(this) } -> Status.SUPERSEDED
            else -> Status.CLOSED
        }
    }

    private fun supersedes(other: DAuthRequest): Boolean =
        requestDeviceIdentifier != null &&
            requestDeviceIdentifier == other.requestDeviceIdentifier &&
            creationDate > other.creationDate
}

/**
 * Returns the requests that wait for an answer, newest first. A
 * device that asks again leaves its older requests behind: it waits
 * for an answer to its newest request only.
 */
fun List<DAuthRequest>.filterPending(
    now: Instant,
): List<DAuthRequest> = this
    .groupBy { request -> request.requestDeviceIdentifier ?: request.id }
    .map { (_, requests) -> requests.maxBy { request -> request.creationDate } }
    .filter { request -> !request.isAnswered && !request.isExpired(now) }
    .sortedByDescending { request -> request.creationDate }
