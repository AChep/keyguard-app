package com.artemchep.keyguard.provider.bitwarden.entity

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * A request of another device to log in with this account, see
 * `GET /api/auth-requests`.
 */
@Serializable
data class AuthRequestEntity(
    @JsonNames("id")
    @SerialName("Id")
    val id: String,
    @JsonNames("publicKey")
    @SerialName("PublicKey")
    val publicKey: String,
    @JsonNames("requestDeviceIdentifier")
    @SerialName("RequestDeviceIdentifier")
    val requestDeviceIdentifier: String? = null,
    @JsonNames("requestDeviceType")
    @SerialName("RequestDeviceType")
    val requestDeviceType: String? = null,
    @JsonNames("requestIpAddress")
    @SerialName("RequestIpAddress")
    val requestIpAddress: String? = null,
    @JsonNames("creationDate")
    @SerialName("CreationDate")
    val creationDate: Instant,
    @JsonNames("responseDate")
    @SerialName("ResponseDate")
    val responseDate: Instant? = null,
    @JsonNames("requestApproved")
    @SerialName("RequestApproved")
    val requestApproved: Boolean? = null,
)

@Serializable
data class AuthRequestListEntity(
    @JsonNames("Data")
    @SerialName("data")
    val data: List<AuthRequestEntity>,
)
