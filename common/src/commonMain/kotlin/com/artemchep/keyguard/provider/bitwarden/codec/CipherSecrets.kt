package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.exception.DecodeException
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CborValue
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CipherBlob
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenPasskeyFieldCodec
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenTransportFields
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.transformKey
import com.artemchep.keyguard.provider.bitwarden.crypto.transformString
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import kotlin.jvm.JvmName

/**
 * Encrypts each member of a decrypted cipher apart, as an item that is not
 * sealed travels. Keyguard's own data moves into the custom fields first, see
 * [BitwardenTransportFields].
 *
 * [item] encrypts with the key of the item, [global] with the key of its
 * owner, which wraps the key of the item. The result has no remote entity.
 */
internal fun BitwardenCipher.encrypt(
    item: FieldCrypto,
    global: FieldCrypto,
): BitwardenCipher = encodeTransportFields()
    .copy(
        // The custom fields carry these now.
        environment = null,
        gpgKey = null,
        tags = emptyList(),
        links = emptyList(),
    )
    .transformSecrets(item, global)

/**
 * Decrypts each member of a cipher that is not sealed, then moves Keyguard's
 * own data out of the custom fields, see [encrypt]. The result has no remote
 * entity.
 */
internal fun BitwardenCipher.decrypt(
    item: FieldCrypto,
    global: FieldCrypto,
): BitwardenCipher {
    val itemCrypto = item.takeIf { keyBase64 != null }
    val decryptedAttachments = attachments.map { attachment ->
        when (attachment) {
            is BitwardenCipher.Attachment.Remote -> attachment.decryptMetadata(itemCrypto, global)
            is BitwardenCipher.Attachment.Local -> attachment
        }
    }
    return transformSecrets(item, global, decryptedAttachments).decodeTransportFields()
}

private fun BitwardenCipher.transformSecrets(
    item: FieldCrypto,
    global: FieldCrypto,
    transformedAttachments: List<BitwardenCipher.Attachment> = attachments.transform(item),
): BitwardenCipher = copy(
    // common
    keyBase64 = keyBase64?.let(global::transformKey),
    name = item.transformString(name),
    notes = item.transformString(notes),
    tags = tags.transform(item),
    fields = fields.transform(item),
    attachments = transformedAttachments,
    passwordHistory = passwordHistory.transform(item),
    remoteEntity = null,
    // types
    login = login?.transform(item),
    secureNote = secureNote?.transform(item),
    card = card?.transform(item),
    identity = identity?.transform(item),
    sshKey = sshKey?.transform(item),
    bankAccount = bankAccount?.transform(item),
    driversLicense = driversLicense?.transform(item),
    passport = passport?.transform(item),
)

/** The sealed document of a decrypted cipher, shaped as it goes on the wire. */
internal fun BitwardenCipher.toSealedDocument(): CborValue.Map =
    CipherBlob.build(encodeTransportFields())

/** Moves Keyguard's own data into the custom fields, see [BitwardenTransportFields]. */
private fun BitwardenCipher.encodeTransportFields(): BitwardenCipher {
    val encoded = BitwardenTransportFields.encode(
        type = type,
        fields = fields,
        payload = BitwardenTransportFields.Payload(
            customIcon = customIcon,
            iconPng = iconImage?.png,
            tags = tags.map(BitwardenCipher.Tag::name),
            environment = environment,
            gpgKey = gpgKey,
            bookmarks = sshKey?.bookmarks.orEmpty(),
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
            links = links.map(BitwardenCipher.Link::remoteCipherId),
        ),
    )
    return copy(
        fields = encoded.fields,
        iconImage = null,
        // The Bitwarden SSH key has no bookmarks or certificate fields.
        sshKey = sshKey?.copy(
            bookmarks = if (encoded.bookmarks) emptyList() else sshKey.bookmarks,
            certificate = if (encoded.certificate) null else sshKey.certificate,
        ),
        // The Bitwarden passkey has no PRF secret fields.
        login = if (encoded.passkeys) {
            login?.copy(
                fido2Credentials = login.fido2Credentials.map {
                    it.copy(
                        prfSecret = null,
                        prfSecretWithoutUv = null,
                    )
                },
            )
        } else {
            login
        },
    )
}

/** Moves Keyguard's own data out of the custom fields, see [BitwardenTransportFields]. */
internal fun BitwardenCipher.decodeTransportFields(): BitwardenCipher {
    val decoded = BitwardenTransportFields.decode(
        type = type,
        fields = fields,
        credentials = login?.fido2Credentials,
    )
    return copy(
        type = decoded.type,
        fields = decoded.fields,
        links = decoded.links.map(BitwardenCipher::Link),
        tags = decoded.tags.map(BitwardenCipher::Tag),
        iconImage = decoded.iconPng?.let { EntryImage(png = it) },
        customIcon = if (decoded.icon != null) decoded.customIcon else customIcon,
        environment = decoded.environment ?: environment,
        gpgKey = decoded.gpgKey ?: gpgKey,
        sshKey = if (decoded.certificate != null || decoded.bookmarks.isNotEmpty()) {
            (sshKey ?: BitwardenCipher.SshKey()).copy(
                certificate = decoded.certificate ?: sshKey?.certificate,
                bookmarks = decoded.bookmarks.ifEmpty { sshKey?.bookmarks.orEmpty() },
            )
        } else {
            sshKey
        },
        login = login?.withDecodedPasskeys(decoded.credentials),
    )
}

