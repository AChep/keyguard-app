package com.artemchep.keyguard.feature.browserextension.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The only identity details that may cross the browser connection. */
@Serializable
enum class BrowserIdentityField {
    @SerialName("honorific-prefix")
    HONORIFIC_PREFIX,

    @SerialName("given-name")
    GIVEN_NAME,

    @SerialName("additional-name")
    ADDITIONAL_NAME,

    @SerialName("family-name")
    FAMILY_NAME,

    @SerialName("name")
    NAME,

    @SerialName("organization")
    ORGANIZATION,

    @SerialName("email")
    EMAIL,

    @SerialName("tel")
    TEL,

    @SerialName("street-address")
    STREET_ADDRESS,

    @SerialName("address-line1")
    ADDRESS_LINE1,

    @SerialName("address-line2")
    ADDRESS_LINE2,

    @SerialName("address-line3")
    ADDRESS_LINE3,

    @SerialName("address-level2")
    ADDRESS_LEVEL2,

    @SerialName("address-level1")
    ADDRESS_LEVEL1,

    @SerialName("postal-code")
    POSTAL_CODE,

    @SerialName("country")
    COUNTRY,

    @SerialName("country-name")
    COUNTRY_NAME,
}

@Serializable
enum class BrowserIdentityMode {
    @SerialName("shipping")
    SHIPPING,

    @SerialName("billing")
    BILLING,
}

@Serializable
data class SuggestIdentitiesRequest(
    val origin: String,
    val fields: List<BrowserIdentityField>,
    val mode: BrowserIdentityMode? = null,
    val offset: Int = 0,
    @SerialName("include_details") val includeDetails: Boolean? = null,
    @SerialName("private_window") val privateWindow: Boolean? = null,
)

@Serializable
data class BrowserIdentityDetails(
    val account: String,
    val folder: String? = null,
)

@Serializable
data class BrowserIdentitySuggestion(
    val handle: String,
    val title: String,
    val available: List<BrowserIdentityField>,
    val details: BrowserIdentityDetails? = null,
)

@Serializable
data class SuggestIdentitiesResponse(
    val items: List<BrowserIdentitySuggestion>,
    val truncated: Boolean,
)

@Serializable
data class FillIdentityRequest(
    val origin: String,
    val fields: List<BrowserIdentityField>,
    val mode: BrowserIdentityMode? = null,
    val handle: String,
    @SerialName("private_window") val privateWindow: Boolean? = null,
)

@Serializable
class FillIdentityResponse(val values: Map<BrowserIdentityField, String>)
