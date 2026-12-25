package com.artemchep.keyguard.provider.bitwarden.mapper

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.cipherlink.canonicalizeCipherLinkIds
import com.artemchep.keyguard.common.service.gpgagent.isCanonical
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.hasPendingAttachmentMutations
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFormat
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenEnvironmentFieldCodec
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenPasskeyFieldCodec
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenTransportFields

suspend fun BitwardenCipher.toDomain(
    getPasswordStrength: GetPasswordStrength,
    revision: Long = 0L,
    isKeptCopy: Boolean = false,
): DSecret {
    val type = domainType()
    val ignoredAlerts = ignoredAlerts
        .map { (key, value) ->
            val k = key.toDomain()
            val v = value.createdAt
            k to v
        }
        .toMap()
    return DSecret(
        id = cipherId,
        accountId = accountId,
        folderId = folderId,
        organizationId = organizationId,
        collectionIds = collectionIds,
        revisionDate = revisionDate,
        createdDate = createdDate,
        archivedDate = archivedDate,
        deletedDate = deletedDate,
        service = service,
        // common
        keyBase64 = keyBase64,
        customIcon = customIcon,
        iconImage = iconImage,
        name = name.orEmpty(),
        notes = notes.orEmpty(),
        favorite = favorite,
        reprompt = reprompt == BitwardenCipher.RepromptType.Password,
        synced = !service.deleted &&
                revisionDate == service.remote?.revisionDate &&
                deletedDate == service.remote.deletedDate &&
                !hasPendingAttachmentMutations(),
        ignoredAlerts = ignoredAlerts,
        uris = login?.uris.orEmpty().map(BitwardenCipher.Login.Uri::toDomain),
        links = canonicalizeCipherLinkIds(
            links.map(BitwardenCipher.Link::remoteCipherId),
        ).map(DSecret::Link),
        tags = tags.map(BitwardenCipher.Tag::toDomain),
        fields = fields.map(BitwardenCipher.Field::toDomain),
        attachments = attachments
            .mapNotNull { attachment ->
                when (attachment) {
                    is BitwardenCipher.Attachment.Remote -> {
                        val remoteCipherId = service.remote?.id
                            ?: return@mapNotNull null // must not happen
                        attachment.toDomain(remoteCipherId = remoteCipherId)
                    }

                    is BitwardenCipher.Attachment.Local -> attachment.toDomain()
                }
            },
        // types
        type = type,
        login = login?.toDomain(getPasswordStrength),
        card = card?.toDomain(),
        identity = identity?.toDomain(),
        sshKey = sshKey?.toDomain(),
        bankAccount = bankAccount?.toDomain(),
        driversLicense = driversLicense?.toDomain(),
        passport = passport?.toDomain(),
        gpgKey = gpgKey?.toDomain(),
        environment = environment?.toDomain(),
        // other
        passwordHistory = passwordHistory.map(BitwardenCipher.Login.PasswordHistory::toDomain),
        revision = revision,
        isKeptCopy = isKeptCopy,
    )
}

private fun BitwardenCipher.domainType(): DSecret.Type =
    if (type == BitwardenCipher.Type.SecureNote && gpgKey != null) {
        DSecret.Type.GpgKey
    } else {
        type.toDomain()
    }

fun BitwardenCipher.Type.toDomain(): DSecret.Type = when (this) {
    BitwardenCipher.Type.Login -> DSecret.Type.Login
    BitwardenCipher.Type.SecureNote -> DSecret.Type.SecureNote
    BitwardenCipher.Type.Card -> DSecret.Type.Card
    BitwardenCipher.Type.Identity -> DSecret.Type.Identity
    BitwardenCipher.Type.SshKey -> DSecret.Type.SshKey
    BitwardenCipher.Type.BankAccount -> DSecret.Type.BankAccount
    BitwardenCipher.Type.DriversLicense -> DSecret.Type.DriversLicense
    BitwardenCipher.Type.Passport -> DSecret.Type.Passport
    BitwardenCipher.Type.GpgKey -> DSecret.Type.GpgKey
    BitwardenCipher.Type.Environment -> DSecret.Type.Environment
}

fun BitwardenCipher.Environment.toDomain(): EnvironmentPayload = when (document) {
    // Nothing is stored, so an edit can not lose data this version does not read.
    null -> EnvironmentDefinition().let { definition ->
        EnvironmentPayload.Decoded(definition, EnvironmentFormat.encode(definition), lossless = true)
    }

    else -> EnvironmentFormat.decode(document)
        ?: EnvironmentPayload.Unsupported(document = document)
}

