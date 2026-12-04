package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PassportRequest(
    @SerialName("surname")
    val surname: String?,
    @SerialName("givenName")
    val givenName: String?,
    @SerialName("dateOfBirth")
    val dateOfBirth: String?,
    @SerialName("sex")
    val sex: String?,
    @SerialName("birthPlace")
    val birthPlace: String?,
    @SerialName("nationality")
    val nationality: String?,
    @SerialName("issuingCountry")
    val issuingCountry: String?,
    @SerialName("passportNumber")
    val passportNumber: String?,
    @SerialName("passportType")
    val passportType: String?,
    @SerialName("nationalIdentificationNumber")
    val nationalIdentificationNumber: String?,
    @SerialName("issuingAuthority")
    val issuingAuthority: String?,
    @SerialName("issueDate")
    val issueDate: String?,
    @SerialName("expirationDate")
    val expirationDate: String?,
) {
    companion object
}

fun PassportRequest.Companion.of(
    model: BitwardenCipher.Passport,
) = kotlin.run {
    PassportRequest(
        surname = model.surname,
        givenName = model.givenName,
        dateOfBirth = model.dateOfBirth,
        sex = model.sex,
        birthPlace = model.birthPlace,
        nationality = model.nationality,
        issuingCountry = model.issuingCountry,
        passportNumber = model.passportNumber,
        passportType = model.passportType,
        nationalIdentificationNumber = model.nationalIdentificationNumber,
        issuingAuthority = model.issuingAuthority,
        issueDate = model.issueDate,
        expirationDate = model.expirationDate,
    )
}
