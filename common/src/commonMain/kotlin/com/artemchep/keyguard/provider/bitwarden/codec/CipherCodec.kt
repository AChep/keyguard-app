package com.artemchep.keyguard.provider.bitwarden.codec

import arrow.optics.dsl.notNull
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.text.url
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.fido2Credentials
import com.artemchep.keyguard.core.store.bitwarden.getUrlChecksumBase64
import com.artemchep.keyguard.core.store.bitwarden.login
import com.artemchep.keyguard.core.store.bitwarden.name
import com.artemchep.keyguard.core.store.bitwarden.uris
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CborValue
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CipherBlob
import com.artemchep.keyguard.provider.bitwarden.codec.blob.SealedCipherDocument
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.transformKey
import com.artemchep.keyguard.provider.bitwarden.crypto.transformString
import com.artemchep.keyguard.provider.bitwarden.crypto.withCipherKeyBase64
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SealedCipherDataEntity
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherAttachmentCreateRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherUpdate
import com.artemchep.keyguard.provider.bitwarden.entity.request.of

/** The server sent an item of the account's own without its content, see [CipherCodec.decode]. */
class CipherContentMissingException(
    message: String,
) : IllegalStateException(message)

/**
 * Decrypts the ciphers that the server sends and encrypts the ones to push.
 *
 * An item may have a key of its own, which the key of its owner wraps; an
 * item without one encrypts with the key of its owner. The items of the
 * user's own in an account of encryption v2 keep their content in one sealed
 * document, see [SealedCipherDocument] and [BitwardenKeyring.sealsCiphersOf];
 * any other item encrypts each of its members apart.
 */
