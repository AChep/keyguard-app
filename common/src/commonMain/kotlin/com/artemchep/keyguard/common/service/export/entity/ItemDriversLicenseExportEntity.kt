package com.artemchep.keyguard.common.service.export.entity

import kotlinx.serialization.Serializable

/**
 * The `driversLicense` member of an item of the Bitwarden export, with the
 * member names Bitwarden writes.
 */
@Serializable
data class ItemDriversLicenseExportEntity(
    val firstName: String? = null,
    val middleName: String? = null,
    val lastName: String? = null,
    val dateOfBirth: String? = null,
    val licenseNumber: String? = null,
    val issuingCountry: String? = null,
    val issuingState: String? = null,
    val issueDate: String? = null,
    val expirationDate: String? = null,
    val issuingAuthority: String? = null,
    val licenseClass: String? = null,
)
