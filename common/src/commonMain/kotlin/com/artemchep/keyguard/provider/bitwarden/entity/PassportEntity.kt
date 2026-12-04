package com.artemchep.keyguard.provider.bitwarden.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * The members of a passport item. Each one is free text: a date is
 * `YYYY-MM-DD`, but is kept as it is written.
 */
@Serializable
data class PassportEntity(
    @JsonNames("surname")
    @SerialName("Surname")
    val surname: String? = null,
    @JsonNames("givenName")
    @SerialName("GivenName")
    val givenName: String? = null,
    @JsonNames("dateOfBirth")
    @SerialName("DateOfBirth")
    val dateOfBirth: String? = null,
    @JsonNames("sex")
    @SerialName("Sex")
    val sex: String? = null,
    @JsonNames("birthPlace")
    @SerialName("BirthPlace")
    val birthPlace: String? = null,
    @JsonNames("nationality")
    @SerialName("Nationality")
    val nationality: String? = null,
    @JsonNames("issuingCountry")
    @SerialName("IssuingCountry")
    val issuingCountry: String? = null,
    @JsonNames("passportNumber")
    @SerialName("PassportNumber")
    val passportNumber: String? = null,
    @JsonNames("passportType")
    @SerialName("PassportType")
    val passportType: String? = null,
    @JsonNames("nationalIdentificationNumber")
    @SerialName("NationalIdentificationNumber")
    val nationalIdentificationNumber: String? = null,
    @JsonNames("issuingAuthority")
    @SerialName("IssuingAuthority")
    val issuingAuthority: String? = null,
    @JsonNames("issueDate")
    @SerialName("IssueDate")
    val issueDate: String? = null,
    @JsonNames("expirationDate")
    @SerialName("ExpirationDate")
    val expirationDate: String? = null,
)