fun BitwardenCipher.Environment.Companion.of(
    payload: EnvironmentPayload,
) = BitwardenCipher.Environment(document = payload.document)

/** The fields the environment is synced as, for exports in the Bitwarden format. */
fun EnvironmentPayload.toTransportFields(): List<DSecret.Field> =
    BitwardenEnvironmentFieldCodec.encode(BitwardenCipher.Environment.of(this))
        .map(BitwardenCipher.Field::toDomain)

private fun DSecret.tagsWithoutFields(): List<String> {
    if (tags.isEmpty()) return emptyList()

    val missing = tags.filterTo(linkedSetOf(), String::isNotBlank)
    for (field in fields) {
        if (field.name == BitwardenTransportFields.TAG_FIELD_NAME &&
            field.type == DSecret.Field.Type.Text && field.linkedId == null
        ) {
            missing.remove(field.value)
        }
    }
    return missing.toList()
}

/** Keyguard's own data of the item, as it travels in custom fields. */
internal fun DSecret.toTransportPayload(
    includeTagFields: Boolean,
) = BitwardenTransportFields.Payload(
    customIcon = customIcon,
    iconPng = iconImage?.png,
    // Bitwarden ignores the JSON tags array. Keep any existing Tag fields in place.
    tags = if (includeTagFields) tagsWithoutFields() else emptyList(),
    environment = environment?.let(BitwardenCipher.Environment::of),
    // Local metadata alone must not cause the encoder to replace user fields.
    gpgKey = gpgKey?.let { key ->
        BitwardenCipher.GpgKey(
            privateKeyArmored = key.privateKeyArmored,
            publicKeyArmored = key.publicKeyArmored,
            fingerprint = key.fingerprint,
        )
    },
    bookmarks = sshKey?.bookmarks.orEmpty().map { bookmark ->
        BitwardenCipher.SshKey.Bookmark(name = bookmark.name, url = bookmark.url)
    },
    certificate = sshKey?.certificate,
    passkeys = login?.fido2Credentials
        .orEmpty()
        .map { credential ->
            BitwardenPasskeyFieldCodec.Secrets(
                credentialId = credential.credentialId,
                prfSecret = credential.prfSecret,
                prfSecretWithoutUv = credential.prfSecretWithoutUv,
            )
        },
    links = links.map(DSecret.Link::remoteCipherId),
)

internal fun DSecret.Type.toBitwardenTypeOrNull(): BitwardenCipher.Type? = when (this) {
    DSecret.Type.Login -> BitwardenCipher.Type.Login
    DSecret.Type.SecureNote -> BitwardenCipher.Type.SecureNote
    DSecret.Type.Card -> BitwardenCipher.Type.Card
    DSecret.Type.Identity -> BitwardenCipher.Type.Identity
    DSecret.Type.SshKey -> BitwardenCipher.Type.SshKey
    DSecret.Type.BankAccount -> BitwardenCipher.Type.BankAccount
    DSecret.Type.DriversLicense -> BitwardenCipher.Type.DriversLicense
    DSecret.Type.Passport -> BitwardenCipher.Type.Passport
    DSecret.Type.GpgKey -> BitwardenCipher.Type.GpgKey
    DSecret.Type.Environment -> BitwardenCipher.Type.Environment
    DSecret.Type.None -> null
}

fun BitwardenCipher.Login.Uri.toDomain() = DSecret.Uri(
    uri = uri.orEmpty(),
    match = match?.toDomain(),
    signatures = signatures.map(BitwardenCipher.Login.Uri.Signature::toDomain),
    elementId = elementId,
)

fun BitwardenCipher.Login.Uri.Signature.toDomain() = DSecret.Uri.Signature(
    certFingerprintSha256 = certFingerprintSha256,
)

