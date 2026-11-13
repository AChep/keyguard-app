package com.artemchep.keyguard.provider.bitwarden.codec.blob

import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.nativecrypto.NativeBitwardenDataEnvelopeNamespace
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.entity.SealedCipherDataEntity
import kotlinx.serialization.json.Json

/**
 * The sealed document of a cipher as it travels in the data of the cipher:
 *
 * ```
 * {"format_version": 1, "wrapped_cek": "<EncString>", "envelope": "<base64>"}
 * ```
 *
 * The envelope is encrypted with a content-encryption key of its own, which
 * the key of the item wraps: its cipher key, or the user key of an item that
 * has none.
 */
internal object SealedCipherDocument {
    const val FORMAT_VERSION = 1

    /**
     * The server allows at most 500,000 characters for the data of a cipher.
     * Only this check sees the final JSON.
     */
    private const val MAX_DATA_LENGTH = 500_000

    /** Opens the sealed document in [data] with [itemKey], the key of its item. */
    fun open(
        data: SealedCipherDataEntity,
        codec: EncStringCodec,
        itemKey: BitwardenSymmetricKey,
    ): CborValue {
        require(data.formatVersion == FORMAT_VERSION) {
            "The item uses the unsupported format version ${data.formatVersion}."
        }
        val wrappedCek = requireNotNull(data.wrappedCek) { "The item has no content key." }
        val envelope = requireNotNull(data.envelope) { "The item has no content." }
        val cek = codec.open(
            cipherText = wrappedCek,
            key = itemKey,
            contentFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY,
        )
        try {
            val cbor = NativeCrypto.bitwarden.openDataEnvelope(
                contentEncryptionKey = cek,
                envelope = codec.base64Service.decode(envelope),
                namespace = NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM,
            )
            try {
                return CborCodec.decode(cbor)
            } finally {
                cbor.fill(0)
            }
        } finally {
            cek.fill(0)
        }
    }

    /**
     * Seals [document] under a fresh content-encryption key and returns the
     * data of the cipher. [itemKey], the key of the item, wraps that key.
     */
    fun seal(
        document: CborValue,
        codec: EncStringCodec,
        itemKey: BitwardenSymmetricKey,
    ): String {
        val cbor = CborCodec.encode(document)
        val sealed = try {
            NativeCrypto.bitwarden.sealDataEnvelope(
                cbor = cbor,
                namespace = NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM,
            )
        } finally {
            cbor.fill(0)
        }
        val wrappedCek = try {
            codec.seal(
                plainText = sealed.contentEncryptionKey,
                key = itemKey,
                contentFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY,
            )
        } finally {
            sealed.contentEncryptionKey.fill(0)
        }
        val data = Json.encodeToString(
            serializer = SealedCipherDataEntity.serializer(),
            value = SealedCipherDataEntity(
                formatVersion = FORMAT_VERSION,
                wrappedCek = wrappedCek,
                envelope = codec.base64Service.encodeToString(sealed.envelope),
            ),
        )
        require(data.length <= MAX_DATA_LENGTH) { "The item is too large for the server." }
        return data
    }
}
