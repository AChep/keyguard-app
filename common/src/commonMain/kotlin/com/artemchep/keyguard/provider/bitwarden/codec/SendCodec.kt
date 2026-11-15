package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOptionalStringNullable
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.makeSendCryptoKey
import com.artemchep.keyguard.provider.bitwarden.crypto.transformString
import com.artemchep.keyguard.provider.bitwarden.entity.SendEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.domain

fun BitwardenSend.Companion.encrypted(
    accountId: String,
    sendId: String,
    entity: SendEntity,
) = kotlin.run {
    val service = BitwardenService(
        remote = BitwardenService.Remote(
            id = entity.id,
            revisionDate = entity.revisionDate,
            deletedDate = null, // can not be trashed
        ),
        deleted = false,
        version = BitwardenService.VERSION,
    )
    BitwardenSend(
        accountId = accountId,
        sendId = sendId,
        accessId = entity.accessId,
        revisionDate = entity.revisionDate,
        createdDate = entity.creationDate,
        deletedDate = entity.deletionDate,
        expirationDate = entity.expirationDate,
        keyBase64 = entity.key,
        // service fields
        service = service,
        // common
        authType = entity.authType?.domain(),
        name = entity.name,
        notes = entity.notes,
        accessCount = entity.accessCount,
        maxAccessCount = entity.maxAccessCount,
        password = entity.password,
        disabled = entity.disabled,
        hideEmail = entity.hideEmail,
        emails = entity.emails
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty(),
        // types
        type = entity.type.domain(),
        file = entity.file
            ?.let { file ->
                BitwardenSend.File(
                    id = file.id
                        ?: file.fileName.orEmpty(),
                    fileName = file.fileName.orEmpty(),
                    size = file.size?.toLongOrNull(),
                    sizeName = file.sizeName,
                )
            },
        text = entity.text
            ?.let { text ->
                BitwardenSend.Text(
                    text = text.text,
                    hidden = text.hidden,
                )
            },
        item = entity.data
            ?.takeIf { entity.type == SendTypeEntity.Item }
            ?.let { BitwardenSend.Item.encrypted(it) },
    )
}

fun BitwardenSend.transform(
    itemCrypto: FieldCrypto,
    globalCrypto: FieldCrypto,
) = copy(
    // common
    // key is encoded with profile key
    keyBase64 = keyBase64?.let { globalCrypto.transformBase64(it) },
    name = itemCrypto.transformString(name),
    notes = itemCrypto.transformString(notes),
    // types
    text = text?.transform(itemCrypto),
    file = file?.transform(itemCrypto),
    item = item?.transform(itemCrypto),
)

fun BitwardenSend.File.transform(
    crypto: FieldCrypto,
) = copy(
    fileName = crypto.transformString(fileName),
)

fun BitwardenSend.Text.transform(
    crypto: FieldCrypto,
) = copy(
    text = crypto.transformString(requireNotNull(text)),
)

/**
 * The (item, global) encryptors of a send whose key is [keyMaterial]. The
 * item one encrypts with the key derived from it, see [makeSendCryptoKey],
 * and the global one with the user key, which wraps the key material.
 */
internal fun BitwardenAccountCrypto.sendEncryptors(
    cryptoGenerator: CryptoGenerator,
    keyMaterial: ByteArray,
): Pair<FieldCrypto, FieldCrypto> =
    encryptor(sendKey(cryptoGenerator, keyMaterial)) to encryptor(keyring.userKey)

/** The (item, global) decryptors of a send, see [sendEncryptors]. */
internal fun BitwardenAccountCrypto.sendDecryptors(
    cryptoGenerator: CryptoGenerator,
    keyMaterial: ByteArray,
): Pair<FieldCrypto, FieldCrypto> =
    decryptor(sendKey(cryptoGenerator, keyMaterial)) to decryptor(keyring.userKey)

/**
 * Decrypts the send [entity] of the server into the local send [sendId] of
 * [accountId]. The copy of the item of an item send that can not be read is
 * left out, and the rest of the send is kept.
 */
internal fun BitwardenAccountCrypto.decodeSend(
    cryptoGenerator: CryptoGenerator,
    accountId: String,
    sendId: String,
    entity: SendEntity,
): BitwardenSend {
    val keyMaterial = unwrapSendKeyMaterial(
        keyCipherText = requireNotNull(entity.key) {
            "Bitwarden send key must be present before decryption."
        },
    )
    val sendKey = sendKey(cryptoGenerator, keyMaterial)
    val send = BitwardenSend
        .encrypted(
            accountId = accountId,
            sendId = sendId,
            entity = entity,
        )
        .transform(decryptor(sendKey), decryptor(keyring.userKey))
    val item = send.item
        ?: return send
    val opened = openSendItem(
        item = item,
        sealedData = entity.data?.data,
        accountId = accountId,
        sendKey = sendKey,
        fallbackDate = send.revisionDate,
    )
    return send.copy(item = opened)
}

/** Unwraps the key material of a send, which the user key wraps. */
internal fun BitwardenAccountCrypto.unwrapSendKeyMaterial(
    keyCipherText: String,
): ByteArray = codec.open(
    cipherText = keyCipherText,
    key = keyring.userKey,
    contentFormat = NativeBitwardenContentFormat.OCTET_STREAM,
)

/**
 * The hash of the password that the user set on the send, or `null` if the
 * password did not change. Bitwarden takes the hash, never the password, and
 * can not remove a password in an update. [keyMaterial] salts the hash.
 */
internal fun BitwardenSend.newPasswordHash(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
    keyMaterial: ByteArray,
): String? = (changes?.passwordBase64 as? BitwardenOptionalStringNullable.Some)
    ?.value
    ?.takeIf { authTypeOrInferred == BitwardenSend.AuthType.Password }
    ?.let { passwordBase64 ->
        val passwordHash = cryptoGenerator.pbkdf2(
            seed = base64Service.decode(passwordBase64),
            salt = keyMaterial,
            iterations = SEND_PASSWORD_HASH_ITERATIONS,
        )
        base64Service.encodeToString(passwordHash)
    }

private const val SEND_PASSWORD_HASH_ITERATIONS = 100_000

private fun sendKey(
    cryptoGenerator: CryptoGenerator,
    keyMaterial: ByteArray,
): BitwardenSymmetricKey = BitwardenSymmetricKey.of(cryptoGenerator.makeSendCryptoKey(keyMaterial))
