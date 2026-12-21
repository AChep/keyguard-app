package com.artemchep.keyguard.util.io.spool

import kotlinx.io.IOException
import kotlinx.io.Sink
import kotlinx.io.Source

internal const val BYTE_SNAPSHOT_TRANSFER_BYTES = 64 * 1024
private const val MAX_CONSECUTIVE_ZERO_READS = 16

/** Validates the arguments of [ByteSnapshotReader.readAt]. */
fun requireSnapshotReadRange(position: Long, data: ByteArray, startIndex: Int, endIndex: Int) {
    require(position >= 0L) { "Snapshot read position must not be negative" }
    require(startIndex >= 0 && endIndex >= startIndex && endIndex <= data.size) {
        "Snapshot read array range is invalid"
    }
}

/** Copies this snapshot without taking ownership of [output]. */
fun ByteSnapshot.copyTo(output: Sink, checkCancellation: () -> Unit = {}) {
    checkCancellation()
    openSource().use { input ->
        input.copyTo(
            output = output,
            transfer = ByteArray(BYTE_SNAPSHOT_TRANSFER_BYTES),
            checkCancellation = checkCancellation,
        )
    }
}

/**
 * Copies this source to [output] until it is exhausted, without taking
 * ownership of either. The [transfer] buffer is zeroed afterwards.
 */
fun Source.copyTo(
    output: Sink,
    transfer: ByteArray = ByteArray(BYTE_SNAPSHOT_TRANSFER_BYTES),
    checkCancellation: () -> Unit = {},
) {
    var consecutiveZeroReads = 0
    try {
        while (true) {
            checkCancellation()
            val length = readAtMostTo(transfer)
            checkCancellation()
            if (length < 0) break
            if (length == 0) {
                consecutiveZeroReads += 1
                if (consecutiveZeroReads > MAX_CONSECUTIVE_ZERO_READS) {
                    throw IOException("Source made no progress while reading")
                }
            } else {
                consecutiveZeroReads = 0
                output.write(transfer, 0, length)
            }
        }
    } finally {
        transfer.fill(0)
    }
}

/**
 * Runs [write] against this store's sink, then seals the store. The writer is
 * always closed. If closing it fails after sealing, this helper closes the
 * snapshot. The caller owns the returned snapshot and must close it.
 */
@Suppress("TooGenericExceptionCaught")
inline fun ByteStoreWriter.buildSnapshot(write: (Sink) -> Unit): ByteSnapshot {
    var snapshot: ByteSnapshot? = null
    try {
        return use { writer ->
            writer.sink().use(write)
            writer.seal().also { snapshot = it }
        }
    } catch (error: Throwable) {
        runCatching { snapshot?.close() }
            .exceptionOrNull()
            ?.let(error::addSuppressed)
        throw error
    }
}

/**
 * Runs [write] against this store's sink and, once it completes, copies the
 * staged bytes to [output]. Returns [write]'s result. [output] is flushed but
 * not closed; the store and snapshot are always released.
 */
inline fun <T> ByteStoreWriter.stageTo(
    output: Sink,
    noinline checkCancellation: () -> Unit = {},
    write: (Sink) -> T,
): T = use { writer ->
    checkCancellation()
    val result = writer.sink().use(write)
    checkCancellation()
    writer.seal().use { snapshot ->
        snapshot.copyTo(output, checkCancellation)
    }
    checkCancellation()
    output.flush()
    checkCancellation()
    result
}

/**
 * Uses [buildSnapshot] to stage [write], then runs [verify] against a fresh
 * source of the sealed bytes. If closing the writer fails, [buildSnapshot]
 * closes the snapshot and verification never starts.
 *
 * The snapshot escapes only when verification succeeds: a failing [verify]
 * closes the snapshot and rethrows, so unverified bytes can never be
 * published. This is the stage → verify → release pattern used before
 * trusting an encode, a decrypt, or any other transformation whose output
 * must be proven readable before it replaces good data.
 *
 * [verify] is caller-provided, so cleanup must handle and rethrow every throwable.
 */
@Suppress("TooGenericExceptionCaught")
inline fun ByteStoreWriter.buildVerifiedSnapshot(
    write: (Sink) -> Unit,
    verify: (Source) -> Unit,
): ByteSnapshot {
    val snapshot = buildSnapshot(write)
    try {
        snapshot.openSource().use(verify)
        return snapshot
    } catch (error: Throwable) {
        runCatching { snapshot.close() }
            .exceptionOrNull()
            ?.let(error::addSuppressed)
        throw error
    }
}
