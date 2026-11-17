package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher

/**
 * Parser contract for Keyguard driver's-license custom fields.
 *
 * Fields consumed or written, each named after its Bitwarden member:
 *
 * | KeePass field                     | Parser use                     |
 * |-----------------------------------|--------------------------------|
 * | `driversLicense_firstName`        | First name, plain text.        |
 * | `driversLicense_middleName`       | Middle name, plain text.       |
 * | `driversLicense_lastName`         | Last name, plain text.         |
 * | `driversLicense_dateOfBirth`      | Date of birth, plain text.     |
 * | `driversLicense_licenseNumber`    | License number, concealed.     |
 * | `driversLicense_issuingCountry`   | Issuing country, plain text.   |
 * | `driversLicense_issuingState`     | Issuing state, plain text.     |
 * | `driversLicense_issueDate`        | Issue date, plain text.        |
 * | `driversLicense_expirationDate`   | Expiration date, plain text.   |
 * | `driversLicense_issuingAuthority` | Issuing authority, plain text. |
 * | `driversLicense_licenseClass`     | License class, plain text.     |
 *
 * Encode writes a field per non-null member, an empty one included, and
 * decode reads every field back as written, so a date in another format
 * than `YYYY-MM-DD` stays as it is and an empty value stays empty. A missing
 * field is a `null` member. The fields this codec does not read stay custom
 * fields.
 *
 * Only the `Keyguard: Entry Type` field selects this parser, so an entry
 * that just happens to have these field names stays as it is.
 */
internal class KeePassDriversLicenseCodec {
    fun encode(driversLicense: BitwardenCipher.DriversLicense): List<KeePassFieldWrite> = buildList {
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_FIRST_NAME, driversLicense.firstName)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_MIDDLE_NAME, driversLicense.middleName)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_LAST_NAME, driversLicense.lastName)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_DATE_OF_BIRTH, driversLicense.dateOfBirth)
        addConcealed(KeePassFieldKey.DRIVERS_LICENSE_LICENSE_NUMBER, driversLicense.licenseNumber)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_ISSUING_COUNTRY, driversLicense.issuingCountry)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_ISSUING_STATE, driversLicense.issuingState)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_ISSUE_DATE, driversLicense.issueDate)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_EXPIRATION_DATE, driversLicense.expirationDate)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_ISSUING_AUTHORITY, driversLicense.issuingAuthority)
        addPlain(KeePassFieldKey.DRIVERS_LICENSE_LICENSE_CLASS, driversLicense.licenseClass)
    }

    fun decode(scope: DecodeToCipherScope): BitwardenCipher.DriversLicense =
        BitwardenCipher.DriversLicense(
            firstName = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_FIRST_NAME),
            middleName = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_MIDDLE_NAME),
            lastName = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_LAST_NAME),
            dateOfBirth = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_DATE_OF_BIRTH),
            licenseNumber = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_LICENSE_NUMBER),
            issuingCountry = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_ISSUING_COUNTRY),
            issuingState = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_ISSUING_STATE),
            issueDate = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_ISSUE_DATE),
            expirationDate = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_EXPIRATION_DATE),
            issuingAuthority = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_ISSUING_AUTHORITY),
            licenseClass = scope.consumeFieldAndReturnContent(KeePassFieldKey.DRIVERS_LICENSE_LICENSE_CLASS),
        )
}