fun BitwardenCipher.IgnoreAlertType.toDomain() = when (this) {
    BitwardenCipher.IgnoreAlertType.REUSED_PASSWORD -> DWatchtowerAlertType.REUSED_PASSWORD
    BitwardenCipher.IgnoreAlertType.PWNED_PASSWORD -> DWatchtowerAlertType.PWNED_PASSWORD
    BitwardenCipher.IgnoreAlertType.PWNED_WEBSITE -> DWatchtowerAlertType.PWNED_WEBSITE
    BitwardenCipher.IgnoreAlertType.UNSECURE_WEBSITE -> DWatchtowerAlertType.UNSECURE_WEBSITE
    BitwardenCipher.IgnoreAlertType.TWO_FA_WEBSITE -> DWatchtowerAlertType.TWO_FA_WEBSITE
    BitwardenCipher.IgnoreAlertType.TWO_FA_UNUSABLE -> DWatchtowerAlertType.TWO_FA_UNUSABLE
    BitwardenCipher.IgnoreAlertType.PASSKEY_WEBSITE -> DWatchtowerAlertType.PASSKEY_WEBSITE
    BitwardenCipher.IgnoreAlertType.DUPLICATE -> DWatchtowerAlertType.DUPLICATE
    BitwardenCipher.IgnoreAlertType.DUPLICATE_URIS -> DWatchtowerAlertType.DUPLICATE_URIS
    BitwardenCipher.IgnoreAlertType.BROAD_URIS -> DWatchtowerAlertType.BROAD_URIS
    BitwardenCipher.IgnoreAlertType.INCOMPLETE -> DWatchtowerAlertType.INCOMPLETE
    BitwardenCipher.IgnoreAlertType.EXPIRING -> DWatchtowerAlertType.EXPIRING
    BitwardenCipher.IgnoreAlertType.WEAK_SSH_KEY -> DWatchtowerAlertType.WEAK_SSH_KEY
    BitwardenCipher.IgnoreAlertType.SSH_CERTIFICATE_UNUSABLE -> DWatchtowerAlertType.SSH_CERTIFICATE_UNUSABLE
    BitwardenCipher.IgnoreAlertType.GPG_KEY_UNUSABLE -> DWatchtowerAlertType.GPG_KEY_UNUSABLE
    BitwardenCipher.IgnoreAlertType.WEAK_GPG_KEY -> DWatchtowerAlertType.WEAK_GPG_KEY
    BitwardenCipher.IgnoreAlertType.GPG_KEY_PUBLISHING -> DWatchtowerAlertType.GPG_KEY_PUBLISHING
}

fun BitwardenCipher.Login.Uri.MatchType.toDomain() = when (this) {
    BitwardenCipher.Login.Uri.MatchType.Domain -> DSecret.Uri.MatchType.Domain
    BitwardenCipher.Login.Uri.MatchType.Host -> DSecret.Uri.MatchType.Host
    BitwardenCipher.Login.Uri.MatchType.StartsWith -> DSecret.Uri.MatchType.StartsWith
    BitwardenCipher.Login.Uri.MatchType.Exact -> DSecret.Uri.MatchType.Exact
    BitwardenCipher.Login.Uri.MatchType.RegularExpression -> DSecret.Uri.MatchType.RegularExpression
    BitwardenCipher.Login.Uri.MatchType.Never -> DSecret.Uri.MatchType.Never
}

fun BitwardenCipher.Tag.toDomain() = name

fun BitwardenCipher.Field.toDomain() = DSecret.Field(
    name = name,
    value = value,
    type = type.toDomain(),
    linkedId = linkedId?.toDomain(),
    elementId = elementId,
)

fun BitwardenCipher.Field.Type.toDomain() = when (this) {
    BitwardenCipher.Field.Type.Boolean -> DSecret.Field.Type.Boolean
    BitwardenCipher.Field.Type.Text -> DSecret.Field.Type.Text
    BitwardenCipher.Field.Type.Hidden -> DSecret.Field.Type.Hidden
    BitwardenCipher.Field.Type.Linked -> DSecret.Field.Type.Linked
}

