package com.artemchep.keyguard.util.googledrive.internal

import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlin.concurrent.Volatile

/*
 * Ported from util/s3: utility modules stay independent of each other.
 */

/** Remembers the failure of [upstream], to tell it apart from a failure of the body. */
@Suppress("TooGenericExceptionCaught")
internal class FailureRecordingSink(
    private val upstream: RawSink,
) : RawSink {
    @Volatile
    var failure: Throwable? = null
        private set

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) = recordFailure { upstream.write(source, byteCount) }

    override fun flush() = recordFailure { upstream.flush() }

    override fun close() = recordFailure { upstream.close() }

    private inline fun recordFailure(
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Throwable) {
            failure = e
            throw e
        }
    }
}

/** Fails an upload whose body does not produce exactly [length] bytes, before any extra byte is sent. */
internal class ExactLengthSink(
    private val upstream: RawSink,
    private val length: Long,
) : RawSink {
    private var written = 0L

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        check(byteCount <= length - written) {
            "Google Drive upload body produced more than $length bytes."
        }
        upstream.write(source, byteCount)
        written += byteCount
    }

    override fun flush() = upstream.flush()

    override fun close() = upstream.close()

    fun checkComplete() = check(written == length) {
        "Google Drive upload body produced $written bytes instead of $length."
    }
}
