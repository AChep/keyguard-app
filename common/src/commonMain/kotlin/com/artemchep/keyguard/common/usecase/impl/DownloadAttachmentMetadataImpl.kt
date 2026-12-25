package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.exception.NativeAttachmentUnreadableException
import com.artemchep.keyguard.common.exception.isUnknownHostException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenOrganizationRepository
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import kotlinx.serialization.json.Json

/**
 * @author Artem Chepurnyi
 */
class DownloadAttachmentMetadataImpl2(
    private val tokenRepository: ServiceTokenRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val profileRepository: BitwardenProfileRepository,
    private val organizationRepository: BitwardenOrganizationRepository,
    private val databaseManager: VaultDatabaseManager,
    private val cipherEncryptor: CipherEncryptor,
    private val base64Service: Base64Service,
    private val json: Json,
    private val httpClientProvider: BitwardenHttpClientProvider,
) : DownloadAttachmentMetadata {
    private val bitwardenDelegate = DownloadAttachmentMetadataBitwardenImpl(
        tokenRepository = tokenRepository,
        cipherRepository = cipherRepository,
        profileRepository = profileRepository,
        organizationRepository = organizationRepository,
        databaseManager = databaseManager,
        cipherEncryptor = cipherEncryptor,
        base64Service = base64Service,
        json = json,
        httpClientProvider = httpClientProvider,
        shouldRethrow = { it.isUnknownHostException() },
    )

    override fun invoke(
        request: DownloadAttachmentRequest,
    ): IO<DownloadAttachmentRequestData> = request
        .foo()

    private fun DownloadAttachmentRequest.foo(): IO<DownloadAttachmentRequestData> = when (this) {
        is DownloadAttachmentRequest.ByLocalCipherAttachment -> foo()
    }

    private fun DownloadAttachmentRequest.ByLocalCipherAttachment.foo() = getLatestAttachmentData(
        localCipherId = localCipherId,
        remoteCipherId = remoteCipherId,
        attachmentId = attachmentId,
    )
        .map { data ->
            DownloadAttachmentRequestData(
                localCipherId = localCipherId,
                remoteCipherId = remoteCipherId,
                attachmentId = attachmentId,
                // data
                source = data.source,
                name = data.name,
                encryptionKey = data.encryptionKey,
            )
        }

    private fun getLatestAttachmentData(
        localCipherId: String,
        remoteCipherId: String?,
        attachmentId: String,
    ): IO<AttachmentMetadataData> = ioEffect {
        val cipher = cipherRepository.getById(id = localCipherId).bind()
        requireNotNull(cipher)

        val attachment = cipher.attachments
            .asSequence()
            .mapNotNull { it as? BitwardenCipher.Attachment.Remote }
            .firstOrNull { it.id == attachmentId }
        requireNotNull(attachment)

        val accountId = AccountId(cipher.accountId)
        val token = tokenRepository.getById(id = accountId).bind()
        requireNotNull(token)

        // A native account's item has no server: its attachment is a blob of the
        // account, found by the item's own id.
        if (token is NativeAccountToken) {
            return@ioEffect getLatestAttachmentDataNative(attachment).bind()
        }
        requireNotNull(remoteCipherId) // can only get attachment info from remote cipher
        // Check if actual remote cipher ID matches given
        // remote cipher ID.
        require(cipher.service.remote?.id == remoteCipherId)

        when (token) {
            is KeePassToken -> getLatestAttachmentDataKeePass(
                attachment = attachment,
            )

            is BitwardenToken -> bitwardenDelegate.getLatestAttachmentDataBitwarden(
                remoteCipherId = remoteCipherId,
                attachmentId = attachmentId,
                token = token,
                cipher = cipher,
                attachment = attachment,
            )

            is NativeAccountToken -> error("A native account's attachment is resolved above.")
        }.bind()
    }

    /**
     * The blob [attachment] names, by its id: no key and no account go with it. The file key is
     * read from the item's row under the vault's lock when the blob is opened.
     */
    private fun getLatestAttachmentDataNative(
        attachment: BitwardenCipher.Attachment.Remote,
    ): IO<AttachmentMetadataData> = ioEffect {
        val blobId = nativeBlobIdOf(attachment.url) ?: throw NativeAttachmentUnreadableException()
        val source = DownloadAttachmentRequestData.NativeSource(
            blobId = blobId.toString(),
            expectedSize = attachment.size,
        )
        AttachmentMetadataData(
            source = source,
            name = attachment.fileName,
        )
    }

    private fun getLatestAttachmentDataKeePass(
        attachment: BitwardenCipher.Attachment.Remote,
    ): IO<AttachmentMetadataData> = ioEffect {
        val source = DownloadAttachmentRequestData.KeePassSource(
            hashRef = requireNotNull(attachment.url),
            expectedSize = attachment.size,
        )
        AttachmentMetadataData(
            source = source,
            name = attachment.fileName,
        )
    }
}