fun BitwardenCipher.Field.LinkedId.toDomain() = when (this) {
    BitwardenCipher.Field.LinkedId.Login_Username -> DSecret.Field.LinkedId.Login_Username
    BitwardenCipher.Field.LinkedId.Login_Password -> DSecret.Field.LinkedId.Login_Password
    BitwardenCipher.Field.LinkedId.Card_CardholderName -> DSecret.Field.LinkedId.Card_CardholderName
    BitwardenCipher.Field.LinkedId.Card_ExpMonth -> DSecret.Field.LinkedId.Card_ExpMonth
    BitwardenCipher.Field.LinkedId.Card_ExpYear -> DSecret.Field.LinkedId.Card_ExpYear
    BitwardenCipher.Field.LinkedId.Card_Code -> DSecret.Field.LinkedId.Card_Code
    BitwardenCipher.Field.LinkedId.Card_Brand -> DSecret.Field.LinkedId.Card_Brand
    BitwardenCipher.Field.LinkedId.Card_Number -> DSecret.Field.LinkedId.Card_Number
    BitwardenCipher.Field.LinkedId.Identity_Title -> DSecret.Field.LinkedId.Identity_Title
    BitwardenCipher.Field.LinkedId.Identity_MiddleName -> DSecret.Field.LinkedId.Identity_MiddleName
    BitwardenCipher.Field.LinkedId.Identity_Address1 -> DSecret.Field.LinkedId.Identity_Address1
    BitwardenCipher.Field.LinkedId.Identity_Address2 -> DSecret.Field.LinkedId.Identity_Address2
    BitwardenCipher.Field.LinkedId.Identity_Address3 -> DSecret.Field.LinkedId.Identity_Address3
    BitwardenCipher.Field.LinkedId.Identity_City -> DSecret.Field.LinkedId.Identity_City
    BitwardenCipher.Field.LinkedId.Identity_State -> DSecret.Field.LinkedId.Identity_State
    BitwardenCipher.Field.LinkedId.Identity_PostalCode -> DSecret.Field.LinkedId.Identity_PostalCode
    BitwardenCipher.Field.LinkedId.Identity_Country -> DSecret.Field.LinkedId.Identity_Country
    BitwardenCipher.Field.LinkedId.Identity_Company -> DSecret.Field.LinkedId.Identity_Company
    BitwardenCipher.Field.LinkedId.Identity_Email -> DSecret.Field.LinkedId.Identity_Email
    BitwardenCipher.Field.LinkedId.Identity_Phone -> DSecret.Field.LinkedId.Identity_Phone
    BitwardenCipher.Field.LinkedId.Identity_Ssn -> DSecret.Field.LinkedId.Identity_Ssn
    BitwardenCipher.Field.LinkedId.Identity_Username -> DSecret.Field.LinkedId.Identity_Username
    BitwardenCipher.Field.LinkedId.Identity_PassportNumber -> DSecret.Field.LinkedId.Identity_PassportNumber
    BitwardenCipher.Field.LinkedId.Identity_LicenseNumber -> DSecret.Field.LinkedId.Identity_LicenseNumber
    BitwardenCipher.Field.LinkedId.Identity_FirstName -> DSecret.Field.LinkedId.Identity_FirstName
    BitwardenCipher.Field.LinkedId.Identity_LastName -> DSecret.Field.LinkedId.Identity_LastName
    BitwardenCipher.Field.LinkedId.Identity_FullName -> DSecret.Field.LinkedId.Identity_FullName
}

/**
 * The inverse of [BitwardenCipher.Field.toDomain], without the element's id: what it makes
 * leaves the vault.
 */
internal fun DSecret.Field.toBitwardenField() = BitwardenCipher.Field(
    name = name,
    value = value,
    linkedId = linkedId?.let(BitwardenCipher.Field.LinkedId::of),
    type = when (type) {
        DSecret.Field.Type.Text -> BitwardenCipher.Field.Type.Text
        DSecret.Field.Type.Hidden -> BitwardenCipher.Field.Type.Hidden
        DSecret.Field.Type.Boolean -> BitwardenCipher.Field.Type.Boolean
        DSecret.Field.Type.Linked -> BitwardenCipher.Field.Type.Linked
    },
)

