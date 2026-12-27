package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import kotlinx.io.Source
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * Encrypted offline copies of attachments, one file per copy in
 * `offline_attachments/<accountId>/<fileId>.bin`.
 *
 * A file is sealed in pieces with XChaCha20-Poly1305
 * ([com.artemchep.keyguard.nativecrypto.SealedPieces]) under a key of
 * its own. The store never writes plaintext to disk and never keeps a
 * key: the caller stores it with the copy.
 */
interface OfflineAttachmentFileStore {
    /**
     * Starts a new copy of an attachment of the account, with a new file
     * id and a new random key. Write the copy with its writer, which
     * publishes nothing unless the whole write succeeds, then close it.
     */
    suspend fun newCopy(
        accountId: String,
    ): OfflineAttachmentNewCopy

    /**
     * Opens the plaintext of the copy under its [key]; the caller closes
     * it. A piece is read only once it is verified: a read fails with an
     * [kotlinx.io.IOException] where a piece does not open.
     */
    suspend fun openPlaintext(
        accountId: String,
        fileId: String,
        key: ByteArray,
    ): Source

    suspend fun exists(
        accountId: String,
        fileId: String,
    ): Boolean

    suspend fun delete(
        accountId: String,
        fileId: String,
    )

    /**
     * Deletes the files of the account that are not in [referencedFileIds],
     * and the leftovers of interrupted writes. Only what is older than the
     * [gracePeriod] goes, which keeps a file that is still being written or
     * whose row is not committed yet.
     *
     * A file that fails to delete does not stop the others. The first
     * failure is thrown once the sweep is done, with the rest suppressed.
     */
    suspend fun sweep(
        accountId: String,
        referencedFileIds: Set<String>,
        gracePeriod: Duration = 1.hours,
    )

    /**
     * Returns the ids of the accounts that have a directory.
     */
    suspend fun accountIds(): Set<String>

    /**
     * Deletes the directory of the account.
     */
    suspend fun purge(
        accountId: String,
    )
}

/**
 * A copy that is being made: the [writer] seals it under the [key] into
 * the file [fileId]. Closing it closes the writer, which borrows the key,
 * then wipes the key.
 */
class OfflineAttachmentNewCopy(
    val fileId: String,
    /** The random key of this copy only; store it with the copy. */
    val key: ByteArray,
    val writer: DownloadWriter.SealedFileWriter,
) : AutoCloseable {
    override fun close() {
        writer.close()
        key.fill(0)
    }
}

/** The next sweep removes any file left behind after its binding was cleared. */
internal suspend fun OfflineAttachmentFileStore.deleteQuietly(
    accountId: String,
    fileId: String,
    logRepository: LogRepository,
) {
    runCatchingNonFatal { delete(accountId, fileId) }
        .onFailure { e ->
            logRepository.postFailure(
                tag = "OfflineAttachmentFileStore",
                message = "Failed to delete an offline attachment copy",
                failure = e,
            )
        }
}
