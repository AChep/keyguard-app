package com.artemchep.keyguard.common.service.attachment.offline.impl

import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReader
import com.artemchep.keyguard.common.service.attachment.offline.PinnedOfflineCopy
import com.artemchep.keyguard.common.service.attachment.offline.findPinnedOfflineCopy
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.isStepFrom
import com.artemchep.keyguard.common.service.download.locationUri
import com.artemchep.keyguard.common.service.download.takesWriteAfterFailure
import com.artemchep.keyguard.common.service.download.writeVerifiedSource
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.util.io.consumeWithErasedBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext

class OfflineAttachmentReaderImpl internal constructor(
    private val repository: AttachmentOfflineRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val fileStore: OfflineAttachmentFileStore,
    private val fetcher: OfflineAttachmentFetcher,
    /**
     * Resolves the attachment at its real source. Never the offline-first
     * decorator: the fallback must not lead back to the copy.
     */
    private val downloadAttachmentMetadata: DownloadAttachmentMetadata,
    private val sourceLoader: DownloadAttachmentSourceLoader,
    private val base64Service: Base64Service,
    private val logRepository: LogRepository,
) : OfflineAttachmentReader {
    companion object {
        private const val TAG = "OfflineAttachmentReader"
    }

    override fun fileLoader(
        request: DownloadAttachmentRequestData,
        writer: DownloadWriter,
    ): Flow<DownloadProgress> = channelFlow {
        send(DownloadProgress.Loading())
        val current = findCurrentCopy(request)
        if (current != null) {
            val total = current.copy.plainSize
            var published = DownloadProgress.Loading(
                downloaded = 0L,
                total = total,
            )
            send(published)
            val isWritten = writeCopy(current, writer) { downloaded ->
                // Called as the copy is written. Published a step at a
                // time; one that does not fit the buffer is dropped.
                val progress = DownloadProgress.Loading(
                    downloaded = downloaded,
                    total = total,
                )
                if (progress.isStepFrom(published)) {
                    published = progress
                    trySend(progress)
                }
            }
            if (isWritten) {
                send(DownloadProgress.Complete(writer.locationUri().right()))
                return@channelFlow
            }
        }
        val fallback = fallbackRequest(request)
        sourceLoader.fileLoader(fallback, writer)
            .collect { progress -> send(progress) }
    }.catch { error ->
        error.throwIfFatalOrCancellation()
        emit(DownloadProgress.Complete(error.left()))
    }

    /**
     * Returns the copy if it is of the current attachment. A copy that is
     * out of date or whose file is gone is forgotten.
     */
    private suspend fun findCurrentCopy(
        request: DownloadAttachmentRequestData,
    ): PinnedOfflineCopy? = runCatchingUnlessCancelled {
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
        when {
            found == null -> null
            found.isCurrent -> found
            else -> {
                invalidate(found)
                null
            }
        }
    }
        // Reading the copy is an optimization: a failed
        // lookup falls back to the real source.
        .onFailure { e -> logFailure("Failed to look up an offline attachment copy", e) }
        .getOrNull()

    /**
     * Returns `false` if the copy is not valid, after forgetting it, and
     * nothing reached the [writer]: the caller falls back to the real
     * source then.
     */
    @Suppress("TooGenericExceptionCaught") // Any failure may come from a broken copy.
    private suspend fun writeCopy(
        current: PinnedOfflineCopy,
        writer: DownloadWriter,
        onProgress: (downloaded: Long) -> Unit,
    ): Boolean {
        // A key that does not decode is a broken copy
        // too, and nothing reached the writer yet.
        val decodedKey = runCatchingNonFatal { base64Service.decode(current.copy.keyBase64) }
            .getOrElse { e ->
                forget(current, e)
                return false
            }
        return decodedKey.useAndClear { key ->
            if (writer.takesWriteAfterFailure) {
                // A copy that breaks while it is read leaves the writer
                // ready for the fallback.
                try {
                    streamCopy(current, key, writer, onProgress)
                    true
                } catch (e: Throwable) {
                    recover(current, key, e)
                    false
                }
            } else {
                // The writer takes no fallback once a write failed, so the
                // whole copy is verified first. A copy that breaks after
                // that fails the read.
                val failure = verify(current, key)
                if (failure != null) {
                    forget(current, failure)
                    false
                } else {
                    streamCopy(current, key, writer, onProgress)
                    true
                }
            }
        }
    }

    private suspend fun streamCopy(
        current: PinnedOfflineCopy,
        key: ByteArray,
        writer: DownloadWriter,
        onProgress: (downloaded: Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        openCopy(current, key).use { source ->
            // A piece is read only once it is verified, and the
            // writer publishes once all the pieces are.
            writer.writeVerifiedSource(
                source = source,
                checkCancellation = context::ensureActive,
                onProgress = onProgress,
            )
        }
    }

    /**
     * Tells a broken copy from a failure of the destination by verifying the
     * copy again. Forgets a broken copy, rethrows the [failure] otherwise.
     */
    private suspend fun recover(
        current: PinnedOfflineCopy,
        key: ByteArray,
        failure: Throwable,
    ) {
        currentCoroutineContext().ensureActive()
        failure.throwIfFatalOrCancellation()
        if (verify(current, key) == null) {
            throw failure
        }
        forget(current, failure)
    }

    /**
     * Opens every piece of the copy, and returns why the copy does not
     * open or `null` if it does.
     */
    private suspend fun verify(
        current: PinnedOfflineCopy,
        key: ByteArray,
    ): Throwable? = runCatchingUnlessCancelled {
        withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            openCopy(current, key).use { source ->
                source.consumeWithErasedBuffer(checkCancellation = context::ensureActive) { _, _ -> }
            }
        }
    }.exceptionOrNull()

    private suspend fun openCopy(
        current: PinnedOfflineCopy,
        key: ByteArray,
    ) = fileStore.openPlaintext(current.pin.accountId, current.copy.fileId, key)

    private suspend fun forget(
        current: PinnedOfflineCopy,
        failure: Throwable,
    ) {
        logFailure("An offline attachment copy is not valid", failure)
        invalidate(current)
    }

    /**
     * Forgets the copy, deletes its file and starts fetching a new one.
     */
    private suspend fun invalidate(
        current: PinnedOfflineCopy,
    ) {
        val pin = current.pin
        val fileId = current.copy.fileId
        // Applies only while the row still points at the file,
        // a fetch may have committed a new copy meanwhile.
        runCatchingNonFatal { repository.clearCopy(pin.tag, fileId).bind() }
            .onFailure { e -> logFailure("Failed to forget an offline attachment copy", e) }
        // A file left behind is removed by the next sweep.
        runCatchingNonFatal { fileStore.delete(pin.accountId, fileId) }
            .onFailure { e -> logFailure("Failed to delete an offline attachment copy", e) }
        fetcher.launch(pin.tag)
    }

    private suspend fun fallbackRequest(
        request: DownloadAttachmentRequestData,
    ): DownloadAttachmentRequestData {
        val fallback = downloadAttachmentMetadata(
            DownloadAttachmentRequest.ByLocalCipherAttachment(
                localCipherId = request.localCipherId,
                remoteCipherId = request.remoteCipherId,
                attachmentId = request.attachmentId,
            ),
        ).bind()
        check(fallback.source !is DownloadAttachmentRequestData.OfflineCopySource) {
            "The real source of an attachment must not be its offline copy."
        }
        return fallback
    }

    private fun logFailure(
        message: String,
        failure: Throwable,
    ) = logRepository.postFailure(
        tag = TAG,
        message = message,
        failure = failure,
    )
}