/** Apply the legacy curve default only after opening encrypted fields or a sealed item. */
private fun BitwardenCipher.Login.withDecodedPasskeys(
    decoded: List<BitwardenCipher.Login.Fido2Credentials>?,
): BitwardenCipher.Login {
    val credentials = decoded ?: fido2Credentials
    fun BitwardenCipher.Login.Fido2Credentials.legacyCurve() =
        PasskeyKeyProfile.legacyKeyCurve(keyAlgorithm, keyCurve)

    if (credentials.all { it.legacyCurve() == it.keyCurve }) {
        return if (decoded == null) this else copy(fido2Credentials = credentials)
    }
    return copy(fido2Credentials = credentials.map { it.copy(keyCurve = it.legacyCurve()) })
}

@JvmName("encryptListOfBitwardenCipherAttachment")
fun List<BitwardenCipher.Attachment>.transform(
    crypto: FieldCrypto,
) = map { item -> item.transform(crypto) }

fun BitwardenCipher.Attachment.transform(
    crypto: FieldCrypto,
) = when (this) {
    is BitwardenCipher.Attachment.Remote -> transform(crypto)
    is BitwardenCipher.Attachment.Local -> transform(crypto)
}

// An edit can introduce an item key before the server deletes an attachment.
// Its name and file key may still be encrypted together under the owner key.
internal fun BitwardenCipher.Attachment.Remote.decryptMetadata(
    item: FieldCrypto?,
    owner: FieldCrypto,
): BitwardenCipher.Attachment.Remote {
    if (item == null) return transform(owner)
    return try {
        transform(item)
    } catch (expected: DecodeException) {
        transform(owner)
    }
}

fun BitwardenCipher.Attachment.Remote.transform(
    crypto: FieldCrypto,
) = copy(
    fileName = crypto.transformString(fileName),
    keyBase64 = keyBase64?.let(crypto::transformKey),
)

@Suppress("UnusedParameter")
fun BitwardenCipher.Attachment.Local.transform(
    crypto: FieldCrypto,
) = this

@JvmName("encryptListOfBitwardenTagField")
fun List<BitwardenCipher.Tag>.transform(
    crypto: FieldCrypto,
) = map { item -> item.transform(crypto) }

fun BitwardenCipher.Tag.transform(
    crypto: FieldCrypto,
) = copy(
    name = crypto.transformString(name),
)

@JvmName("encryptListOfBitwardenCipherField")
fun List<BitwardenCipher.Field>.transform(
    crypto: FieldCrypto,
) = map { item -> item.transform(crypto) }

fun BitwardenCipher.Field.transform(
    crypto: FieldCrypto,
) = copy(
    name = crypto.transformString(name),
    value = crypto.transformString(value),
)

fun BitwardenCipher.Login.transform(
    crypto: FieldCrypto,
) = copy(
    username = crypto.transformString(username),
    password = crypto.transformString(password),
    uris = uris.map { uri -> uri.transform(crypto) },
    fido2Credentials = fido2Credentials.map { credentials -> credentials.transform(crypto) },
    totp = crypto.transformString(totp),
)

@JvmName("encryptListOfBitwardenCipherLoginPasswordHistory")
fun List<BitwardenCipher.Login.PasswordHistory>.transform(
    crypto: FieldCrypto,
) = map { item -> item.transform(crypto) }

fun BitwardenCipher.Login.PasswordHistory.transform(
    crypto: FieldCrypto,
) = copy(
    password = crypto.transformString(password),
)

@JvmName("encryptListOfBitwardenCipherLoginUri")
fun List<BitwardenCipher.Login.Uri>.transform(
    crypto: FieldCrypto,
) = map { item -> item.transform(crypto) }

fun BitwardenCipher.Login.Uri.transform(
    crypto: FieldCrypto,
) = copy(
    uri = crypto.transformString(uri.orEmpty()),
    uriChecksumBase64 = uriChecksumBase64?.let(crypto::transformString),
    signatures = signatures.map { signature ->
        signature.transform(crypto)
    },
)

fun BitwardenCipher.Login.Uri.Signature.transform(
    crypto: FieldCrypto,
) = copy(
    certFingerprintSha256 = crypto.transformString(certFingerprintSha256),
)

