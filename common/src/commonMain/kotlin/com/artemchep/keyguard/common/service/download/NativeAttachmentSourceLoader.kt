package com.artemchep.keyguard.common.service.download

import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.exception.NativeAttachmentElsewhereException
import com.artemchep.keyguard.common.exception.NativeAttachmentUnreadableException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeBlobOnDemand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlin.io.encoding.Base64

/** Opens the blob of an attachment of a native account. */
internal interface NativeAttachmentSourceLoader {
    fun fileLoader(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.NativeSource,
        writer: DownloadWriter,
    ): Flow<DownloadProgress>
}

/**
 * Opens the blob of an attachment of a native account from the device's blob directory: the
 * file key is read from the item's row under the vault's lock when it is opened, never handed
 * to the download machinery, and wiped once the blob is open. A piece is written out only once
 * its tag checks.
 *
 * A blob that is not on the device is fetched first by [onDemand], by its id alone, with its
 * progress shown: it is kept only once its id checks. Where no device that holds it can be
 * reached in time, the open fails with [NativeAttachmentElsewhereException].
 */
internal class NativeAttachmentSourceLoaderImpl(
    private val db: VaultDatabaseManager,
    private val blobs: NativeBlobStore,
    private val onDemand: NativeBlobOnDemand? = null,
) : NativeAttachmentSourceLoader {
    companion object {
        private const val TAG = "NativeAttachment"
    }

    private class Opened(
        val accountId: String,
        val blobId: Id,
        val fileKey: ByteArray,
    )

    // The generic catch converts any load failure into a Complete(left) event; fatal errors
    // and cancellation are rethrown first.
    @Suppress("TooGenericExceptionCaught")
    override fun fileLoader(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.NativeSource,
        writer: DownloadWriter,
    ): Flow<DownloadProgress> = channelFlow {
        send(DownloadProgress.Loading())
        val downloadContext = currentCoroutineContext()
        val result = try {
            withContext(Dispatchers.IO) {
                val (accountId, blobId) = locate(request, source)
                if (!blobs.isHeld(accountId, blobId)) {
                    val fetched = onDemand?.fetch(accountId, blobId) { received, size ->
                        trySend(DownloadProgress.Loading(downloaded = received, total = size))
                    } == true
                    if (!fetched) throw NativeAttachmentElsewhereException()
                }
                val opened = resolve(request, source)
                val file = try {
                    blobs.open(opened.accountId, opened.blobId, opened.fileKey)
                } finally {
                    opened.fileKey.fill(0)
                }
                file.buffered().use { verified ->
                    writer.writeVerifiedSource(
                        source = verified,
                        checkCancellation = downloadContext::ensureActive,
                        onProgress = { downloaded ->
                            trySend(DownloadProgress.Loading(downloaded = downloaded, total = source.expectedSize))
                        },
                    )
                }
            }
            writer.locationUri().right()
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            e.throwIfFatalOrCancellation()
            e.left()
        }
        send(DownloadProgress.Complete(result))
    }

    /** The account and the blob of the attachment, read from the item's row under the lock: no key. */
    private suspend fun locate(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.NativeSource,
    ): Pair<String, Id> {
        val opened = resolve(request, source)
        opened.fileKey.fill(0)
        return opened.accountId to opened.blobId
    }

    /** The account, the blob and the file key of the attachment, read from the item's row under the lock. */
    @Suppress("ThrowsCount") // Each way the attachment is not there fails the same, naming nothing.
    private suspend fun resolve(
        request: DownloadAttachmentRequestData,
        source: DownloadAttachmentRequestData.NativeSource,
    ): Opened {
        require(request.encryptionKey == null) {
            "A native attachment source must not have a download encryption key."
        }
        val blobId = nativeBlobIdOf(source.url) ?: throw NativeAttachmentUnreadableException()
        return db.mutate(TAG) { database ->
            val row = database.cipherQueries.getByCipherId(request.localCipherId).executeAsOneOrNull()
                ?: throw NativeAttachmentUnreadableException()
            val token = database.accountQueries.getByAccountId(row.accountId).executeAsOneOrNull()?.data_
            if (token !is NativeAccountToken) throw NativeAttachmentUnreadableException()
            val attachment = row.data_.attachments
                .filterIsInstance<BitwardenCipher.Attachment.Remote>()
                .firstOrNull { it.id == request.attachmentId && it.url == source.url }
                ?: throw NativeAttachmentUnreadableException()
            val key = attachment.keyBase64
                ?.let { runCatching { Base64.decode(it) }.getOrNull() }
                ?: throw NativeAttachmentUnreadableException()
            Opened(row.accountId, blobId, key)
        }.bind()
    }
}
