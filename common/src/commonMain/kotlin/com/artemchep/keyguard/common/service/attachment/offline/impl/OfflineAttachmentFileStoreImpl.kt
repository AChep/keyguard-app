package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentDirProvider
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentNewCopy
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.crypto.OpeningSource
import com.artemchep.keyguard.nativecrypto.SealedPieces
import com.artemchep.keyguard.util.io.LocalPath
import com.artemchep.keyguard.util.io.artifact.SweepStatus
import com.artemchep.keyguard.util.io.artifact.isReservedTemporaryArtifactName
import com.artemchep.keyguard.util.io.artifact.sweepTemporaryArtifacts
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.SyncLevel
import com.artemchep.keyguard.util.io.atomic.SynchronizationPolicy
import com.artemchep.keyguard.util.io.delete
import com.artemchep.keyguard.util.io.isStaleAt
import com.artemchep.keyguard.util.io.source
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.time.Clock
import kotlin.time.Duration

/**
 * The associated data of the pieces of an offline copy: the label
 * `kg-offline/v1/piece` and a zero byte, with no context. Native blobs
 * have `kg-native/v1/blob`, so neither opens as the other.
 */
internal val OFFLINE_COPY_ASSOCIATED_DATA: ByteArray =
    "kg-offline/v1/piece".encodeToByteArray() + byteArrayOf(0)

class OfflineAttachmentFileStoreImpl(
    private val dirProvider: OfflineAttachmentDirProvider,
    private val cryptoGenerator: CryptoGenerator,
) : OfflineAttachmentFileStore {
    override suspend fun newCopy(
        accountId: String,
    ): OfflineAttachmentNewCopy = withContext(Dispatchers.IO) {
        // Resolve first, so an invalid account id touches nothing.
        val directory = dirProvider.get(accountId)
        val fileId = cryptoGenerator.uuid()
        val destination = directory.resolve(fileName(fileId))
        dirProvider.prepareForWrite()
        // A key seals one file only, see SealedPieces.
        val key = cryptoGenerator.seed(length = SealedPieces.KEY_SIZE)
        // The writer publishes the sealed file atomically from an owner-only
        // temporary sibling, which only ever holds sealed pieces.
        val writer = DownloadWriter.SealedFileWriter(
            destination = destination,
            key = key,
            associatedData = OFFLINE_COPY_ASSOCIATED_DATA,
            synchronization = SynchronizationPolicy.Prefer(
                preferred = SyncLevel.FileAndNamespaceSynchronized,
                minimum = SyncLevel.FileSynchronized,
            ),
        )
        OfflineAttachmentNewCopy(
            fileId = fileId,
            key = key,
            writer = writer,
        )
    }

    override suspend fun openPlaintext(
        accountId: String,
        fileId: String,
        key: ByteArray,
    ): Source = withContext(Dispatchers.IO) {
        val path = filePath(accountId, fileId)
        // A copy never changes once written, so the size
        // stays that of the file that is opened.
        val storedSize = SystemFileSystem.metadataOrNull(path.toKotlinxIoPath())
            ?.size
            ?: throw IOException("Offline attachment copy is gone.")
        OpeningSource(
            input = path.source().buffered(),
            storedSize = storedSize,
            key = key,
            associatedData = OFFLINE_COPY_ASSOCIATED_DATA,
        ).buffered()
    }

    override suspend fun exists(
        accountId: String,
        fileId: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val path = filePath(accountId, fileId).toKotlinxIoPath()
        SystemFileSystem.metadataOrNull(path)?.isRegularFile == true
    }

    override suspend fun delete(
        accountId: String,
        fileId: String,
    ): Unit = withContext(Dispatchers.IO) {
        filePath(accountId, fileId).delete()
    }

    override suspend fun sweep(
        accountId: String,
        referencedFileIds: Set<String>,
        gracePeriod: Duration,
    ): Unit = withContext(Dispatchers.IO) {
        require(!gracePeriod.isNegative()) {
            "Offline attachment sweep grace period must not be negative."
        }
        val directory = dirProvider.get(accountId).path
        val olderThan = Clock.System.now() - gracePeriod
        // Every deletion is attempted on its own: a file that
        // can not be deleted keeps no other one around.
        val failures = mutableListOf<Throwable>()
        directory
            .toKotlinxIoPath()
            .takeIf(SystemFileSystem::exists)
            ?.let(SystemFileSystem::list)
            .orEmpty()
            .filter { path ->
                val fileId = fileIdOrNull(path.name)
                fileId != null && fileId !in referencedFileIds
            }
            .forEach { path ->
                runCatchingNonFatal {
                    if (LocalPath(path.toString()).isStaleAt(olderThan)) {
                        SystemFileSystem.delete(path, mustExist = false)
                    }
                }.onFailure(failures::add)
            }

        runCatchingNonFatal { sweepTemporaryArtifacts(directory, gracePeriod) }
            .onSuccess { report ->
                if (report.status != SweepStatus.Complete) {
                    failures += IOException(
                        "Offline attachment temporary sweep was not complete: " +
                            "status=${report.status}, firstFailure=${report.firstFailure}",
                    )
                }
            }
            .onFailure(failures::add)
        // Reported once all of the sweep ran: the first failure
        // with the others suppressed.
        val failure = failures.firstOrNull()
        if (failure != null) {
            failures.drop(1).forEach(failure::addSuppressed)
            throw failure
        }
    }

    override suspend fun accountIds(): Set<String> = withContext(Dispatchers.IO) {
        dirProvider.root().path
            .toKotlinxIoPath()
            .takeIf(SystemFileSystem::exists)
            ?.let(SystemFileSystem::list)
            .orEmpty()
            .map { path -> path.name }
            .filterNot(::isReservedTemporaryArtifactName)
            .toSet()
    }

    override suspend fun purge(
        accountId: String,
    ): Unit = withContext(Dispatchers.IO) {
        val directory = dirProvider.get(accountId).path
        deleteDirectory(directory.toKotlinxIoPath())
    }

    private suspend fun filePath(
        accountId: String,
        fileId: String,
    ): LocalPath = dirProvider
        .get(accountId)
        .resolve(fileName(fileId))
        .path
}

private const val FILE_SUFFIX = ".bin"

private fun fileName(
    fileId: String,
) = AtomicPathComponent.parse("$fileId$FILE_SUFFIX")

private fun fileIdOrNull(
    name: String,
): String? = name
    .takeIf { it.endsWith(FILE_SUFFIX) && !isReservedTemporaryArtifactName(it) }
    ?.removeSuffix(FILE_SUFFIX)

/**
 * Deletes the [directory] with the files in it. A link is deleted
 * itself and never followed.
 */
private fun deleteDirectory(
    directory: Path,
) {
    // Deleting first removes a link or an empty directory as it is.
    // Only a directory with entries fails, and is emptied first.
    try {
        SystemFileSystem.delete(directory, mustExist = false)
        return
    } catch (_: IOException) {
        // Not empty.
    }
    SystemFileSystem.list(directory).forEach { child ->
        SystemFileSystem.delete(child, mustExist = false)
    }
    SystemFileSystem.delete(directory, mustExist = false)
}