@JvmName("encryptListOfBitwardenCipherLoginFido2Credentials")
fun List<BitwardenCipher.Login.Fido2Credentials>.transform(
    crypto: FieldCrypto,
) = map { item -> item.transform(crypto) }

fun BitwardenCipher.Login.Fido2Credentials.transform(
    crypto: FieldCrypto,
) = copy(
    credentialId = crypto.transformString(credentialId),
    keyType = crypto.transformString(keyType),
    keyAlgorithm = crypto.transformString(keyAlgorithm),
    keyCurve = crypto.transformString(keyCurve),
    keyValue = crypto.transformString(keyValue),
    rpId = crypto.transformString(rpId),
    rpName = crypto.transformString(rpName),
    counter = crypto.transformString(counter),
    userHandle = crypto.transformString(userHandle),
    userName = crypto.transformString(userName),
    userDisplayName = crypto.transformString(userDisplayName),
    discoverable = crypto.transformString(discoverable),
    prfSecret = crypto.transformString(prfSecret),
    prfSecretWithoutUv = crypto.transformString(prfSecretWithoutUv),
)

@Suppress("UnusedParameter")
fun BitwardenCipher.SecureNote.transform(
    crypto: FieldCrypto,
) = this // Does not need encryption

fun BitwardenCipher.Identity.transform(
    crypto: FieldCrypto,
) = copy(
    title = crypto.transformString(title),
    firstName = crypto.transformString(firstName),
    middleName = crypto.transformString(middleName),
    lastName = crypto.transformString(lastName),
    address1 = crypto.transformString(address1),
    address2 = crypto.transformString(address2),
    address3 = crypto.transformString(address3),
    city = crypto.transformString(city),
    state = crypto.transformString(state),
    postalCode = crypto.transformString(postalCode),
    country = crypto.transformString(country),
    company = crypto.transformString(company),
    email = crypto.transformString(email),
    phone = crypto.transformString(phone),
    ssn = crypto.transformString(ssn),
    username = crypto.transformString(username),
    passportNumber = crypto.transformString(passportNumber),
    licenseNumber = crypto.transformString(licenseNumber),
)

fun BitwardenCipher.BankAccount.transform(
    crypto: FieldCrypto,
) = copy(
    bankName = crypto.transformString(bankName),
    nameOnAccount = crypto.transformString(nameOnAccount),
    accountType = crypto.transformString(accountType),
    accountNumber = crypto.transformString(accountNumber),
    routingNumber = crypto.transformString(routingNumber),
    branchNumber = crypto.transformString(branchNumber),
    pin = crypto.transformString(pin),
    swiftCode = crypto.transformString(swiftCode),
    iban = crypto.transformString(iban),
    bankContactPhone = crypto.transformString(bankContactPhone),
)

fun BitwardenCipher.DriversLicense.transform(
    crypto: FieldCrypto,
) = copy(
    firstName = crypto.transformString(firstName),
    middleName = crypto.transformString(middleName),
    lastName = crypto.transformString(lastName),
    dateOfBirth = crypto.transformString(dateOfBirth),
    licenseNumber = crypto.transformString(licenseNumber),
    issuingCountry = crypto.transformString(issuingCountry),
    issuingState = crypto.transformString(issuingState),
    issueDate = crypto.transformString(issueDate),
    expirationDate = crypto.transformString(expirationDate),
    issuingAuthority = crypto.transformString(issuingAuthority),
    licenseClass = crypto.transformString(licenseClass),
)

fun BitwardenCipher.Passport.transform(
    crypto: FieldCrypto,
) = copy(
    surname = crypto.transformString(surname),
    givenName = crypto.transformString(givenName),
    dateOfBirth = crypto.transformString(dateOfBirth),
    sex = crypto.transformString(sex),
    birthPlace = crypto.transformString(birthPlace),
    nationality = crypto.transformString(nationality),
    issuingCountry = crypto.transformString(issuingCountry),
    passportNumber = crypto.transformString(passportNumber),
    passportType = crypto.transformString(passportType),
    nationalIdentificationNumber = crypto.transformString(nationalIdentificationNumber),
    issuingAuthority = crypto.transformString(issuingAuthority),
    issueDate = crypto.transformString(issueDate),
    expirationDate = crypto.transformString(expirationDate),
)

fun BitwardenCipher.Card.transform(
    crypto: FieldCrypto,
) = copy(
    cardholderName = crypto.transformString(cardholderName),
    brand = crypto.transformString(brand),
    number = crypto.transformString(number),
    expMonth = crypto.transformString(expMonth),
    expYear = crypto.transformString(expYear),
    code = crypto.transformString(code),
)

fun BitwardenCipher.SshKey.transform(
    crypto: FieldCrypto,
) = copy(
    privateKey = crypto.transformString(privateKey),
    publicKey = crypto.transformString(publicKey),
    fingerprint = crypto.transformString(fingerprint),
)
