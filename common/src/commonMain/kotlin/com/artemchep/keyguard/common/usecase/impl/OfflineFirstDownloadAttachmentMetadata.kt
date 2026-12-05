package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.findPinnedOfflineCopy
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository

/**
 * Resolves an attachment to the copy this device keeps available offline,
 * with no network call. Asks the [delegate], which reaches the real source,
 * when there is no copy or the lookup fails.
 *
 * A copy that is out of date or whose file is gone resolves to the copy
 * too: the reader forgets it, fetches a new one and falls back to the real
 * source, so the pin does not keep a copy that no read uses.
 */
class OfflineFirstDownloadAttachmentMetadata(
    private val delegate: DownloadAttachmentMetadata,
    private val repository: AttachmentOfflineRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val fileStore: OfflineAttachmentFileStore,
    private val logRepository: LogRepository,
) : DownloadAttachmentMetadata {
    companion object {
        private const val TAG = "OfflineFirstDownloadAttachmentMetadata"
    }

    override fun invoke(
        request: DownloadAttachmentRequest,
    ): IO<DownloadAttachmentRequestData> = ioEffect {
        val offline = runCatchingUnlessCancelled { offlineCopyOrNull(request) }
            .onFailure { e ->
                logRepository.postFailure(
                    tag = TAG,
                    message = "Failed to look up an offline attachment copy",
                    failure = e,
                )
            }
            .getOrNull()
        offline ?: delegate(request).bind()
    }

    private suspend fun offlineCopyOrNull(
        request: DownloadAttachmentRequest,
    ): DownloadAttachmentRequestData? = when (request) {
        is DownloadAttachmentRequest.ByLocalCipherAttachment -> offlineCopyOrNull(request)
    }

    private suspend fun offlineCopyOrNull(
        request: DownloadAttachmentRequest.ByLocalCipherAttachment,
    ): DownloadAttachmentRequestData? {
        val tag = AttachmentOfflineEntity.Tag(
            localCipherId = request.localCipherId,
            attachmentId = request.attachmentId,
        )
        val found = findPinnedOfflineCopy(
            tag = tag,
            repository = repository,
            cipherRepository = cipherRepository,
            fileStore = fileStore,
        )
            // The real source serves only the item it is asked for.
            ?.takeIf {
                request.remoteCipherId != null &&
                    request.remoteCipherId == it.cipher.service.remote?.id
            }
            ?: return null
        return DownloadAttachmentRequestData(
            localCipherId = request.localCipherId,
            remoteCipherId = request.remoteCipherId,
            attachmentId = request.attachmentId,
            source = DownloadAttachmentRequestData.OfflineCopySource,
            name = found.attachment.fileName,
            // The loader reads the key of the copy from the vault.
            encryptionKey = null,
        )
    }
}
