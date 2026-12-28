package com.artemchep.keyguard.common.model.icon

import kotlinx.serialization.Serializable

/** Normalized previews. Only the account editor needs the two choices separately. */
@Serializable
data class AccountIcons(
    val personal: String? = null,
    val shared: String? = null,
    val sharedRevision: String? = null,
    /** A decision to publish has arrived, but its image has not. The owner can still clear it. */
    val sharedMissing: Boolean = false,
) {
    val effective: String? get() = personal ?: shared

    override fun toString(): String = "AccountIcons(redacted)"
}