internal class CipherCodec(
    private val crypto: BitwardenAccountCrypto,
    private val cryptoGenerator: CryptoGenerator,
) {
    private val keyring: BitwardenKeyring get() = crypto.keyring

    private val base64Service: Base64Service get() = crypto.base64Service

    /**
     * A decrypted cipher. A sealed one comes with the [document] it was read
     * from, which holds its content.
     */
    class Decoded(
        val cipher: BitwardenCipher,
        val document: CborValue?,
    )

    /**
     * Decrypts the [entity] of the server into the local cipher [cipherId]
     * of [accountId], which is in the local folder [folderId]. The cipher is
     * its own remote entity.
     */
    fun decode(
        entity: CipherEntity,
        accountId: String,
        cipherId: String,
        folderId: String?,
    ): Decoded {
        val ownerKey = keyring.keyFor(entity.organizationId)
        val itemKey = entity.key
            ?.let { crypto.unwrapKey(it, ownerKey) }
            ?: ownerKey
        val item = crypto.decryptor(itemKey)
        val global = crypto.decryptor(ownerKey)
        val encrypted = BitwardenCipher.encrypted(
            accountId = accountId,
            cipherId = cipherId,
            folderId = folderId,
            entity = entity,
        )
        val data = entity.data
        if (data is SealedCipherDataEntity) {
            // The item has no content outside of its sealed document.
            val shell = encrypted.decrypt(item, global)
            val document = SealedCipherDocument.open(data, crypto.codec, itemKey)
            val cipher = CipherBlob.read(document, shell).decodeTransportFields()
            return Decoded(cipher.copy(remoteEntity = cipher), document)
        }
        // An item of the account's own that is neither sealed nor has an
        // encrypted name came without its content: a sealed item has no
        // name outside of its document, and a server that lost the document
        // sends what it stores instead, `null` or an empty string. An item
        // named "" still has an encrypted name. Reading it would replace
        // the local item with an empty one.
        if (keyring.sealsCiphersOf(entity.organizationId) && entity.name.isNullOrEmpty()) {
            throw CipherContentMissingException("The server sent the item without its content.")
        }
        val cipher = encrypted.decrypt(item, global)
        return Decoded(cipher.copy(remoteEntity = cipher), document = null)
    }

    /**
     * Encrypts [cipher] into the update that pushes it. [server] is what the
     * server has of the item: a sealed item is written over its document, so
     * the members of it that this app has no model for stay as they are.
     *
     * @param folders maps local folder IDs to remote IDs.
     * @param encryptedFor the Bitwarden profile ID that encrypts the item.
     */
    fun encode(
        cipher: BitwardenCipher,
        server: CipherEntity?,
        folders: Map<String, String?>,
        encryptedFor: String,
    ): CipherUpdate {
        val model = cipher.normalizedForPush()
        if (keyring.sealsCiphersOf(model.organizationId)) {
            return encodeSealed(
                model = model,
                server = server,
                folders = folders,
                encryptedFor = encryptedFor,
            )
        }
        val ownerKey = keyring.keyFor(model.organizationId)
        val encrypted = model.encrypt(
            item = crypto.encryptor(model.itemKey(ownerKey)),
            global = crypto.encryptor(ownerKey),
        )
        return CipherUpdate.of(
            model = encrypted,
            request = CipherRequest.of(
                model = encrypted,
                folders = folders,
                encryptedFor = encryptedFor,
            ),
        )
    }

    /**
     * Seals the content of the cipher into one document. Outside of it
     * the item keeps only its key and its attachments encrypted, and no
     * name, as the official clients send it.
     */
    private fun encodeSealed(
        model: BitwardenCipher,
        server: CipherEntity?,
        folders: Map<String, String?>,
        encryptedFor: String,
    ): CipherUpdate {
        // Every sealed item has a key of its own.
        val sealedModel = model.withCipherKeyBase64(
            cryptoGenerator = cryptoGenerator,
            base64Service = base64Service,
        )
        val ownerKey = keyring.userKey
        val itemKey = sealedModel.itemKey(ownerKey)
        val fresh = sealedModel.toSealedDocument()
        val document = server
            ?.takeIf { it.data is SealedCipherDataEntity }
            ?.let { entity ->
                decode(
                    entity = entity,
                    accountId = sealedModel.accountId,
                    cipherId = sealedModel.cipherId,
                    folderId = null,
                )
            }
            ?.let { base ->
                CipherBlob.carryOver(
                    base = requireNotNull(base.document),
                    // The document as this app would write it back if nothing changed.
                    projected = base.cipher.normalizedForPush().toSealedDocument(),
                    fresh = fresh,
                )
            }
            ?: fresh
        val data = SealedCipherDocument.seal(
            document = document,
            codec = crypto.codec,
            itemKey = itemKey,
        )
        val shell = sealedModel.toSealedShell(
            item = crypto.encryptor(itemKey),
            global = crypto.encryptor(ownerKey),
        )
        return CipherUpdate.of(
            model = shell,
            request = CipherRequest
                .of(
                    model = shell,
                    folders = folders,
                    encryptedFor = encryptedFor,
                )
                .copy(data = data),
        )
    }

    /** The request that makes room for the [attachment] of [cipher] on the server. */
    fun encodeAttachment(
        cipher: BitwardenCipher,
        attachment: BitwardenCipher.Attachment.Local,
    ): CipherAttachmentCreateRequest {
        val ownerKey = keyring.keyFor(cipher.organizationId)
        val itemCrypto = crypto.encryptor(cipher.itemKey(ownerKey))
        val keyBase64 = requireNotNull(attachment.keyBase64) {
            "A local cipher attachment requires an encryption key."
        }
        return CipherAttachmentCreateRequest.of(
            cipher = cipher,
            attachment = attachment.copy(
                keyBase64 = itemCrypto.transformKey(keyBase64),
                fileName = itemCrypto.transformString(attachment.fileName),
            ),
        )
    }

    /** The key of the item, or [ownerKey] for an item that has none. */
    private fun BitwardenCipher.itemKey(
        ownerKey: BitwardenSymmetricKey,
    ): BitwardenSymmetricKey = keyBase64
        ?.let { BitwardenSymmetricKey.of(base64Service.decode(it)) }
        ?: ownerKey

    /**
     * Encrypts what a sealed cipher keeps outside of its document: its key
     * and its attachments. The content, the name included, is left out, as
     * the document holds it.
     */
    private fun BitwardenCipher.toSealedShell(
        item: FieldCrypto,
        global: FieldCrypto,
    ): BitwardenCipher = copy(
        keyBase64 = keyBase64?.let(global::transformKey),
        name = null,
        notes = null,
        tags = emptyList(),
        attachments = attachments.transform(item),
        fields = emptyList(),
        passwordHistory = emptyList(),
        login = null,
        secureNote = null,
        card = null,
        identity = null,
        sshKey = null,
        bankAccount = null,
        driversLicense = null,
        passport = null,
        remoteEntity = null,
    )

    private fun BitwardenCipher.normalizedForPush(): BitwardenCipher {
        // The server requires the name of an item that is not sealed:
        // https://github.com/dani-garcia/vaultwarden/pull/6934
        val withSafeName = BitwardenCipher.name.modify(this) { it.orEmpty() }
        val withUriChecksums =
            BitwardenCipher.login.notNull.uris.modify(withSafeName) { uris ->
                uris.map { uri ->
                    if (uri.uriChecksumBase64 != null) return@map uri
                    val uriChecksumBase64 =
                        BitwardenCipher.Login.Uri.getUrlChecksumBase64(
                            cryptoGenerator = cryptoGenerator,
                            base64Service = base64Service,
                            uri = uri.uri,
                        )
                    uri.copy(uriChecksumBase64 = uriChecksumBase64)
                }
            }
        val withNormalizedPasskeyKeys =
            BitwardenCipher.login.notNull.fido2Credentials.modify(withUriChecksums) { credentials ->
                // Old code have incorrectly used non URL-safe base64 encoding for the
                // key value. We fix it by re-encoding it on the fly.
                credentials.map { credential ->
                    val keyValue = base64Service.url(credential.keyValue)
                    credential.copy(keyValue = keyValue)
                }
            }
        return withNormalizedPasskeyKeys
    }
}
