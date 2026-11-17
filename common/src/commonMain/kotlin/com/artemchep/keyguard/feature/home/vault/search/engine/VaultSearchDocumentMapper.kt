package com.artemchep.keyguard.feature.home.vault.search.engine

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.feature.auth.common.util.ValidationEmail
import com.artemchep.keyguard.feature.auth.common.util.validateEmail
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.VaultTextField

internal fun hotFieldValues(
    source: DSecret,
): Map<VaultTextField, List<String>> = buildMap {
    put(VaultTextField.Title, listOf(source.name.trim()))

    source.uris
        .map(DSecret.Uri::uri)
        .filter(String::isNotBlank)
        .takeIf(List<String>::isNotEmpty)
        ?.let { urls ->
            put(VaultTextField.Url, urls)
        }

    buildList {
        source.uris
            .mapNotNull { extractUriHost(it.uri) }
            .filter(String::isNotBlank)
            .let(::addAll)
        source.login?.fido2Credentials
            .orEmpty()
            .map(DSecret.Login.Fido2Credentials::rpId)
            .filter(String::isNotBlank)
            .let(::addAll)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.Host, values)
            put(VaultTextField.PasskeyRpId, values)
        }

    buildList {
        listOfNotNull(
            source.identity?.firstName,
            source.identity?.middleName,
            source.identity?.lastName,
        )
            .filter(String::isNotBlank)
            .takeIf(List<String>::isNotEmpty)
            ?.joinToString(separator = " ")
            ?.let(::add)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.IdentityName, values)
        }

    buildList {
        source.identity?.phone
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
        source.bankAccount?.bankContactPhone
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.Phone, values)
        }

    buildList {
        source.card?.cardholderName
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.CardholderName, values)
        }

    buildList {
        source.card?.brand
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.CardBrand, values)
        }

    buildList {
        source.login?.fido2Credentials
            .orEmpty()
            .mapNotNull(DSecret.Login.Fido2Credentials::userDisplayName)
            .filter(String::isNotBlank)
            .let(::addAll)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.PasskeyDisplayName, values)
        }

    buildList {
        source.login?.username
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
        source.identity?.username
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.Username, values)
        }

    buildList {
        source.login?.username
            ?.takeIf { validateEmail(it) == ValidationEmail.OK }
            ?.let(::add)
        source.identity?.email
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.Email, values)
        }

    searchableCustomFieldNames(source)
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.FieldName, values)
        }

    source.attachments
        .map { attachment -> attachment.fileName() }
        .filter(String::isNotBlank)
        .takeIf(List<String>::isNotEmpty)
        ?.let { values ->
            put(VaultTextField.AttachmentName, values)
        }
}

internal fun searchableCustomFieldName(
    field: DSecret.Field,
): String? = when (field.type) {
    DSecret.Field.Type.Text,
    DSecret.Field.Type.Hidden,
    DSecret.Field.Type.Boolean,
        -> joinSearchParts(field.name)

    DSecret.Field.Type.Linked -> null
}

internal fun presentationCustomFieldName(
    field: DSecret.Field,
): String? = when (field.type) {
    DSecret.Field.Type.Text,
    DSecret.Field.Type.Hidden,
    DSecret.Field.Type.Boolean,
        -> joinSearchParts(field.name)

    DSecret.Field.Type.Linked -> null
}

internal fun searchableCustomFieldNames(
    source: DSecret,
): List<String> = source.fields
    .mapNotNull(::searchableCustomFieldName)
    .orEmpty() + (source.environment as? com.artemchep.keyguard.feature.environments.EnvironmentPayload.Decoded)
    ?.definition?.variables.orEmpty().map { it.name }.filter(String::isNotBlank)

internal fun searchableCustomFieldValue(
    field: DSecret.Field,
): String? = when (field.type) {
    DSecret.Field.Type.Text,
    DSecret.Field.Type.Hidden,
    DSecret.Field.Type.Boolean,
        -> joinSearchParts(field.value)

    DSecret.Field.Type.Linked -> null
}

internal data class SearchableCustomFieldMatch(
    val field: DSecret.Field,
    val name: String?,
    val value: String?,
)

internal fun findSearchableCustomFieldMatch(
    source: DSecret,
    raw: String,
): SearchableCustomFieldMatch? = source.fields
    .firstNotNullOfOrNull { field ->
        val name = searchableCustomFieldName(field)
        val value = searchableCustomFieldValue(field)
        if (name != raw && value != raw) {
            return@firstNotNullOfOrNull null
        }
        SearchableCustomFieldMatch(
            field = field,
            name = name,
            value = value,
        )
    }

