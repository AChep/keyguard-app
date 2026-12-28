package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.AttachmentPreviewException
import com.artemchep.keyguard.common.model.AttachmentPreviewLimits
import com.artemchep.keyguard.common.model.AttachmentPreviewPayload
import com.artemchep.keyguard.common.model.AttachmentPreviewRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.crypto.FileEncryptionCodec
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.BitwardenAttachmentHttpClientProvider
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.awaitCompleteResult
import com.artemchep.keyguard.common.service.download.util.downloadToByteArray
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.common.usecase.GetAttachmentPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.buffered
import kotlinx.io.readByteArray

private const val PREVIEW_BUFFER_SIZE = 8 * 1024

class GetAttachmentPreviewImpl(
    private val downloadAttachmentMetadata: DownloadAttachmentMetadata,
    private val fileEncryptionCodec: FileEncryptionCodec,
    private val fileService: FileService,
    private val httpClientProvider: BitwardenAttachmentHttpClientProvider,
    private val downloadAttachmentSourceLoader: DownloadAttachmentSourceLoader,
) : GetAttachmentPreview {
    override fun invoke(
        request: AttachmentPreviewRequest,
    ): IO<AttachmentPreviewPayload> = ioEffect(Dispatchers.IO) {
        request.encryptedSize?.let(::ensureWithinLimit)

        request.localUrl
            ?.let { localUrl ->
                val payload = readLocalFileToPayloadOrNull(
                    fileName = request.fileName,
                    localUrl = localUrl,
                )
                if (payload != null) {
                    return@ioEffect payload
                }
            }

        val downloadRequest = DownloadAttachmentRequest.ByLocalCipherAttachment(
            localCipherId = request.localCipherId,
            remoteCipherId = request.remoteCipherId,
            attachmentId = request.attachmentId,
        )
        val metadata = downloadAttachmentMetadata(downloadRequest).bind()
        val encryptedBytes = when (val source = metadata.source) {
            is DownloadAttachmentRequestData.DirectSource -> source.data.also {
                ensureWithinLimit(size = it.size.toLong())
            }

            is DownloadAttachmentRequestData.UrlSource -> downloadUrlToByteArray(metadata.localCipherId, source.url)

            is DownloadAttachmentRequestData.KeePassSource -> {
                source.expectedSize?.let(::ensureWithinLimit)
                loadToByteArray(metadata)
            }

            // Opened from the device's blob under the key the item's row holds.
            is DownloadAttachmentRequestData.NativeSource -> {
                source.expectedSize?.let(::ensureWithinLimit)
                loadToByteArray(metadata)
            }

            // The loader decrypts the copy with its key from the vault,
            // so the metadata carries no key and the bytes are plaintext.
            is DownloadAttachmentRequestData.OfflineCopySource -> loadToByteArray(metadata)
        }
        val plainBytes = metadata.encryptionKey
            ?.let { key ->
                try {
                    fileEncryptionCodec.decrypt(encryptedBytes, key)
                } catch (e: Throwable) {
                    e.throwIfFatalOrCancellation()
                    throw AttachmentPreviewException.DecryptionFailed(e)
                }
            }
            ?: encryptedBytes

        AttachmentPreviewPayload(
            fileName = metadata.name,
            encryptedSize = encryptedBytes.size.toLong(),
            bytes = plainBytes,
        )
    }

    private fun readLocalFileToPayloadOrNull(
        fileName: String,
        localUrl: String,
    ): AttachmentPreviewPayload? {
        if (!fileService.exists(localUrl)) {
            return null
        }

        val bytes = try {
            readLocalFileToByteArray(localUrl)
        } catch (e: AttachmentPreviewException) {
            throw e
        } catch (e: Throwable) {
            e.throwIfFatalOrCancellation()
            return null
        }
        return AttachmentPreviewPayload(
            fileName = fileName,
            encryptedSize = bytes.size.toLong(),
            bytes = bytes,
        )
    }

    private fun readLocalFileToByteArray(
        localUrl: String,
    ): ByteArray {
        val output = Buffer()
        val buffer = ByteArray(PREVIEW_BUFFER_SIZE)
        var total = 0L
        fileService.readFromFile(localUrl).use { source ->
            while (true) {
                val read = source.readAtMostTo(buffer)
                if (read == -1) {
                    break
                }
                if (read == 0) {
                    continue
                }

                total += read
                ensureWithinLimit(size = total)
                output.write(buffer, 0, read)
            }
        }
        return output.readByteArray()
    }

    private suspend fun downloadUrlToByteArray(
        localCipherId: String,
        url: String,
    ): ByteArray = try {
        httpClientProvider(localCipherId, url).request(url) { httpClient, target ->
            httpClient.downloadToByteArray(
                url = target,
                bufferSize = PREVIEW_BUFFER_SIZE,
                validateSize = ::ensureWithinLimit,
            )
        }
    } catch (e: AttachmentPreviewException) {
        throw e
    } catch (e: Throwable) {
        e.throwIfFatalOrCancellation()
        throw AttachmentPreviewException.NetworkFailed(e)
    }

    /**
     * Loads the attachment through the generic loader, which verifies it
     * before writing. The limit applies to what the loader writes.
     */
    private suspend fun loadToByteArray(
        metadata: DownloadAttachmentRequestData,
    ): ByteArray {
        val output = Buffer()
        var size = 0L
        val limitedOutput = object : RawSink {
            override fun write(
                source: Buffer,
                byteCount: Long,
            ) {
                val nextSize = size + byteCount
                ensureWithinLimit(nextSize)
                output.write(source, byteCount)
                size = nextSize
            }

            override fun flush() = Unit

            override fun close() = Unit
        }.buffered()
        downloadAttachmentSourceLoader
            .fileLoader(
                request = metadata,
                writer = DownloadWriter.SinkWriter(limitedOutput),
            )
            .awaitCompleteResult()
            .onLeft { error -> throw error }
        return output.readByteArray()
    }

    private fun ensureWithinLimit(
        size: Long,
    ) {
        if (size > AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES) {
            throw AttachmentPreviewException.TooLarge(
                maxBytes = AttachmentPreviewLimits.MAX_ENCRYPTED_BYTES,
                actualBytes = size,
            )
        }
    }
}
