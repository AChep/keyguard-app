package com.artemchep.keyguard.common.service.download

import com.artemchep.keyguard.common.service.crypto.FileEncryptionCodec
import com.artemchep.keyguard.common.service.staging.SpoolLimits
import com.artemchep.keyguard.common.service.staging.StagingPurpose
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.crypto.sealTo
import com.artemchep.keyguard.nativecrypto.SealedPieces
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryPermissions
import com.artemchep.keyguard.util.io.atomic.AtomicFileDestination
import com.artemchep.keyguard.util.io.atomic.AtomicFilePermissions
import com.artemchep.keyguard.util.io.atomic.AtomicPublicationPolicy
import com.artemchep.keyguard.util.io.atomic.AtomicWriteOptions
import com.artemchep.keyguard.util.io.atomic.ExistingParentLinkPolicy
import com.artemchep.keyguard.util.io.atomic.ParentDirectoryPolicy
import com.artemchep.keyguard.util.io.atomic.ReplacementAccessPolicy
import com.artemchep.keyguard.util.io.atomic.SyncLevel
import com.artemchep.keyguard.util.io.atomic.SynchronizationPolicy
import com.artemchep.keyguard.util.io.atomic.writeFileAtomically
import com.artemchep.keyguard.util.io.atomic.writePrivatelyAtomically
import com.artemchep.keyguard.util.io.spool.stageTo
import com.artemchep.keyguard.util.io.toFileUriString
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered

internal const val DOWNLOAD_PLAINTEXT_MEMORY_LIMIT_BYTES: Long = 2L * 1024L * 1024L
internal const val DOWNLOAD_PLAINTEXT_MAXIMUM_BYTES: Long = 16L * 1024L * 1024L * 1024L

private const val DOWNLOAD_TRANSFER_BUFFER_BYTES = 64 * 1024
private const val MAX_CONSECUTIVE_ZERO_READS = 16

private val DOWNLOAD_ATOMIC_WRITE_OPTIONS = AtomicWriteOptions(
    publication = AtomicPublicationPolicy.Replace(
        access = ReplacementAccessPolicy.UseRequestedPermissions(
            permissions = AtomicFilePermissions.ProcessDefault,
        ),
    ),
    parentDirectories = ParentDirectoryPolicy.CreateMissing(
        permissions = AtomicDirectoryPermissions.ProcessDefault,
    ),
    existingParentLinks = ExistingParentLinkPolicy.Reject,
    synchronization = SynchronizationPolicy.Required(
        SyncLevel.FileSynchronized,
    ),
)

/**
 * Where a download goes.
 *
 * A failed write publishes nothing to an atomic writer, which then takes another write, such as
 * the fallback of a broken offline copy. A [SealedFileWriter] is the exception: it takes one write,
 * as its key must not encrypt twice. A [SinkWriter] keeps what reached it before the failure. See
 * [takesWriteAfterFailure].
 */
sealed interface DownloadWriter {
    data class LocalPathWriter(
        val destination: AtomicFileDestination,
    ) : DownloadWriter {
        val path
            get() = destination.path
    }

    data class SinkWriter(
        val sink: Sink,
    ) : DownloadWriter

    /**
     * Seals what it is given into an owner-only file at [destination], in the piece format of
     * [SealedPieces] under [key] and with the [associatedData], so no plaintext reaches the
     * disk. The file is published atomically once the whole content is sealed: a failed
     * write publishes nothing.
     *
     * The nonces of the pieces are the same in every file, so a key must seal one file only:
     * the writer takes one write, failed or not, as the pieces of a failed write were on disk
     * too. The writer borrows the [key]: the caller wipes it once the writer is closed.
     */
    class SealedFileWriter(
        val destination: AtomicFileDestination,
        private val key: ByteArray,
        private val associatedData: ByteArray,
        private val synchronization: SynchronizationPolicy,
    ) : DownloadWriter, AutoCloseable {
        private var started = false

        private var closed = false

        /** The size of the file the write published, `null` until a write succeeds. */
        var plainSize: Long? = null
            private set

        internal fun seal(
            checkCancellation: () -> Unit,
            write: (Sink) -> Unit,
        ) {
            check(!closed) { "Sealed file writer is closed" }
            check(!started) { "Sealed file writer has already been written" }
            started = true
            val result = writePrivatelyAtomically(
                destination = destination,
                parentDirectories = ParentDirectoryPolicy.CreateMissing(
                    permissions = AtomicDirectoryPermissions.OwnerOnly,
                ),
                synchronization = synchronization,
                checkCancellation = checkCancellation,
            ) { output ->
                sealTo(output, key, associatedData, write = write)
            }
            // Published: a temporary file left behind is swept later.
            plainSize = result.value
        }

        /** Takes no write from now on, so the caller may wipe the key. */
        override fun close() {
            closed = true
        }
    }
}