internal fun coldFieldValues(
    source: DSecret,
): Map<VaultTextField, List<String>> = buildMap {
    source.notes
        .takeIf { it.isNotBlank() && !source.reprompt }
        ?.let { put(VaultTextField.Note, listOf(it)) }

    buildList {
        source.fields.forEach { field ->
            searchableCustomFieldName(field)?.let(::add)
            searchableCustomFieldValue(field)?.let(::add)
        }
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.Field, it) }

    buildList {
        source.sshKey?.privateKey
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
        source.sshKey?.publicKey
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
        source.sshKey?.fingerprint
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.Ssh, it) }

    buildList {
        source.gpgKey?.privateKeyArmored
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
        source.gpgKey?.publicKeyArmored
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
        source.gpgKey?.fingerprint
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
        source.gpgKey?.metadata?.certificates.orEmpty()
            .flatMap { it.components }
            .forEach { component ->
                component.fingerprint
                    .takeIf(String::isNotBlank)
                    ?.let(::add)
            }
    }
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.Gpg, it) }

    source.login?.password
        ?.takeIf { !source.reprompt && it.isNotBlank() }
        ?.let { put(VaultTextField.Password, listOf(it)) }

    source.card?.number
        ?.takeIf { !source.reprompt && it.isNotBlank() }
        ?.let { put(VaultTextField.CardNumber, listOf(it)) }

    bankAccountColdValues(source)
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.BankAccount, it) }

    driversLicenseColdValues(source)
        .takeIf(List<String>::isNotEmpty)
        ?.let { put(VaultTextField.DriversLicense, it) }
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

internal fun searchFingerprint(
    source: DSecret,
): Int {
    var hash = 1

    fun add(value: String) {
        hash = 31 * hash + value.hashCode()
    }

    add(source.id)
    add(source.accountId)
    add(source.folderId.orEmpty())
    add(source.organizationId.orEmpty())
    source.collectionIds.sorted().forEach(::add)
    add(source.revisionDate.toString())
    add(source.name)
    add(source.notes)
    add(source.favorite.toString())
    add(source.reprompt.toString())
    add(source.type.name)
    source.tags.forEach(::add)
    source.uris.forEach { uri ->
        add(uri.uri)
    }
    source.fields.forEach { field ->
        add(field.name.orEmpty())
        add(field.value.orEmpty())
        add(field.type.name)
        add(field.linkedId?.name.orEmpty())
    }
    add(source.attachments.size.toString())
    source.attachments.forEach { attachment ->
        add(attachment.fileName())
    }
    source.login?.let { login ->
        add(login.username.orEmpty())
        add(login.password.orEmpty())
        add(login.totp?.token?.toString().orEmpty())
        login.fido2Credentials.forEach { credential ->
            add(credential.credentialId)
            add(credential.rpId)
            add(credential.userName.orEmpty())
            add(credential.userDisplayName.orEmpty())
        }
    }
    source.card?.let { card ->
        add(card.cardholderName.orEmpty())
        add(card.brand.orEmpty())
        add(card.number.orEmpty())
        add(card.code.orEmpty())
        add(card.expMonth.orEmpty())
        add(card.expYear.orEmpty())
    }
    source.identity?.let { identity ->
        add(identity.title.orEmpty())
        add(identity.firstName.orEmpty())
        add(identity.middleName.orEmpty())
        add(identity.lastName.orEmpty())
        add(identity.address1.orEmpty())
        add(identity.address2.orEmpty())
        add(identity.address3.orEmpty())
        add(identity.city.orEmpty())
        add(identity.state.orEmpty())
        add(identity.postalCode.orEmpty())
        add(identity.country.orEmpty())
        add(identity.company.orEmpty())
        add(identity.email.orEmpty())
        add(identity.phone.orEmpty())
        add(identity.ssn.orEmpty())
        add(identity.username.orEmpty())
        add(identity.passportNumber.orEmpty())
        add(identity.licenseNumber.orEmpty())
    }
    source.sshKey?.let { sshKey ->
        add(sshKey.privateKey.orEmpty())
        add(sshKey.publicKey.orEmpty())
        add(sshKey.fingerprint.orEmpty())
    }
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
    source.gpgKey?.let { gpgKey ->
        add(gpgKey.privateKeyArmored.orEmpty())
        add(gpgKey.publicKeyArmored.orEmpty())
        add(gpgKey.fingerprint.orEmpty())
        gpgKey.metadata?.certificates.orEmpty()
            .flatMap { it.components }
            .forEach { component -> add(component.fingerprint) }
    }
    return hash
}

private fun joinSearchParts(
    vararg parts: String?,
): String? = parts.asList()
    .map(String?::orEmpty)
    .map(String::trim)
    .filter(String::isNotBlank)
    .takeIf(List<String>::isNotEmpty)
    ?.joinToString(separator = " ")
