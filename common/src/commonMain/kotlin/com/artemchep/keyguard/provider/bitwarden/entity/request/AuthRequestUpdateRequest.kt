package com.artemchep.keyguard.provider.bitwarden.entity.request

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The answer to a login request, see `PUT /api/auth-requests/{id}`.
 */
@Serializable
data class AuthRequestUpdateRequest(
    /**
     * The user key, encrypted with the public key of the request;
     * empty when the request is denied.
     */
    @SerialName("key")
    val key: String,
    /** The identifier of this device, as sent at login. */
    @SerialName("deviceIdentifier")
    val deviceIdentifier: String,
    @SerialName("requestApproved")
    val requestApproved: Boolean,
)