internal fun BitwardenCipher.Field.LinkedId.Companion.of(
    linkedId: DSecret.Field.LinkedId,
) = when (linkedId) {
    DSecret.Field.LinkedId.Login_Username -> BitwardenCipher.Field.LinkedId.Login_Username
    DSecret.Field.LinkedId.Login_Password -> BitwardenCipher.Field.LinkedId.Login_Password
    DSecret.Field.LinkedId.Card_CardholderName -> BitwardenCipher.Field.LinkedId.Card_CardholderName
    DSecret.Field.LinkedId.Card_ExpMonth -> BitwardenCipher.Field.LinkedId.Card_ExpMonth
    DSecret.Field.LinkedId.Card_ExpYear -> BitwardenCipher.Field.LinkedId.Card_ExpYear
    DSecret.Field.LinkedId.Card_Code -> BitwardenCipher.Field.LinkedId.Card_Code
    DSecret.Field.LinkedId.Card_Brand -> BitwardenCipher.Field.LinkedId.Card_Brand
    DSecret.Field.LinkedId.Card_Number -> BitwardenCipher.Field.LinkedId.Card_Number
    DSecret.Field.LinkedId.Identity_Title -> BitwardenCipher.Field.LinkedId.Identity_Title
    DSecret.Field.LinkedId.Identity_MiddleName -> BitwardenCipher.Field.LinkedId.Identity_MiddleName
    DSecret.Field.LinkedId.Identity_Address1 -> BitwardenCipher.Field.LinkedId.Identity_Address1
    DSecret.Field.LinkedId.Identity_Address2 -> BitwardenCipher.Field.LinkedId.Identity_Address2
    DSecret.Field.LinkedId.Identity_Address3 -> BitwardenCipher.Field.LinkedId.Identity_Address3
    DSecret.Field.LinkedId.Identity_City -> BitwardenCipher.Field.LinkedId.Identity_City
    DSecret.Field.LinkedId.Identity_State -> BitwardenCipher.Field.LinkedId.Identity_State
    DSecret.Field.LinkedId.Identity_PostalCode -> BitwardenCipher.Field.LinkedId.Identity_PostalCode
    DSecret.Field.LinkedId.Identity_Country -> BitwardenCipher.Field.LinkedId.Identity_Country
    DSecret.Field.LinkedId.Identity_Company -> BitwardenCipher.Field.LinkedId.Identity_Company
    DSecret.Field.LinkedId.Identity_Email -> BitwardenCipher.Field.LinkedId.Identity_Email
    DSecret.Field.LinkedId.Identity_Phone -> BitwardenCipher.Field.LinkedId.Identity_Phone
    DSecret.Field.LinkedId.Identity_Ssn -> BitwardenCipher.Field.LinkedId.Identity_Ssn
    DSecret.Field.LinkedId.Identity_Username -> BitwardenCipher.Field.LinkedId.Identity_Username
    DSecret.Field.LinkedId.Identity_PassportNumber -> BitwardenCipher.Field.LinkedId.Identity_PassportNumber
    DSecret.Field.LinkedId.Identity_LicenseNumber -> BitwardenCipher.Field.LinkedId.Identity_LicenseNumber
    DSecret.Field.LinkedId.Identity_FirstName -> BitwardenCipher.Field.LinkedId.Identity_FirstName
    DSecret.Field.LinkedId.Identity_LastName -> BitwardenCipher.Field.LinkedId.Identity_LastName
    DSecret.Field.LinkedId.Identity_FullName -> BitwardenCipher.Field.LinkedId.Identity_FullName
}

fun BitwardenCipher.Attachment.Remote.toDomain(
    remoteCipherId: String,
) = DSecret.Attachment.Remote(
    id = id,
    remoteCipherId = remoteCipherId,
    url = url,
    fileName = fileName,
    keyBase64 = keyBase64,
    size = size,
)

fun BitwardenCipher.Attachment.Local.toDomain() = DSecret.Attachment.Local(
    id = id,
    url = url,
    fileName = fileName,
    size = size,
    keyBase64 = keyBase64,
)

suspend fun BitwardenCipher.Login.toDomain(
    getPasswordStrength: GetPasswordStrength,
): DSecret.Login {
    val totpRaw = totp
        ?.takeIf { it.isNotBlank() }
    val totp = totpRaw
        ?.let { raw ->
            TotpToken
                .parse(raw)
                .map { token ->
                    DSecret.Login.Totp(
                        raw = raw,
                        token = token,
                    )
                }
                .getOrNull()
        }
    return DSecret.Login(
        username = username,
        password = password,
        passwordStrength = passwordStrength?.toDomain() ?: password?.let {
            getPasswordStrength(it).attempt().bind().getOrNull()
        },
        passwordRevisionDate = passwordRevisionDate,
        totp = totp,
        // Keep the value we can not parse, so that editing
        // the item does not remove it.
        totpUnsupported = totpRaw
            .takeIf { totp == null },
        fido2Credentials = fido2Credentials
            .map { credentials ->
                credentials.toDomain()
            },
    )
}

fun BitwardenCipher.Login.Fido2Credentials.toDomain() = kotlin.run {
    val counter = counter
        .toIntOrNull()
    val discoverable = discoverable.toBoolean()
    DSecret.Login.Fido2Credentials(
        credentialId = credentialId
            // It should never be empty, as it doesn't really make sense.
            // An empty credential ID should not be accepted by the server.
            .orEmpty(),
        keyType = keyType,
        keyAlgorithm = keyAlgorithm,
        keyCurve = keyCurve,
        keyValue = keyValue,
        rpId = rpId,
        rpName = rpName,
        counter = counter,
        userHandle = userHandle,
        userName = userName,
        userDisplayName = userDisplayName,
        discoverable = discoverable,
        creationDate = creationDate,
        prfSecret = prfSecret,
        prfSecretWithoutUv = prfSecretWithoutUv,
        elementId = elementId,
    )
}

