package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.entity.AttachmentEntity
import com.artemchep.keyguard.provider.bitwarden.entity.BankAccountEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CardEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherDataEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.DriversLicenseEntity
import com.artemchep.keyguard.provider.bitwarden.entity.IdentityEntity
import com.artemchep.keyguard.provider.bitwarden.entity.LoginEntity
import com.artemchep.keyguard.provider.bitwarden.entity.PassportEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SecureNoteEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SealedCipherDataEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SecureNoteTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SshKeyEntity
import com.artemchep.keyguard.provider.bitwarden.entity.domain

fun BitwardenCipher.Companion.encrypted(
    accountId: String,
    cipherId: String,
    folderId: String?,
    entity: CipherEntity,
) = kotlin.run {
    val data = entity.data as? CipherDataEntity
    // A sealed item has no content outside of its document: whatever its
    // top-level arguments hold is not read.
    val legacy = entity.takeUnless { it.data is SealedCipherDataEntity }

    // Get the fields from the data object if that does exist, otherwise
    // get it from the legacy top-level arguments.
    val fields = if (data != null) {
        data.fields.orEmpty()
    } else legacy?.fields.orEmpty()
    val passwordHistory = if (data != null) {
        data.passwordHistory.orEmpty()
    } else legacy?.passwordHistory.orEmpty()
    val login = if (data != null && entity.type == CipherTypeEntity.Login) {
        data.toLoginEntity()
    } else legacy?.login
    val secureNote = if (data != null && entity.type == CipherTypeEntity.SecureNote) {
        data.toSecureNoteEntity()
    } else legacy?.secureNote
    val card = if (data != null && entity.type == CipherTypeEntity.Card) {
        data.toCardEntity()
    } else legacy?.card
    val identity = if (data != null && entity.type == CipherTypeEntity.Identity) {
        data.toIdentityEntity()
    } else legacy?.identity
    val sshKey = if (data != null && entity.type == CipherTypeEntity.SshKey) {
        data.toSshKeyEntity()
    } else legacy?.sshKey
    val bankAccount = if (data != null && entity.type == CipherTypeEntity.BankAccount) {
        data.toBankAccountEntity()
    } else legacy?.bankAccount
    val driversLicense = if (data != null && entity.type == CipherTypeEntity.DriversLicense) {
        data.toDriversLicenseEntity()
    } else legacy?.driversLicense
    val passport = if (data != null && entity.type == CipherTypeEntity.Passport) {
        data.toPassportEntity()
    } else legacy?.passport

    val service = BitwardenService(
        remote = BitwardenService.Remote(
            id = entity.id,
            revisionDate = entity.revisionDate,
            deletedDate = entity.deletedDate,
        ),
        deleted = false,
        version = BitwardenService.VERSION,
    )
    BitwardenCipher(
        accountId = accountId,
        cipherId = cipherId,
        folderId = folderId,
        organizationId = entity.organizationId,
        collectionIds = entity.collectionIds?.toSet().orEmpty(),
        createdDate = entity.creationDate,
        revisionDate = entity.revisionDate,
        archivedDate = entity.archivedDate,
        deletedDate = entity.deletedDate,
        keyBase64 = entity.key,
        // service fields
        service = service,
        // common
        name = if (data != null) data.name else legacy?.name,
        notes = if (data != null) data.notes else legacy?.notes,
        favorite = entity.favorite,
        fields = fields
            .map {
                val type = it.type.domain()
                val linkedId = it.linkedId?.domain()
                BitwardenCipher.Field(
                    name = it.name,
                    value = it.value,
                    type = type,
                    linkedId = linkedId,
                )
            },
        attachments = entity.attachments
            .orEmpty()
            .map { attachment ->
                BitwardenCipher.Attachment.encrypted(
                    attachment = attachment,
                )
            },
        // types
        type = entity.type.domain(),
        reprompt = entity.reprompt.domain(),
        login = login
            ?.run {
                BitwardenCipher.Login(
                    username = username,
                    password = password,
                    passwordRevisionDate = passwordRevisionDate,
                    totp = totp,
                    uris = uris
                        .orEmpty()
                        .map {
                            val match = it.match?.domain()
                            BitwardenCipher.Login.Uri(
                                uri = it.uri,
                                uriChecksumBase64 = it.uriChecksum,
                                match = match,
                            )
                        },
                    fido2Credentials = fido2Credentials
                        .orEmpty()
                        .map {
                            BitwardenCipher.Login.Fido2Credentials(
                                credentialId = it.credentialId,
                                keyType = it.keyType,
                                keyAlgorithm = it.keyAlgorithm,
                                keyCurve = it.keyCurve,
                                keyValue = it.keyValue,
                                rpId = it.rpId,
                                rpName = it.rpName,
                                counter = it.counter,
                                userHandle = it.userHandle,
                                userName = it.userName,
                                userDisplayName = it.userDisplayName,
                                discoverable = it.discoverable,
                                creationDate = it.creationDate,
                            )
                        },
                )
            },
        secureNote = secureNote
            ?.run {
                BitwardenCipher.SecureNote(
                    type = type.domain(),
                )
            },
        card = card
            ?.run {
                BitwardenCipher.Card(
                    cardholderName = cardholderName,
                    brand = brand,
                    number = number,
                    expMonth = expMonth,
                    expYear = expYear,
                    code = code,
                )
            },
        identity = identity
            ?.run {
                BitwardenCipher.Identity(
                    title = title,
                    firstName = firstName,
                    middleName = middleName,
                    lastName = lastName,
                    address1 = address1,
                    address2 = address2,
                    address3 = address3,
                    city = city,
                    state = state,
                    postalCode = postalCode,
                    country = country,
                    company = company,
                    email = email,
                    phone = phone,
                    ssn = ssn,
                    username = username,
                    passportNumber = passportNumber,
                    licenseNumber = licenseNumber,
                )
            },
        sshKey = sshKey
            ?.run {
                BitwardenCipher.SshKey(
                    privateKey = privateKey,
                    publicKey = publicKey,
                    fingerprint = keyFingerprint,
                )
            },
        bankAccount = bankAccount
            ?.run {
                BitwardenCipher.BankAccount(
                    bankName = bankName,
                    nameOnAccount = nameOnAccount,
                    accountType = accountType,
                    accountNumber = accountNumber,
                    routingNumber = routingNumber,
                    branchNumber = branchNumber,
                    pin = pin,
                    swiftCode = swiftCode,
                    iban = iban,
                    bankContactPhone = bankContactPhone,
                )
            },
        driversLicense = driversLicense
            ?.run {
                BitwardenCipher.DriversLicense(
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
            },
        passport = passport
            ?.run {
                BitwardenCipher.Passport(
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
            },
        // other
        passwordHistory = passwordHistory
            .map {
                BitwardenCipher.Login.PasswordHistory(
                    password = it.password,
                    lastUsedDate = it.lastUsedDate,
                )
            },
    ).let {
        // Put remote into itself, since
        // we are creating it from remote
        // entity.
        it.copy(remoteEntity = it)
    }
}

fun BitwardenCipher.Attachment.Companion.encrypted(
    attachment: AttachmentEntity,
) = kotlin.run {
    BitwardenCipher.Attachment.Remote(
        id = attachment.id,
        url = attachment.url,
        fileName = attachment.fileName,
        keyBase64 = attachment.key,
        size = attachment.size.toLong(),
    )
}

private fun CipherDataEntity.toLoginEntity() = LoginEntity(
    uris = uris,
    username = username,
    password = password,
    passwordRevisionDate = passwordRevisionDate,
    totp = totp,
    fido2Credentials = fido2Credentials,
)

private fun CipherDataEntity.toSecureNoteEntity() = SecureNoteEntity(
    type = secureNoteType ?: SecureNoteTypeEntity.Generic,
)

private fun CipherDataEntity.toCardEntity() = CardEntity(
    cardholderName = cardholderName,
    brand = brand,
    number = number,
    expMonth = expMonth,
    expYear = expYear,
    code = code,
)

private fun CipherDataEntity.toIdentityEntity() = IdentityEntity(
    title = title,
    firstName = firstName,
    middleName = middleName,
    lastName = lastName,
    address1 = address1,
    address2 = address2,
    address3 = address3,
    city = city,
    state = state,
    postalCode = postalCode,
    country = country,
    company = company,
    email = email,
    phone = phone,
    ssn = ssn,
    username = username,
    passportNumber = passportNumber,
    licenseNumber = licenseNumber,
)

private fun CipherDataEntity.toSshKeyEntity() = SshKeyEntity(
    privateKey = privateKey,
    publicKey = publicKey,
    keyFingerprint = keyFingerprint,
)

private fun CipherDataEntity.toBankAccountEntity() = BankAccountEntity(
    bankName = bankName,
    nameOnAccount = nameOnAccount,
    accountType = accountType,
    accountNumber = accountNumber,
    routingNumber = routingNumber,
    branchNumber = branchNumber,
    pin = pin,
    swiftCode = swiftCode,
    iban = iban,
    bankContactPhone = bankContactPhone,
)

private fun CipherDataEntity.toDriversLicenseEntity() = DriversLicenseEntity(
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

private fun CipherDataEntity.toPassportEntity() = PassportEntity(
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