/**
 * Whether the writer takes another write after a failed one, with nothing of the failed write
 * published. See [DownloadWriter].
 */
internal val DownloadWriter.takesWriteAfterFailure: Boolean
    get() = when (this) {
        // Atomic: a failed write publishes nothing.
        is DownloadWriter.LocalPathWriter -> true
        // A failed capture keeps nothing.
        is DownloadSnapshotWriter -> true
        // What reached the sink stays there.
        is DownloadWriter.SinkWriter -> false
        // One write only: its key must not encrypt twice.
        is DownloadWriter.SealedFileWriter -> false
    }

fun DownloadWriter.writeBytes(data: ByteArray) {
    when (this) {
        is DownloadWriter.LocalPathWriter -> {
            writeAtomically { sink ->
                sink.write(data)
            }
        }

        is DownloadWriter.SinkWriter -> {
            sink.write(data)
            sink.flush()
        }

        is DownloadSnapshotWriter -> capture { sink, _ -> sink.write(data) }

        is DownloadWriter.SealedFileWriter -> seal(checkCancellation = {}) { sink -> sink.write(data) }
    }
}

fun DownloadWriter.locationUri(): String? = when (this) {
    is DownloadWriter.LocalPathWriter -> path.toFileUriString()
    is DownloadWriter.SinkWriter -> null
    is DownloadSnapshotWriter -> null
    // Never exposes where the sealed file is.
    is DownloadWriter.SealedFileWriter -> null
}

/**
 * Publishes a source whose authenticity and completeness have already been
 * established by its producer. Unlike [writeSource], sink destinations do not
 * need another provisional-plaintext spool.
 */
internal fun DownloadWriter.writeVerifiedSource(
    source: Source,
    checkCancellation: () -> Unit = {},
    onProgress: (downloaded: Long) -> Unit = {},
) {
    // The copy loop already checks for cancellation before every read, so the
    // destination sink does not need its own cancellation-checking wrapper.
    fun copyVerifiedTo(output: Sink, check: () -> Unit = checkCancellation) {
        source.copyTo(
            output = output,
            checkCancellation = check,
            onProgress = onProgress,
        )
        output.flush()
    }

    when (this) {
        is DownloadWriter.LocalPathWriter -> {
            writeAtomically(checkCancellation) { output ->
                copyVerifiedTo(output)
            }
        }

        is DownloadWriter.SinkWriter -> {
            copyVerifiedTo(sink)
        }

        is DownloadSnapshotWriter -> capture(checkCancellation) { output, check ->
            copyVerifiedTo(output, check)
        }

        is DownloadWriter.SealedFileWriter -> seal(checkCancellation) { output ->
            copyVerifiedTo(output)
        }
    }
}