fun BitwardenCipher.Login.PasswordHistory.toDomain() = DSecret.Login.PasswordHistory(
    password = password,
    // Bitwarden forces us to have a last used date for
    // the password history item. The ones that had it as
    // null will end up converted to the zero Unix timestamp.
    lastUsedDate = lastUsedDate
        ?.takeUnless { it.epochSeconds == 0L },
    elementId = elementId,
)

fun BitwardenCipher.Login.PasswordStrength.toDomain() = PasswordStrength(
    crackTimeSeconds = crackTimeSeconds,
    version = version,
)

fun BitwardenCipher.Card.toDomain() = DSecret.Card(
    cardholderName = cardholderName.oh(),
    brand = brand.oh(),
    number = number.oh(),
    expMonth = expMonth.oh(),
    expYear = expYear.oh(),
    code = code.oh(),
)

fun BitwardenCipher.Identity.toDomain() = DSecret.Identity(
    title = title.oh(),
    firstName = firstName.oh(),
    middleName = middleName.oh(),
    lastName = lastName.oh(),
    address1 = address1.oh(),
    address2 = address2.oh(),
    address3 = address3.oh(),
    city = city.oh(),
    state = state.oh(),
    postalCode = postalCode.oh(),
    country = country.oh(),
    company = company.oh(),
    email = email.oh(),
    phone = phone.oh(),
    ssn = ssn.oh(),
    username = username.oh(),
    passportNumber = passportNumber.oh(),
    licenseNumber = licenseNumber.oh(),
)

fun BitwardenCipher.SshKey.toDomain() = DSecret.SshKey(
    privateKey = privateKey.oh(),
    publicKey = publicKey.oh(),
    fingerprint = fingerprint.oh(),
    certificate = certificate.oh(),
    bookmarks = bookmarks
        .map { bookmark ->
            DSecret.SshKey.Bookmark(
                name = bookmark.name,
                url = bookmark.url,
            )
        },
)

fun BitwardenCipher.BankAccount.toDomain() = DSecret.BankAccount(
    bankName = bankName.oh(),
    nameOnAccount = nameOnAccount.oh(),
    accountType = accountType.oh(),
    accountNumber = accountNumber.oh(),
    routingNumber = routingNumber.oh(),
    branchNumber = branchNumber.oh(),
    pin = pin.oh(),
    swiftCode = swiftCode.oh(),
    iban = iban.oh(),
    bankContactPhone = bankContactPhone.oh(),
)

fun BitwardenCipher.DriversLicense.toDomain() = DSecret.DriversLicense(
    firstName = firstName.oh(),
    middleName = middleName.oh(),
    lastName = lastName.oh(),
    dateOfBirth = dateOfBirth.oh(),
    licenseNumber = licenseNumber.oh(),
    issuingCountry = issuingCountry.oh(),
    issuingState = issuingState.oh(),
    issueDate = issueDate.oh(),
    expirationDate = expirationDate.oh(),
    issuingAuthority = issuingAuthority.oh(),
    licenseClass = licenseClass.oh(),
)

fun BitwardenCipher.Passport.toDomain() = DSecret.Passport(
    surname = surname.oh(),
    givenName = givenName.oh(),
    dateOfBirth = dateOfBirth.oh(),
    sex = sex.oh(),
    birthPlace = birthPlace.oh(),
    nationality = nationality.oh(),
    issuingCountry = issuingCountry.oh(),
    passportNumber = passportNumber.oh(),
    passportType = passportType.oh(),
    nationalIdentificationNumber = nationalIdentificationNumber.oh(),
    issuingAuthority = issuingAuthority.oh(),
    issueDate = issueDate.oh(),
    expirationDate = expirationDate.oh(),
)

fun BitwardenCipher.GpgKey.toDomain() = DSecret.GpgKey(
    privateKeyArmored = privateKeyArmored.oh(),
    publicKeyArmored = publicKeyArmored.oh(),
    fingerprint = fingerprint.oh(),
    metadata = metadata?.takeIf { it.isCanonical },
)

private fun String?.oh() = this?.takeIf { it.isNotBlank() }
