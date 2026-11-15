package com.artemchep.keyguard.test

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CipherBlob
import com.artemchep.keyguard.provider.bitwarden.codec.blob.SealedCipherDocument
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.crypto.makeSendCryptoKey
import com.artemchep.keyguard.provider.bitwarden.crypto.makeSendCryptoKeyMaterial
import com.artemchep.keyguard.provider.bitwarden.entity.SendAuthTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendItemEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendItemMetadataEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendTypeEntity
import kotlin.time.Instant
import kotlinx.serialization.json.JsonPrimitive

/**
 * An item send of the user of [userKey] that copies [item], sealed with the
 * key of the send as the official clients seal one.
 */
internal fun sealedItemSendEntity(
    codec: EncStringCodec,
    cryptoGenerator: CryptoGenerator,
    userKey: BitwardenSymmetricKey,
    id: String,
    name: String,
    item: BitwardenCipher,
    revisionDate: Instant,
): SendEntity {
    val keyMaterial = cryptoGenerator.makeSendCryptoKeyMaterial()
    val sendKey = BitwardenSymmetricKey.of(cryptoGenerator.makeSendCryptoKey(keyMaterial))
    val data = SealedCipherDocument.seal(
        document = CipherBlob.build(item),
        codec = codec,
        itemKey = sendKey,
    )
    return SendEntity(
        id = id,
        accessId = "access-$id",
        key = codec.seal(keyMaterial, userKey, NativeBitwardenContentFormat.OCTET_STREAM),
        type = SendTypeEntity.Item,
        name = codec.seal(name.encodeToByteArray(), sendKey, NativeBitwardenContentFormat.UTF8),
        data = SendItemEntity(
            encryptionVersion = 1,
            data = JsonPrimitive(data),
            metadata = SendItemMetadataEntity(itemId = item.cipherId),
        ),
        accessCount = 0,
        revisionDate = revisionDate,
        deletionDate = revisionDate,
        disabled = false,
        authType = SendAuthTypeEntity.Email,
        emails = "recipient@example.com",
    )
}
