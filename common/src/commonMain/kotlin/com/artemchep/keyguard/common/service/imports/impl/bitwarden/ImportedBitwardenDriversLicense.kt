package com.artemchep.keyguard.common.service.imports.impl.bitwarden

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.export.entity.ItemDriversLicenseExportEntity

/**
 * The driver's license of an item, every member as written: a date in
 * another format than `YYYY-MM-DD` stays as it is.
 */
internal fun ItemDriversLicenseExportEntity.toCreateRequest() = CreateRequest.DriversLicense(
    firstName = firstName,
    middleName = middleName,
    lastName = lastName,
    dateOfBirth = dateOfBirth,
    licenseNumber = licenseNumber,
    issuingCountry = issuingCountry,
    issuingState = issuingState,
    issueDate = issueDate,
    expirationDate = expirationDate,
    issuingAuthority = issuingAuthority,
    licenseClass = licenseClass,
)