internal fun DownloadWriter.writeSource(
    source: Source,
    key: ByteArray?,
    fileEncryptionCodec: FileEncryptionCodec,
    stagingSpoolFactory: StagingSpoolFactory,
    checkCancellation: () -> Unit = {},
) {
    fun writeCheckedPlaintextTo(output: Sink) {
        output.withCancellationChecks(checkCancellation).use { checkedOutput ->
            source.writePlaintextTo(
                output = checkedOutput,
                key = key,
                fileEncryptionCodec = fileEncryptionCodec,
                checkCancellation = checkCancellation,
            )
        }
    }

    when (this) {
        is DownloadWriter.LocalPathWriter -> {
            writeAtomically(checkCancellation) { output ->
                writeCheckedPlaintextTo(output)
            }
        }

        is DownloadWriter.SinkWriter -> {
            sink.withCancellationChecks(checkCancellation).use { output ->
                createDownloadPlaintextSpool(stagingSpoolFactory, checkCancellation)
                    .stageTo(output, checkCancellation) { stagedOutput ->
                        writeCheckedPlaintextTo(stagedOutput)
                    }
            }
        }

        is DownloadSnapshotWriter -> capture(checkCancellation) { output, check ->
            source.writePlaintextTo(
                output = output,
                key = key,
                fileEncryptionCodec = fileEncryptionCodec,
                checkCancellation = check,
            )
        }

        // The codec writes the plaintext once its MAC checks, and
        // what it writes is sealed before it reaches the private
        // temporary file, so no spool is needed.
        is DownloadWriter.SealedFileWriter -> seal(checkCancellation) { output ->
            writeCheckedPlaintextTo(output)
        }
    }
}

private fun createDownloadPlaintextSpool(
    stagingSpoolFactory: StagingSpoolFactory,
    checkCancellation: () -> Unit,
) = stagingSpoolFactory.create(
    purpose = StagingPurpose.DownloadSinkPlaintext,
    limits = SpoolLimits(
        memoryBytes = DOWNLOAD_PLAINTEXT_MEMORY_LIMIT_BYTES,
        maximumBytes = DOWNLOAD_PLAINTEXT_MAXIMUM_BYTES,
    ),
    checkCancellation = checkCancellation,
    limitExceeded = { limit ->
        IOException("Downloaded plaintext exceeds the supported staging limit of $limit bytes")
    },
)

private fun Source.writePlaintextTo(
    output: Sink,
    key: ByteArray?,
    fileEncryptionCodec: FileEncryptionCodec,
    checkCancellation: () -> Unit,
) {
    checkCancellation()
    if (key != null) {
        fileEncryptionCodec.decrypt(
            input = this,
            output = output,
            key = key,
            checkCancellation = checkCancellation,
        )
    } else {
        copyTo(
            output = output,
            checkCancellation = checkCancellation,
        )
    }
    checkCancellation()
}

private fun Source.copyTo(
    output: Sink,
    checkCancellation: () -> Unit,
    onProgress: (downloaded: Long) -> Unit = {},
) {
    val buffer = ByteArray(DOWNLOAD_TRANSFER_BUFFER_BYTES)
    var consecutiveZeroReads = 0
    var downloaded = 0L
    try {
        while (true) {
            checkCancellation()
            val length = readAtMostTo(buffer)
            checkCancellation()
            if (length < 0) break
            if (length == 0) {
                consecutiveZeroReads += 1
                if (consecutiveZeroReads > MAX_CONSECUTIVE_ZERO_READS) {
                    throw IOException("Download source made no progress while reading")
                }
            } else {
                consecutiveZeroReads = 0
                output.write(buffer, 0, length)
                downloaded += length
                onProgress(downloaded)
            }
        }
    } finally {
        buffer.fill(0)
    }
}

private fun DownloadWriter.LocalPathWriter.writeAtomically(
    checkCancellation: () -> Unit = {},
    write: (Sink) -> Unit,
) {
    writeFileAtomically(
        destination = destination,
        options = DOWNLOAD_ATOMIC_WRITE_OPTIONS,
        checkCancellation = checkCancellation,
        write = write,
    ).receipt.requireCleanupComplete()
}

private fun Sink.withCancellationChecks(
    checkCancellation: () -> Unit,
): Sink = object : RawSink {
    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        checkCancellation()
        this@withCancellationChecks.write(source, byteCount)
    }

    override fun flush() {
        checkCancellation()
        this@withCancellationChecks.flush()
    }

    // The wrapper owns its buffer, but the caller continues to own the
    // underlying destination sink.
    override fun close() = Unit
}.buffered()
