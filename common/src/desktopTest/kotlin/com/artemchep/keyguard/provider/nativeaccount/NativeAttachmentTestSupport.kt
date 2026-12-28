package com.artemchep.keyguard.provider.nativeaccount

import arrow.core.Either
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.NativeAttachmentSourceLoaderImpl
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeAttachmentStore
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeBlobOnDemand
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.test.RecordingLogRepository
import kotlinx.coroutines.flow.last
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlin.test.assertIs
import kotlin.time.Clock

/** The store used by both the offline fetcher and normal native downloads. */
internal fun testNativeAttachmentStore(
    db: VaultDatabaseManager,
    blobs: NativeBlobStore,
    onDemand: NativeBlobOnDemand =
        NativeBlobOnDemand(NativeSessions(db, testNativeCrypto, Clock.System, blobs = blobs)),
    log: LogRepository = RecordingLogRepository(),
) = NativeAttachmentStore(db, blobs, onDemand, log)

/** Read through the real download adapter, including its progress and completion handling. */
internal suspend fun NativeAttachmentStore.openAsDownload(
    cipherId: String,
    attachment: BitwardenCipher.Attachment.Remote,
): Either<Throwable, ByteArray> {
    val source = DownloadAttachmentRequestData.NativeSource(
        blobId = checkNotNull(nativeBlobIdOf(attachment.url)).toString(),
        expectedSize = attachment.size,
    )
    val request = DownloadAttachmentRequestData(
        localCipherId = cipherId,
        remoteCipherId = cipherId,
        attachmentId = attachment.id,
        source = source,
        name = attachment.fileName,
        encryptionKey = null,
    )
    val output = Buffer()
    val complete = NativeAttachmentSourceLoaderImpl(this)
        .fileLoader(request, source, DownloadWriter.SinkWriter(output))
        .last()
    return assertIs<DownloadProgress.Complete>(complete).result.map { output.readByteArray() }
}
