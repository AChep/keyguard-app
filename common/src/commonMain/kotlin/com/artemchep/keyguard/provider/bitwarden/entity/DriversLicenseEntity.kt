package com.artemchep.keyguard.provider.bitwarden.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * The members of a driver's license item. Each one is free text: a date
 * is `YYYY-MM-DD`, but is kept as it is written.
 */
@Serializable
data class DriversLicenseEntity(
    @JsonNames("firstName")
    @SerialName("FirstName")
    val firstName: String? = null,
    @JsonNames("middleName")
    @SerialName("MiddleName")
    val middleName: String? = null,
    @JsonNames("lastName")
    @SerialName("LastName")
    val lastName: String? = null,
    @JsonNames("dateOfBirth")
    @SerialName("DateOfBirth")
    val dateOfBirth: String? = null,
    @JsonNames("licenseNumber")
    @SerialName("LicenseNumber")
    val licenseNumber: String? = null,
    @JsonNames("issuingCountry")
    @SerialName("IssuingCountry")
    val issuingCountry: String? = null,
    @JsonNames("issuingState")
    @SerialName("IssuingState")
    val issuingState: String? = null,
    @JsonNames("issueDate")
    @SerialName("IssueDate")
    val issueDate: String? = null,
    @JsonNames("expirationDate")
    @SerialName("ExpirationDate")
    val expirationDate: String? = null,
    @JsonNames("issuingAuthority")
    @SerialName("IssuingAuthority")
    val issuingAuthority: String? = null,
    @JsonNames("licenseClass")
    @SerialName("LicenseClass")
    val licenseClass: String? = null,
)
