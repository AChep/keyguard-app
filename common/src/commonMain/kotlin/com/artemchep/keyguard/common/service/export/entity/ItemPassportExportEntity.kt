package com.artemchep.keyguard.common.service.export.entity

import kotlinx.serialization.Serializable

/**
 * The `passport` member of an item of the Bitwarden export, with the member
 * names Bitwarden writes.
 */
@Serializable
data class ItemPassportExportEntity(
    val surname: String? = null,
    val givenName: String? = null,
    val dateOfBirth: String? = null,
    val sex: String? = null,
    val birthPlace: String? = null,
    val nationality: String? = null,
    val issuingCountry: String? = null,
    val passportNumber: String? = null,
    val passportType: String? = null,
    val nationalIdentificationNumber: String? = null,
    val issuingAuthority: String? = null,
    val issueDate: String? = null,
    val expirationDate: String? = null,
)
