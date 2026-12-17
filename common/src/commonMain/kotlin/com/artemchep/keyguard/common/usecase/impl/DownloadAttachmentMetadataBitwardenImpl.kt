package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.io.toIO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.get
import com.artemchep.keyguard.provider.bitwarden.codec.encrypted
import com.artemchep.keyguard.provider.bitwarden.codec.transform
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.of
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenOrganizationRepository
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.provider.bitwarden.usecase.util.withRefreshableAccessToken
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import kotlinx.serialization.json.Json

internal class AttachmentMetadataData(
    val source: DownloadAttachmentRequestData.Source,
    val name: String,
    /**
     * Encryption key, if the attachment needs to be decrypted,
     * `null` otherwise.
     */
    val encryptionKey: ByteArray? = null,
)

/**
 * Resolves attachment metadata (download URL + file encryption key) for
 * Bitwarden accounts. This is the multiplatform subset of the JVM
 * [DownloadAttachmentMetadataImpl2], which additionally supports KeePass
 * vaults; platforms without KeePass support use this implementation directly.
 */
class DownloadAttachmentMetadataBitwardenImpl(
    private val tokenRepository: ServiceTokenRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val profileRepository: BitwardenProfileRepository,
    private val organizationRepository: BitwardenOrganizationRepository,
    private val databaseManager: VaultDatabaseManager,
    private val cipherEncryptor: CipherEncryptor,
    private val base64Service: Base64Service,
    private val json: Json,
    private val httpClientProvider: BitwardenHttpClientProvider,
    /** Lets the JVM caller preserve its UnknownHostException rethrow. */
    private val shouldRethrow: (Throwable) -> Boolean = { false },
) : DownloadAttachmentMetadata {
    override fun invoke(
        request: DownloadAttachmentRequest,
    ): IO<DownloadAttachmentRequestData> = when (request) {
        is DownloadAttachmentRequest.ByLocalCipherAttachment -> getLatestAttachmentData(
            localCipherId = request.localCipherId,
            remoteCipherId = request.remoteCipherId,
            attachmentId = request.attachmentId,
        )
            .map { data ->
                DownloadAttachmentRequestData(
                    localCipherId = request.localCipherId,
                    remoteCipherId = request.remoteCipherId,
                    attachmentId = request.attachmentId,
                    // data
                    source = data.source,
                    name = data.name,
                    encryptionKey = data.encryptionKey,
                )
            }
    }

    private fun getLatestAttachmentData(
        localCipherId: String,
        remoteCipherId: String?,
        attachmentId: String,
    ): IO<AttachmentMetadataData> = ioEffect {
        val cipher = cipherRepository.getById(id = localCipherId).bind()
        requireNotNull(cipher)
        requireNotNull(remoteCipherId) // can only get attachment info from remote cipher
        // Check if actual remote cipher ID matches given
        // remote cipher ID.
        require(cipher.service.remote?.id == remoteCipherId)

        val attachment = cipher.attachments
            .asSequence()
            .mapNotNull { it as? BitwardenCipher.Attachment.Remote }
            .firstOrNull { it.id == attachmentId }
        requireNotNull(attachment)

        val accountId = AccountId(cipher.accountId)
        val token = tokenRepository.getById(id = accountId).bind()
        requireNotNull(token)
        require(token is BitwardenToken) {
            "Attachment metadata resolution is only supported for Bitwarden accounts."
        }

        getLatestAttachmentDataBitwarden(
            remoteCipherId = remoteCipherId,
            attachmentId = attachmentId,
            token = token,
            cipher = cipher,
            attachment = attachment,
        ).bind()
    }

    internal fun getLatestAttachmentDataBitwarden(
        remoteCipherId: String,
        attachmentId: String,
        // pre-loaded
        token: BitwardenToken,
        cipher: BitwardenCipher,
        attachment: BitwardenCipher.Attachment.Remote,
    ): IO<AttachmentMetadataData> = ioEffect {
        val accountId = AccountId(token.id)
        val profile = profileRepository.getById(id = accountId).toIO().bind()
        requireNotNull(profile)
        val organizations = organizationRepository.getByAccountId(id = accountId).bind()

        // Build cryptography model.
        val crypto = BitwardenAccountCrypto(
            codec = EncStringCodec(
                cipherEncryptor = cipherEncryptor,
                base64Service = base64Service,
            ),
            keyring = BitwardenKeyring.of(
                profile = profile,
                organizations = organizations,
                base64Service = base64Service,
            ),
        )
        val globalCrypto = crypto.decryptor(organizationId = cipher.organizationId)
        val itemCrypto = cipher.keyBase64
            ?.let(base64Service::decode)
            ?.let(BitwardenSymmetricKey::of)
            ?.let(crypto::decryptor)
        val attachmentCryptos = listOfNotNull(itemCrypto, globalCrypto)

        runCatchingUnlessCancelled {
            val entity = withRefreshableAccessToken(
                base64Service = base64Service,
                httpClient = httpClientProvider.client(token.env.back()),
                json = json,
                db = databaseManager,
                user = token,
            ) { latestUser ->
                val accessToken = requireNotNull(latestUser.token?.accessToken)
                latestUser.env.back().api
                    .ciphers.focus(id = remoteCipherId)
                    .attachments.focus(id = attachmentId)
                    .get(
                        httpClient = httpClientProvider.client(latestUser.env.back()),
                        env = latestUser.env.back(),
                        token = accessToken,
                    )
            }
            val encryptedAttachment = BitwardenCipher.Attachment
                .encrypted(attachment = entity)
            val model = BitwardenCipher.Attachment
                .decryptMetadata(
                    attachment = encryptedAttachment,
                    cryptoCandidates = attachmentCryptos,
                )
            val source = DownloadAttachmentRequestData.UrlSource(
                url = requireNotNull(model.url),
                urlIsOneTime = true,
            )
            AttachmentMetadataData(
                source = source,
                name = model.fileName,
                encryptionKey = model.keyBase64?.let(base64Service::decode),
            )
        }.getOrElse {
            // TODO: Throw properly!
            if (shouldRethrow(it)) {
                throw it
            }
            it.printStackTrace()
            val source = DownloadAttachmentRequestData.UrlSource(
                url = requireNotNull(attachment.url),
                urlIsOneTime = false,
            )
            AttachmentMetadataData(
                source = source,
                name = attachment.fileName,
                encryptionKey = attachment.keyBase64?.let(base64Service::decode),
            )
        }
    }
}

internal fun BitwardenCipher.Attachment.Companion.decryptMetadata(
    attachment: BitwardenCipher.Attachment.Remote,
    cryptoCandidates: List<FieldCrypto>,
): BitwardenCipher.Attachment.Remote {
    var lastError: Throwable? = null
    cryptoCandidates.forEach { crypto ->
        runCatchingNonFatal {
            return attachment.transform(crypto = crypto)
        }.onFailure { e ->
            lastError = e
        }
    }
    throw lastError ?: IllegalStateException("Could not decrypt attachment metadata.")
}
