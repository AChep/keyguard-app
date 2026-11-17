package com.artemchep.keyguard.common.service.credentialexchange.impl

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredential
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfEditableField
import com.artemchep.keyguard.common.util.toIsoLocalDateOrNull

/**
 * Maps a Keyguard driver's license into a drivers-license credential, or
 * `null` when there is nothing to export.
 *
 * The first, middle and last name join into the full name. A date goes out
 * only when it is a valid `YYYY-MM-DD`, as the `date` field type requires; a
 * date in another format is left out, like a card's malformed expiry.
 */
internal fun mapDriversLicense(
    driversLicense: DSecret.DriversLicense,
): CxfCredential.DriversLicense? {
    val fullName = joinNonBlank(
        driversLicense.firstName?.trim(),
        driversLicense.middleName?.trim(),
        driversLicense.lastName?.trim(),
    )
    val credential = CxfCredential.DriversLicense(
        fullName = editableFieldOrNull(fullName, CxfEditableField.FIELD_TYPE_STRING),
        birthDate = dateOrNull(driversLicense.dateOfBirth),
        issueDate = dateOrNull(driversLicense.issueDate),
        expiryDate = dateOrNull(driversLicense.expirationDate),
        issuingAuthority = editableFieldOrNull(
            driversLicense.issuingAuthority,
            CxfEditableField.FIELD_TYPE_STRING,
        ),
        territory = editableFieldOrNull(
            driversLicense.issuingState,
            CxfEditableField.FIELD_TYPE_SUBDIVISION_CODE,
        ),
        country = editableFieldOrNull(
            driversLicense.issuingCountry,
            CxfEditableField.FIELD_TYPE_COUNTRY_CODE,
        ),
        licenseNumber = editableFieldOrNull(
            driversLicense.licenseNumber,
            CxfEditableField.FIELD_TYPE_CONCEALED_STRING,
        ),
        licenseClass = editableFieldOrNull(
            driversLicense.licenseClass,
            CxfEditableField.FIELD_TYPE_STRING,
        ),
    )
    return credential.takeUnless { it == CxfCredential.DriversLicense() }
}

/**
 * A `date` field of the value, or `null` when it is not a valid
 * `YYYY-MM-DD`.
 */
private fun dateOrNull(
    value: String?,
): CxfEditableField? = editableFieldOrNull(
    value?.toIsoLocalDateOrNull()?.toString(),
    CxfEditableField.FIELD_TYPE_DATE,
)
