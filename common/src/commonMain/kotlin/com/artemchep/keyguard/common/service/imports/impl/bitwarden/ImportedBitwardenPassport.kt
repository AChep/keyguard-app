package com.artemchep.keyguard.common.service.imports.impl.bitwarden

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.export.entity.ItemPassportExportEntity

/**
 * The passport of an item, every member as written: a date in another format
 * than `YYYY-MM-DD` stays as it is.
 */
internal fun ItemPassportExportEntity.toCreateRequest() = CreateRequest.Passport(
    surname = surname,
    givenName = givenName,
    dateOfBirth = dateOfBirth,
    sex = sex,
    birthPlace = birthPlace,
    nationality = nationality,
    issuingCountry = issuingCountry,
    passportNumber = passportNumber,
    passportType = passportType,
    nationalIdentificationNumber = nationalIdentificationNumber,
    issuingAuthority = issuingAuthority,
    issueDate = issueDate,
    expirationDate = expirationDate,
)
