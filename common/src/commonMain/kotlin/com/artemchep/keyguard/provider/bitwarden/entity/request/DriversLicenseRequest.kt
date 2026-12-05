package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DriversLicenseRequest(
    @SerialName("firstName")
    val firstName: String?,
    @SerialName("middleName")
    val middleName: String?,
    @SerialName("lastName")
    val lastName: String?,
    @SerialName("dateOfBirth")
    val dateOfBirth: String?,
    @SerialName("licenseNumber")
    val licenseNumber: String?,
    @SerialName("issuingCountry")
    val issuingCountry: String?,
    @SerialName("issuingState")
    val issuingState: String?,
    @SerialName("issueDate")
    val issueDate: String?,
    @SerialName("expirationDate")
    val expirationDate: String?,
    @SerialName("issuingAuthority")
    val issuingAuthority: String?,
    @SerialName("licenseClass")
    val licenseClass: String?,
) {
    companion object
}

fun DriversLicenseRequest.Companion.of(
    model: BitwardenCipher.DriversLicense,
) = kotlin.run {
    DriversLicenseRequest(
        firstName = model.firstName,
        middleName = model.middleName,
        lastName = model.lastName,
        dateOfBirth = model.dateOfBirth,
        licenseNumber = model.licenseNumber,
        issuingCountry = model.issuingCountry,
        issuingState = model.issuingState,
        issueDate = model.issueDate,
        expirationDate = model.expirationDate,
        issuingAuthority = model.issuingAuthority,
        licenseClass = model.licenseClass,
    )
}
