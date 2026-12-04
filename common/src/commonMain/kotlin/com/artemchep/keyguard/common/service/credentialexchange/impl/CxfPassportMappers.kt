package com.artemchep.keyguard.common.service.credentialexchange.impl

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfCredential
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfEditableField
import com.artemchep.keyguard.common.service.imports.mapping.orNullIfBlank

/**
 * Maps a Keyguard passport into a passport credential, or `null` when there
 * is nothing to export.
 *
 * The given name and surname join into the full name. A date goes out only
 * when it is a valid `YYYY-MM-DD`, as the `date` field type requires; a date
 * in another format is left out, like a card's malformed expiry.
 */
internal fun mapPassport(
    passport: DSecret.Passport,
): CxfCredential.Passport? {
    val fullName = joinNonBlank(
        passport.givenName?.trim(),
        passport.surname?.trim(),
    )
    val credential = CxfCredential.Passport(
        issuingCountry = editableFieldOrNull(
            passport.issuingCountry,
            CxfEditableField.FIELD_TYPE_COUNTRY_CODE,
        ),
        nationality = editableFieldOrNull(
            passport.nationality,
            CxfEditableField.FIELD_TYPE_STRING,
        ),
        fullName = editableFieldOrNull(fullName, CxfEditableField.FIELD_TYPE_STRING),
        birthDate = dateOrNull(passport.dateOfBirth),
        birthPlace = editableFieldOrNull(
            passport.birthPlace,
            CxfEditableField.FIELD_TYPE_STRING,
        ),
        sex = editableFieldOrNull(
            passport.sex,
            CxfEditableField.FIELD_TYPE_STRING,
        ),
        issueDate = dateOrNull(passport.issueDate),
        expiryDate = dateOrNull(passport.expirationDate),
        issuingAuthority = editableFieldOrNull(
            passport.issuingAuthority,
            CxfEditableField.FIELD_TYPE_STRING,
        ),
        passportType = editableFieldOrNull(
            passport.passportType,
            CxfEditableField.FIELD_TYPE_STRING,
        ),
        passportNumber = editableFieldOrNull(
            passport.passportNumber,
            CxfEditableField.FIELD_TYPE_CONCEALED_STRING,
        ),
        nationalIdentificationNumber = editableFieldOrNull(
            passport.nationalIdentificationNumber,
            CxfEditableField.FIELD_TYPE_CONCEALED_STRING,
        ),
    )
    return credential.takeUnless { it == CxfCredential.Passport() }
}

/**
 * Maps an imported passport credential into a passport. The inverse of
 * [mapPassport].
 *
 * The full name splits as [splitFullName] splits it: the first word is the
 * given name and the rest the surname. The dates are kept as they are
 * written.
 */
internal fun mapImportPassport(
    passport: CxfCredential.Passport,
): CreateRequest.Passport {
    val name = passport.fullName?.value?.let(::splitFullName)
    return CreateRequest.Passport(
        surname = name?.second,
        givenName = name?.first,
        dateOfBirth = passport.birthDate?.value.orNullIfBlank(),
        sex = passport.sex?.value.orNullIfBlank(),
        birthPlace = passport.birthPlace?.value.orNullIfBlank(),
        nationality = passport.nationality?.value.orNullIfBlank(),
        issuingCountry = passport.issuingCountry?.value.orNullIfBlank(),
        passportNumber = passport.passportNumber?.value.orNullIfBlank(),
        passportType = passport.passportType?.value.orNullIfBlank(),
        nationalIdentificationNumber = passport.nationalIdentificationNumber?.value.orNullIfBlank(),
        issuingAuthority = passport.issuingAuthority?.value.orNullIfBlank(),
        issueDate = passport.issueDate?.value.orNullIfBlank(),
        expirationDate = passport.expiryDate?.value.orNullIfBlank(),
    )
}
