package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher

/**
 * Parser contract for Keyguard passport custom fields.
 *
 * Fields consumed or written, each named after its Bitwarden member:
 *
 * | KeePass field                           | Parser use                                  |
 * |-----------------------------------------|---------------------------------------------|
 * | `passport_surname`                      | Surname, plain text.                        |
 * | `passport_givenName`                    | Given name, plain text.                     |
 * | `passport_dateOfBirth`                  | Date of birth, plain text.                  |
 * | `passport_sex`                          | Sex, plain text.                            |
 * | `passport_birthPlace`                   | Place of birth, plain text.                 |
 * | `passport_nationality`                  | Nationality, plain text.                    |
 * | `passport_issuingCountry`               | Issuing country, plain text.                |
 * | `passport_passportNumber`               | Passport number, concealed.                 |
 * | `passport_passportType`                 | Passport type, plain text.                  |
 * | `passport_nationalIdentificationNumber` | National identification number, concealed.  |
 * | `passport_issuingAuthority`             | Issuing authority, plain text.              |
 * | `passport_issueDate`                    | Issue date, plain text.                     |
 * | `passport_expirationDate`               | Expiration date, plain text.                |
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
internal class KeePassPassportCodec {
    fun encode(passport: BitwardenCipher.Passport): List<KeePassFieldWrite> = buildList {
        addPlain(KeePassFieldKey.PASSPORT_SURNAME, passport.surname)
        addPlain(KeePassFieldKey.PASSPORT_GIVEN_NAME, passport.givenName)
        addPlain(KeePassFieldKey.PASSPORT_DATE_OF_BIRTH, passport.dateOfBirth)
        addPlain(KeePassFieldKey.PASSPORT_SEX, passport.sex)
        addPlain(KeePassFieldKey.PASSPORT_BIRTH_PLACE, passport.birthPlace)
        addPlain(KeePassFieldKey.PASSPORT_NATIONALITY, passport.nationality)
        addPlain(KeePassFieldKey.PASSPORT_ISSUING_COUNTRY, passport.issuingCountry)
        addConcealed(KeePassFieldKey.PASSPORT_PASSPORT_NUMBER, passport.passportNumber)
        addPlain(KeePassFieldKey.PASSPORT_PASSPORT_TYPE, passport.passportType)
        addConcealed(
            KeePassFieldKey.PASSPORT_NATIONAL_IDENTIFICATION_NUMBER,
            passport.nationalIdentificationNumber,
        )
        addPlain(KeePassFieldKey.PASSPORT_ISSUING_AUTHORITY, passport.issuingAuthority)
        addPlain(KeePassFieldKey.PASSPORT_ISSUE_DATE, passport.issueDate)
        addPlain(KeePassFieldKey.PASSPORT_EXPIRATION_DATE, passport.expirationDate)
    }

    fun decode(scope: DecodeToCipherScope): BitwardenCipher.Passport =
        BitwardenCipher.Passport(
            surname = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_SURNAME),
            givenName = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_GIVEN_NAME),
            dateOfBirth = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_DATE_OF_BIRTH),
            sex = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_SEX),
            birthPlace = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_BIRTH_PLACE),
            nationality = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_NATIONALITY),
            issuingCountry = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_ISSUING_COUNTRY),
            passportNumber = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_PASSPORT_NUMBER),
            passportType = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_PASSPORT_TYPE),
            nationalIdentificationNumber = scope.consumeFieldAndReturnContent(
                KeePassFieldKey.PASSPORT_NATIONAL_IDENTIFICATION_NUMBER,
            ),
            issuingAuthority = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_ISSUING_AUTHORITY),
            issueDate = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_ISSUE_DATE),
            expirationDate = scope.consumeFieldAndReturnContent(KeePassFieldKey.PASSPORT_EXPIRATION_DATE),
        )
}
