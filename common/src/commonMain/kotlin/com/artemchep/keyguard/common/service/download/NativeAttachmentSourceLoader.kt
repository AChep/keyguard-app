package com.artemchep.keyguard.common.service.download

import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.exception.NativeAttachmentUnreadableException
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeAttachmentStore
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow

/** Opens the blob of an attachment of a native account. */
internal interface NativeAttachmentSourceLoader {
    fun fileLoader(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.NativeSource,
        writer: DownloadWriter,
    ): Flow<DownloadProgress>
}

/** The store resolves and wipes the file key. The download machinery only sees verified pieces. */
internal class NativeAttachmentSourceLoaderImpl(private val store: NativeAttachmentStore) :
    NativeAttachmentSourceLoader {
    // The generic catch converts any load failure into a Complete(left) event.
    @Suppress("TooGenericExceptionCaught")
    override fun fileLoader(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.NativeSource,
        writer: DownloadWriter,
    ): Flow<DownloadProgress> = channelFlow {
        send(DownloadProgress.Loading())
        val downloadContext = currentCoroutineContext()
        val result = try {
            require(request.encryptionKey == null) {
                "A native attachment source must not have a download encryption key."
            }
            store.open(
                tag = AttachmentOfflineEntity.Tag(request.localCipherId, request.attachmentId),
                id = nativeBlobIdOf(source.url) ?: throw NativeAttachmentUnreadableException(),
                onProgress = { received, size ->
                    trySend(DownloadProgress.Loading(downloaded = received, total = size))
                },
            ) { verified ->
                var size = 0L
                writer.writeVerifiedSource(
                    source = verified,
                    checkCancellation = downloadContext::ensureActive,
                    onProgress = { downloaded ->
                        size = downloaded
                        trySend(DownloadProgress.Loading(downloaded, source.expectedSize))
                    },
                )
                size
            }
            writer.locationUri().right()
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            e.throwIfFatalOrCancellation()
            e.left()
        }
        send(DownloadProgress.Complete(result))
    }
}
