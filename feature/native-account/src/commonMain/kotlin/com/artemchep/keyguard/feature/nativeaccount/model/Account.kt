package com.artemchep.keyguard.feature.nativeaccount.model

/**
 * Fixed by `genesis` for the account's lifetime. These are local sync
 * decisions. The account and peer rules still decide which objects a device can read or send.
 *
 * @property countsIntake whether arrivals and replies use per-person allowances.
 * @property requiresSendRevalidation whether a statement can change what a still-active peer
 * may receive. Recheck sends under the lock and invalidate queued work when statements change.
 * @property retainsWriterHistory whether an active writer keeps its headers for the whole
 * connection. Only then can a previously agreed tip remain a stopping point across views.
 */
enum class AccountType(
    val countsIntake: Boolean,
    val requiresSendRevalidation: Boolean,
    val retainsWriterHistory: Boolean,
) {
    /** One person and their devices; nobody can be invited. */
    Private(
        countsIntake = false,
        requiresSendRevalidation = false,
        retainsWriterHistory = true,
    ),

    /** An account its host invites people into. */
    Shareable(
        countsIntake = true,
        requiresSendRevalidation = true,
        retainsWriterHistory = false,
    ),
}

/**
 * The account a device belongs to.
 *
 * @property host the id of the account's `genesis`: the account, and its host's person.
 * @property type the account's type, from that `genesis`.
 */
data class Account(
    val host: Id,
    val type: AccountType,
)
