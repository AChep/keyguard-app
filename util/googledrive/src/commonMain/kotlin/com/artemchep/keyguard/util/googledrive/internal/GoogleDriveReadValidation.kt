package com.artemchep.keyguard.util.googledrive.internal

import com.artemchep.keyguard.util.googledrive.GoogleDriveByteRange
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.util.AttributeKey
import io.ktor.util.Attributes
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.Source
import kotlinx.io.buffered

/*
 * Ported from util/s3: utility modules stay independent of each other.
 */

/**
 * Checks the headers of a successful download and returns the number of
 * body bytes to expect, or null when the server did not say.
 */
internal fun validateGoogleDriveReadHeaders(
    headers: Headers,
    fileId: String,
    range: GoogleDriveByteRange?,
): Long? {
    val httpSizeHeader = headers[HttpHeaders.ContentLength]
    val httpSize = httpSizeHeader?.toLongOrNull()
    if (httpSizeHeader != null && (httpSize == null || httpSize < 0L)) {
        throw inconsistentRead(fileId, "download returned an invalid Content-Length")
    }
    if (range == null) {
        return httpSize
    }
    val rangeSize = validateContentRange(headers, fileId, range)
    if (httpSize != null && httpSize != rangeSize) {
        throw inconsistentRead(fileId, "download Content-Length did not match its Content-Range")
    }
    return rangeSize
}

/**
 * Fails when the HTTP engine decoded a `Content-Encoding` and so changed
 * the file bytes. Engines such as Darwin decode regardless of the
 * `Accept-Encoding` request header, and Ktor records what they removed.
 */
internal fun validateGoogleDriveBodyEncoding(
    attributes: Attributes,
    fileId: String,
) {
    val decoded = attributes.getOrNull(DECODED_CONTENT_ENCODINGS)
        .orEmpty()
        .flatMap { it.split(',') }
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.equals("identity", ignoreCase = true) }
    if (decoded.isNotEmpty()) {
        throw GoogleDriveException.Protocol(
            operation = GoogleDriveOperation.Download,
            fileId = fileId,
            detail = "the HTTP engine decoded the ${decoded.joinToString()} content encoding of the file",
        )
    }
}

@Suppress("ThrowsCount")
private fun validateContentRange(
    headers: Headers,
    fileId: String,
    range: GoogleDriveByteRange,
): Long {
    val contentRange = headers[HttpHeaders.ContentRange]
        ?.let(::parseContentRangeOrNull)
        ?: throw inconsistentRead(fileId, "partial download returned an invalid or missing Content-Range")
    if (contentRange.start != range.offset) {
        throw inconsistentRead(fileId, "partial download started at the wrong offset")
    }
    val requestedEnd = range.endInclusiveOrNull()
    val resourceSize = contentRange.resourceSize
    val expectedRangeEnd = if (resourceSize != null) {
        // A satisfiable range ends at EOF when its requested end is larger.
        minOf(requestedEnd ?: Long.MAX_VALUE, resourceSize - 1L)
    } else {
        requestedEnd
    }
    if (expectedRangeEnd != null && contentRange.endInclusive != expectedRangeEnd) {
        throw inconsistentRead(fileId, "partial download did not return the requested byte range")
    }
    return contentRange.endInclusive - contentRange.start + 1L
}

/** Fails the read when the body is shorter or longer than [expectedSize]. */
internal fun validatingGoogleDriveBodySource(
    upstream: Source,
    fileId: String,
    expectedSize: Long?,
): Source {
    if (expectedSize == null) {
        return upstream
    }
    return object : RawSource {
        private val scratch = Buffer()
        private var delivered = 0L

        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            val remaining = expectedSize - delivered
            val read = if (byteCount == 0L) {
                0L
            } else {
                val limit = minOf(remaining, READ_VALIDATION_CHUNK_SIZE) + 1L
                upstream.readAtMostTo(scratch, minOf(byteCount, READ_VALIDATION_CHUNK_SIZE, limit))
            }
            when {
                read == -1L && remaining != 0L ->
                    throw inconsistentRead(fileId, "download ended after $delivered of $expectedSize bytes")
                read > remaining ->
                    throw inconsistentRead(fileId, "download returned more than $expectedSize bytes")
                read > 0L -> {
                    sink.write(scratch, read)
                    delivered += read
                }
            }
            return read
        }

        override fun close() {
            upstream.close()
        }
    }.buffered()
}

/** Ends the read after the first [limit] bytes of [upstream]. */
internal fun limitedGoogleDriveBodySource(
    upstream: Source,
    limit: Long,
): Source = object : RawSource {
    private var remaining = limit

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (remaining == 0L) {
            return -1L
        }
        val read = upstream.readAtMostTo(sink, minOf(byteCount, remaining))
        if (read > 0L) {
            remaining -= read
        }
        return read
    }

    override fun close() {
        upstream.close()
    }
}.buffered()

internal fun GoogleDriveByteRange.toHttpRangeHeader(): String {
    val end = endInclusiveOrNull()
    return if (end != null) "bytes=$offset-$end" else "bytes=$offset-"
}

private fun GoogleDriveByteRange.endInclusiveOrNull(): Long? = length?.let { offset + it - 1L }

private data class ContentRange(
    val start: Long,
    val endInclusive: Long,
    val resourceSize: Long?,
)

private fun parseContentRangeOrNull(
    value: String,
): ContentRange? {
    val match = CONTENT_RANGE_REGEX.matchEntire(value.trim())
    val start = match?.groupValues?.get(1)?.toLongOrNull()
    val endInclusive = match?.groupValues?.get(2)?.toLongOrNull()
    val resourceSizeValue = match?.groupValues?.get(3)
    val resourceSize = resourceSizeValue?.takeUnless { it == "*" }?.toLongOrNull()
    val valid = start != null && endInclusive != null && start >= 0L && endInclusive >= start &&
        endInclusive - start < Long.MAX_VALUE &&
        (resourceSizeValue == "*" || resourceSize != null && resourceSize > 0L && endInclusive < resourceSize)
    return if (valid) ContentRange(start, endInclusive, resourceSize) else null
}

private fun inconsistentRead(
    fileId: String,
    detail: String,
) = GoogleDriveException.Protocol(
    operation = GoogleDriveOperation.Download,
    fileId = fileId,
    detail = detail,
    retryable = true,
)

private const val READ_VALIDATION_CHUNK_SIZE = 8_192L

/** The key of `dropCompressionHeaders` in Ktor's client utilities. */
private val DECODED_CONTENT_ENCODINGS = AttributeKey<MutableList<String>>("DecompressionListAttribute")

private val CONTENT_RANGE_REGEX = Regex(
    pattern = "bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)",
    option = RegexOption.IGNORE_CASE,
)
