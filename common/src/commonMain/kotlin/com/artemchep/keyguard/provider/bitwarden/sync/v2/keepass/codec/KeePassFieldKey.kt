package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.Entry
import kotlin.time.Instant
import kotlin.uuid.Uuid

object KeePassFieldKey {
    const val TAG_FAVORITE = "Favorite"
    const val AUTH_REPROMPT = "Authentication Re-Prompt"
    const val PASSWORD_REVISION_DATE = "Password Revision Date"
    const val ARCHIVED_DATE = "Archived Date"
    const val SOFT_DELETED_DATE = "Soft-Deleted Date"

    // Card
    const val CARD_CARDHOLDER_NAME = "card_cardholderName"
    const val CARD_BRAND = "card_brand"
    const val CARD_NUMBER = "card_number"
    const val CARD_EXP_MONTH = "card_expMonth"
    const val CARD_EXP_YEAR = "card_expYear"
    const val CARD_CODE = "card_code"

    // Identity
    const val IDENTITY_TITLE = "identity_title"
    const val IDENTITY_NAME = "identity_name"
    const val IDENTITY_FIRST_NAME = "identity_firstName"
    const val IDENTITY_MIDDLE_NAME = "identity_middleName"
    const val IDENTITY_LAST_NAME = "identity_lastName"
    const val IDENTITY_ADDRESS = "identity_address"
    const val IDENTITY_ADDRESS1 = "identity_address1"
    const val IDENTITY_ADDRESS2 = "identity_address2"
    const val IDENTITY_ADDRESS3 = "identity_address3"
    const val IDENTITY_CITY = "identity_city"
    const val IDENTITY_STATE = "identity_state"
    const val IDENTITY_POSTAL_CODE = "identity_postalCode"
    const val IDENTITY_COUNTRY = "identity_country"
    const val IDENTITY_COMPANY = "identity_company"
    const val IDENTITY_EMAIL = "identity_email"
    const val IDENTITY_PHONE = "identity_phone"
    const val IDENTITY_SSN = "identity_ssn"
    const val IDENTITY_PASSPORT_NUMBER = "identity_passportNumber"
    const val IDENTITY_LICENSE_NUMBER = "identity_licenseNumber"

    // SSH Key
    const val SSH_PRIVATE_KEY = "ssh_privateKey"
    const val SSH_PUBLIC_KEY = "ssh_publicKey"
    const val SSH_FINGERPRINT = "ssh_fingerprint"
    const val SSH_CERTIFICATE = "ssh_certificate"

    // Bank Account
    const val BANK_ACCOUNT_BANK_NAME = "bankAccount_bankName"
    const val BANK_ACCOUNT_NAME_ON_ACCOUNT = "bankAccount_nameOnAccount"
    const val BANK_ACCOUNT_ACCOUNT_TYPE = "bankAccount_accountType"
    const val BANK_ACCOUNT_ACCOUNT_NUMBER = "bankAccount_accountNumber"
    const val BANK_ACCOUNT_ROUTING_NUMBER = "bankAccount_routingNumber"
    const val BANK_ACCOUNT_BRANCH_NUMBER = "bankAccount_branchNumber"
    const val BANK_ACCOUNT_PIN = "bankAccount_pin"
    const val BANK_ACCOUNT_SWIFT_CODE = "bankAccount_swiftCode"
    const val BANK_ACCOUNT_IBAN = "bankAccount_iban"
    const val BANK_ACCOUNT_BANK_CONTACT_PHONE = "bankAccount_bankContactPhone"

    // Driver's License
    const val DRIVERS_LICENSE_FIRST_NAME = "driversLicense_firstName"
    const val DRIVERS_LICENSE_MIDDLE_NAME = "driversLicense_middleName"
    const val DRIVERS_LICENSE_LAST_NAME = "driversLicense_lastName"
    const val DRIVERS_LICENSE_DATE_OF_BIRTH = "driversLicense_dateOfBirth"
    const val DRIVERS_LICENSE_LICENSE_NUMBER = "driversLicense_licenseNumber"
    const val DRIVERS_LICENSE_ISSUING_COUNTRY = "driversLicense_issuingCountry"
    const val DRIVERS_LICENSE_ISSUING_STATE = "driversLicense_issuingState"
    const val DRIVERS_LICENSE_ISSUE_DATE = "driversLicense_issueDate"
    const val DRIVERS_LICENSE_EXPIRATION_DATE = "driversLicense_expirationDate"
    const val DRIVERS_LICENSE_ISSUING_AUTHORITY = "driversLicense_issuingAuthority"
    const val DRIVERS_LICENSE_LICENSE_CLASS = "driversLicense_licenseClass"

    // Passport
    const val PASSPORT_SURNAME = "passport_surname"
    const val PASSPORT_GIVEN_NAME = "passport_givenName"
    const val PASSPORT_DATE_OF_BIRTH = "passport_dateOfBirth"
    const val PASSPORT_SEX = "passport_sex"
    const val PASSPORT_BIRTH_PLACE = "passport_birthPlace"
    const val PASSPORT_NATIONALITY = "passport_nationality"
    const val PASSPORT_ISSUING_COUNTRY = "passport_issuingCountry"
    const val PASSPORT_PASSPORT_NUMBER = "passport_passportNumber"
    const val PASSPORT_PASSPORT_TYPE = "passport_passportType"
    const val PASSPORT_NATIONAL_IDENTIFICATION_NUMBER = "passport_nationalIdentificationNumber"
    const val PASSPORT_ISSUING_AUTHORITY = "passport_issuingAuthority"
    const val PASSPORT_ISSUE_DATE = "passport_issueDate"
    const val PASSPORT_EXPIRATION_DATE = "passport_expirationDate"

    // GPG Key
    const val GPG_PRIVATE_KEY_ARMORED = "gpg_privateKeyArmored"
    const val GPG_PUBLIC_KEY_ARMORED = "gpg_publicKeyArmored"
    const val GPG_FINGERPRINT = "gpg_fingerprint"

    // Environment
    const val ENVIRONMENT_JSON = "environment_json"
}

/**
 * Reads the Keyguard soft-trash timestamp persisted on a KeePass entry as the
 * reserved [KeePassFieldKey.SOFT_DELETED_DATE] field. Returns null when the
 * field is absent or unparseable. Shared by [KeePassCipherCodec] (decode) and
 * the coordinator's cipher extraction so both interpret the field identically.
 */
internal fun readSoftDeletedDate(entry: Entry): Instant? =
    entry.fields[KeePassFieldKey.SOFT_DELETED_DATE]?.content?.let(Instant::parseOrNull)

/**
 * When the entry last changed, or [now] for an entry that does not say.
 * Shared by the coordinator's cipher extraction and the KeePass import.
 */
internal fun readRevisionDate(entry: Entry, now: Instant): Instant =
    (entry.times?.lastModificationTime ?: entry.times?.creationTime)
        ?.takeIf { it.toEpochMilliseconds() != 0L }
        ?: now

/**
 * The group the database moves deleted entries to, or `null` if it keeps
 * no recycle bin.
 */
internal fun readRecycleBinUuid(database: KeePassDatabase): Uuid? =
    database.content.meta.recycleBinUuid
        ?.takeIf { database.content.meta.recycleBinEnabled }
