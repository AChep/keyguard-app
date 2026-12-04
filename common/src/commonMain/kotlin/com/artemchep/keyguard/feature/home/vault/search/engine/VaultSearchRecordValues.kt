package com.artemchep.keyguard.feature.home.vault.search.engine

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.VaultTextField

/**
 * The searchable values of the records of [source], by the field of
 * their qualifier. The records are the bank account, the driver's license
 * and the passport; one without a searchable value is left out.
 */
internal fun recordColdFieldValues(
    source: DSecret,
): Map<VaultTextField, List<String>> = buildMap {
    bankAccountColdValues(source)
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.BankAccount, it) }

    driversLicenseColdValues(source)
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.DriversLicense, it) }

    passportColdValues(source)
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.Passport, it) }
}

/**
 * The searchable values of the bank account of [source]. The PIN is never
 * searchable, the concealed values are not while the item asks to confirm
 * the access.
 */
private fun bankAccountColdValues(
    source: DSecret,
): List<String> {
    val bankAccount = source.bankAccount
        ?: return emptyList()
    return listOfNotNull(
        bankAccount.bankName,
        bankAccount.nameOnAccount,
        bankAccount.routingNumber,
        bankAccount.branchNumber,
        bankAccount.swiftCode.takeUnless { source.reprompt },
        bankAccount.accountNumber.takeUnless { source.reprompt },
        bankAccount.iban.takeUnless { source.reprompt },
    ).filter(String::isNotBlank)
}

/**
 * The searchable values of the driver's license of [source]. The dates are
 * never searchable, the license number is not while the item asks to confirm
 * the access.
 */
private fun driversLicenseColdValues(
    source: DSecret,
): List<String> {
    val driversLicense = source.driversLicense
        ?: return emptyList()
    return listOfNotNull(
        driversLicense.firstName,
        driversLicense.middleName,
        driversLicense.lastName,
        driversLicense.issuingCountry,
        driversLicense.issuingState,
        driversLicense.issuingAuthority,
        driversLicense.licenseClass,
        driversLicense.licenseNumber.takeUnless { source.reprompt },
    ).filter(String::isNotBlank)
}

/**
 * The searchable values of the passport of [source]. The dates are never
 * searchable, the passport and national ID numbers are not while the item
 * asks to confirm the access.
 */
private fun passportColdValues(
    source: DSecret,
): List<String> {
    val passport = source.passport
        ?: return emptyList()
    return listOfNotNull(
        passport.givenName,
        passport.surname,
        passport.sex,
        passport.birthPlace,
        passport.nationality,
        passport.passportType,
        passport.issuingCountry,
        passport.issuingAuthority,
        passport.passportNumber.takeUnless { source.reprompt },
        passport.nationalIdentificationNumber.takeUnless { source.reprompt },
    ).filter(String::isNotBlank)
}

/**
 * The values of the records of [source] that its search fingerprint
 * covers, see [searchFingerprint].
 */
internal fun recordSearchParts(
    source: DSecret,
): List<String> = buildList {
    source.bankAccount?.let { bankAccount ->
        add(bankAccount.bankName.orEmpty())
        add(bankAccount.nameOnAccount.orEmpty())
        add(bankAccount.routingNumber.orEmpty())
        add(bankAccount.branchNumber.orEmpty())
        add(bankAccount.swiftCode.orEmpty())
        add(bankAccount.accountNumber.orEmpty())
        add(bankAccount.iban.orEmpty())
        add(bankAccount.bankContactPhone.orEmpty())
    }
    source.driversLicense?.let { driversLicense ->
        add(driversLicense.firstName.orEmpty())
        add(driversLicense.middleName.orEmpty())
        add(driversLicense.lastName.orEmpty())
        add(driversLicense.issuingCountry.orEmpty())
        add(driversLicense.issuingState.orEmpty())
        add(driversLicense.issuingAuthority.orEmpty())
        add(driversLicense.licenseClass.orEmpty())
        add(driversLicense.licenseNumber.orEmpty())
    }
    source.passport?.let { passport ->
        add(passport.givenName.orEmpty())
        add(passport.surname.orEmpty())
        add(passport.sex.orEmpty())
        add(passport.birthPlace.orEmpty())
        add(passport.nationality.orEmpty())
        add(passport.passportType.orEmpty())
        add(passport.issuingCountry.orEmpty())
        add(passport.issuingAuthority.orEmpty())
        add(passport.passportNumber.orEmpty())
        add(passport.nationalIdentificationNumber.orEmpty())
    }
}
