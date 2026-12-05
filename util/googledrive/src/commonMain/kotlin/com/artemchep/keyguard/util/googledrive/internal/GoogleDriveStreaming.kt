package com.artemchep.keyguard.util.googledrive.internal

import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.asSource
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSource
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.readByteArray

/*
 * Ported from util/s3: utility modules stay independent of each other.
 */

/**
 * Executes a streaming request and returns the [Source] built by [transform].
 *
 * HttpClient.request() saves the complete response body before returning,
 * so the request is kept active until the source reaches EOF or closes.
 */
@Suppress("TooGenericExceptionCaught")
@OptIn(InternalCoroutinesApi::class)
internal suspend fun HttpClient.requestGoogleDriveStreamingSource(
    operation: GoogleDriveOperation,
    fileId: String,
    url: String,
    configure: HttpRequestBuilder.() -> Unit,
    transform: suspend (HttpResponse) -> Source,
): Source {
    val result = CompletableDeferred<Source>()
    val callerJob = currentCoroutineContext()[Job]
    val requestJob = launch {
        try {
            prepareRequest(url, configure).execute { response ->
                val finished = CompletableDeferred<Unit>()
                val source = transform(response).completeWith(
                    finished = finished,
                    callerJob = callerJob,
                    operation = operation,
                    fileId = fileId,
                )
                if (!result.complete(source)) {
                    source.close()
                    return@execute
                }
                finished.await()
            }
        } catch (e: GoogleDriveException) {
            result.completeExceptionally(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            result.completeExceptionally(GoogleDriveException.Transient(operation, fileId, cause = e))
        }
    }
    val cancellationHandle = callerJob?.invokeOnCompletion(
        onCancelling = true,
        invokeImmediately = true,
    ) { cause ->
        if (cause != null) {
            requestJob.cancel(CancellationException("Google Drive caller cancelled", cause))
        }
    }
    requestJob.invokeOnCompletion { cause ->
        cancellationHandle?.dispose()
        if (cause != null) {
            // A closed client can cancel launch before its body ever runs.
            // Always release the caller waiting for response headers.
            val failure = if (callerJob?.isCancelled == true) {
                callerJob.getCancellationException()
            } else {
                GoogleDriveException.Transient(operation, fileId, cause = cause)
            }
            result.completeExceptionally(failure)
        }
    }
    return try {
        result.await()
    } catch (e: CancellationException) {
        requestJob.cancel(e)
        throw e
    }
}

/** Streams the response body, mapping transport failures to [GoogleDriveException.Transient]. */
internal suspend fun HttpResponse.googleDriveBodySource(
    operation: GoogleDriveOperation,
    fileId: String,
): Source {
    val upstream = mapGoogleDriveTransportException(operation, fileId) {
        bodyAsChannel().asSource()
    }
    return object : RawSource {
        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long = mapGoogleDriveTransportException(operation, fileId) {
            upstream.readAtMostTo(sink, byteCount)
        }

        override fun close() {
            mapGoogleDriveTransportException(operation, fileId) {
                upstream.close()
            }
        }
    }.buffered()
}

@Suppress("TooGenericExceptionCaught")
internal inline fun <T> mapGoogleDriveTransportException(
    operation: GoogleDriveOperation,
    fileId: String?,
    block: () -> T,
): T = try {
    block()
} catch (e: GoogleDriveException) {
    throw e
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw GoogleDriveException.Transient(operation, fileId, cause = e)
}

@Suppress("TooGenericExceptionCaught")
@OptIn(InternalCoroutinesApi::class)
private fun Source.completeWith(
    finished: CompletableDeferred<Unit>,
    callerJob: Job?,
    operation: GoogleDriveOperation,
    fileId: String,
): Source = object : RawSource {
    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long = try {
        this@completeWith.readAtMostTo(sink, byteCount).also { read ->
            if (read == -1L) {
                finished.complete(Unit)
            }
        }
    } catch (e: Exception) {
        finished.complete(Unit)
        if (callerJob?.isCancelled == true) {
            throw callerJob.getCancellationException()
        }
        if (e !is GoogleDriveException &&
            (e is CancellationException || e.cancellationCauseOrNull() != null)
        ) {
            // The request coroutine was torn down while the caller is
            // still active: this is a transport failure of the stream,
            // not a cancellation of the caller.
            throw GoogleDriveException.Transient(operation, fileId, cause = e)
        }
        throw e
    }

    override fun close() {
        try {
            this@completeWith.close()
        } finally {
            finished.complete(Unit)
        }
    }
}.buffered()

private fun Throwable.cancellationCauseOrNull(): CancellationException? =
    generateSequence(this) { current -> current.cause?.takeUnless { it === current } }
        .filterIsInstance<CancellationException>()
        .firstOrNull()

/**
 * Reads a response body of at most [maxBytes] as UTF-8. Metadata
 * responses are small; a larger one is not a Drive response.
 */
internal suspend fun HttpResponse.readGoogleDriveText(
    operation: GoogleDriveOperation,
    fileId: String?,
    maxBytes: Long,
): String {
    val channel = bodyAsChannel()
    try {
        val bytes = mapGoogleDriveTransportException(operation, fileId) {
            channel.readBuffer(maxBytes + 1L).readByteArray()
        }
        if (bytes.size > maxBytes) {
            throw GoogleDriveException.Protocol(operation, fileId, "response is too large")
        }
        return try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (e: CharacterCodingException) {
            throw GoogleDriveException.Protocol(operation, fileId, "response is not valid UTF-8", cause = e)
        }
    } finally {
        if (!channel.isClosedForRead) {
            channel.cancel(CancellationException("Stopped reading a bounded Google Drive response"))
        }
    }
}

/** Reads the error body of a failed request, if there is a readable one. */
internal suspend fun HttpResponse.readGoogleDriveErrorText(
    operation: GoogleDriveOperation,
    fileId: String?,
): String? = try {
    readGoogleDriveText(operation, fileId, MAX_ERROR_RESPONSE_BYTES)
} catch (_: GoogleDriveException) {
    null
} catch (_: IOException) {
    null
}

private const val MAX_ERROR_RESPONSE_BYTES = 64L * 1024L
