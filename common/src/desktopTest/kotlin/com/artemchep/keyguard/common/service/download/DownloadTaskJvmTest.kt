package com.artemchep.keyguard.common.service.download

import arrow.core.Either
import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.service.crypto.FileEncryptionCodec
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.crypto.FileEncryptionFormat
import com.artemchep.keyguard.crypto.FileEncryptionCodecJvm
import com.artemchep.keyguard.crypto.TestPrivateTemporaryStorage
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.provider.bitwarden.transport.AccountHttpClient
import com.artemchep.keyguard.provider.bitwarden.transport.configureBitwardenMutualTlsClient
import com.artemchep.keyguard.test.withTempDirectory
import com.artemchep.keyguard.util.io.InternalKeyguardIoApi
import com.artemchep.keyguard.util.io.atomic.AtomicFileDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.cache.HttpCache
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import okio.buffer
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import okio.Buffer as OkioBuffer

private const val TEST_BYTE_PATTERN_MODULUS = 251
private const val FILE_ENCRYPTION_KEY_SIZE_BYTES = 64
private const val CALL_CANCELLATION_TIMEOUT_SECONDS = 5L

@Suppress("FunctionNaming")
class DownloadTaskJvmSuccessfulOutputTest {
    @Test
    fun `url loader bypasses installed response cache`() = runTest {
        val data = "payload".encodeToByteArray()
        var requestCount = 0
        val httpClient = HttpClient(
            MockEngine { request ->
                requestCount += 1
                assertEquals("no-store", request.headers[HttpHeaders.CacheControl])
                respond(
                    content = ByteReadChannel(data),
                    status = HttpStatusCode.OK,
                    headers = headersOf(
                        HttpHeaders.CacheControl,
                        "public, max-age=3600",
                    ),
                )
            },
        ) {
            install(HttpCache)
        }
        val task = DownloadTaskImpl(
            httpClient = httpClient,
            fileEncryptionCodec = CopyingFileEncryptionCodec(),
        )

        repeat(2) {
            val sink = Buffer()
            val complete = task
                .fileLoader(
                    url = "https://example.com/payload.bin",
                    key = null,
                    writer = DownloadWriter.SinkWriter(sink),
                )
                .filterIsInstance<DownloadProgress.Complete>()
                .single()

            assertIs<Either.Right<String?>>(complete.result)
            assertContentEquals(data, sink.readByteArray())
        }

        assertEquals(2, requestCount)
    }

    @Test
    fun `url loader follows a redirect off the account's servers without the certificate`() = runTest {
        val data = "payload".encodeToByteArray()
        val target = "https://storage.example.com/payload.bin?sig=1"
        val accountHttpClient = HttpClient(
            MockEngine { request ->
                assertEquals("vault.example.com", request.url.host)
                respond(
                    content = "",
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, target),
                )
            },
        ) {
            configureBitwardenMutualTlsClient(Json, setOf("vault.example.com:443"))
        }
        val storageRequests = mutableListOf<String>()
        val redirectHttpClient = HttpClient(
            MockEngine { request ->
                storageRequests += request.url.toString()
                respond(ByteReadChannel(data), HttpStatusCode.OK)
            },
        )
        val task = DownloadTaskImpl(
            client = AccountHttpClient(accountHttpClient, redirectHttpClient),
            fileEncryptionCodec = CopyingFileEncryptionCodec(),
        )

        val sink = Buffer()
        val complete = task
            .fileLoader(
                url = "https://vault.example.com/attachments/1/2?token=x",
                key = null,
                writer = DownloadWriter.SinkWriter(sink),
            )
            .filterIsInstance<DownloadProgress.Complete>()
            .single()

        assertIs<Either.Right<String?>>(complete.result)
        assertContentEquals(data, sink.readByteArray())
        assertEquals(listOf(target), storageRequests)
    }

    @Test
    fun `url loader writes local path download`() = runTest {
        withTempDirectory("download-task") { root ->
            val output = root.resolve("payload.bin")
            val data = "payload".encodeToByteArray()

            val task = downloadTask(
                responseBody = data,
            )

            val complete = task
                .fileLoader(
                    url = "https://example.com/payload.bin",
                    key = null,
                    writer = output.localPathWriter(),
                )
                .filterIsInstance<DownloadProgress.Complete>()
                .single()

            val result = assertIs<Either.Right<String?>>(complete.result)
            assertEquals(output.toFile().toURI().toString(), result.value)
            assertContentEquals(data, output.readBytes())
        }
    }

    @Test
    fun `url loader writes local path download with short filename`() = runTest {
        withTempDirectory("download-task") { root ->
            val output = root.resolve("a")
            val data = "payload".encodeToByteArray()

            val task = downloadTask(
                responseBody = data,
            )

            val complete = task
                .fileLoader(
                    url = "https://example.com/payload.bin",
                    key = null,
                    writer = output.localPathWriter(),
                )
                .filterIsInstance<DownloadProgress.Complete>()
                .single()

            val result = assertIs<Either.Right<String?>>(complete.result)
            assertEquals(output.toFile().toURI().toString(), result.value)
            assertContentEquals(data, output.readBytes())
        }
    }

    @Test
    fun `url loader writes unencrypted download to sink`() = runTest {
        val data = "payload".encodeToByteArray()
        val sink = Buffer()
        val task = downloadTask(responseBody = data)

        val complete = task
            .fileLoader(
                url = "https://example.com/payload.bin",
                key = null,
                writer = DownloadWriter.SinkWriter(sink),
            )
            .filterIsInstance<DownloadProgress.Complete>()
            .single()

        val result = assertIs<Either.Right<String?>>(complete.result)
        assertEquals(null, result.value)
        assertContentEquals(data, sink.readByteArray())
    }

    @Test
    fun `url loader flushes but does not close caller sink`() = runTest {
        val data = "payload".encodeToByteArray()
        val trackingSink = TrackingRawSink()
        val task = downloadTask(responseBody = data)

        val complete = task
            .fileLoader(
                url = "https://example.com/payload.bin",
                key = null,
                writer = DownloadWriter.SinkWriter(trackingSink.buffered()),
            )
            .filterIsInstance<DownloadProgress.Complete>()
            .single()

        assertIs<Either.Right<String?>>(complete.result)
        assertContentEquals(data, trackingSink.data.readByteArray())
        assertTrue(trackingSink.flushCount > 0)
        assertEquals(0, trackingSink.closeCount)
    }

    @OptIn(InternalKeyguardIoApi::class)
    @Test
    fun `url loader spills large plaintext before publishing to sink`() = runTest {
        val data = ByteArray(
            DOWNLOAD_PLAINTEXT_MEMORY_LIMIT_BYTES.toInt() + 1,
        ) { index ->
            (index % TEST_BYTE_PATTERN_MODULUS).toByte()
        }
        val sink = Buffer()
        val storage = TestPrivateTemporaryStorage()
        val task = downloadTask(
            responseBody = data,
            stagingSpoolFactory = DefaultStagingSpoolFactory.forTesting(
                scratchStorageFactory = { storage },
            ),
        )

        val complete = task
            .fileLoader(
                url = "https://example.com/payload.bin",
                key = null,
                writer = DownloadWriter.SinkWriter(sink),
            )
            .filterIsInstance<DownloadProgress.Complete>()
            .single()

        assertIs<Either.Right<String?>>(complete.result)
        assertContentEquals(data, sink.readByteArray())
        assertTrue(storage.storedByteCount >= data.size)
        assertEquals(1, storage.closeCount)
    }

    @Test
    fun `url loader decrypts download to sink with production encryptor`() = runTest {
        val plain = "plain payload".encodeToByteArray()
        val key = ByteArray(FILE_ENCRYPTION_KEY_SIZE_BYTES) { index -> index.toByte() }
        val fileEncryptionCodec = FileEncryptionCodecJvm(CryptoGeneratorJvm())
        val encrypted = fileEncryptionCodec.encrypt(plain, key)
        val sink = Buffer()
        val task = downloadTask(
            responseBody = encrypted,
            fileEncryptionCodec = fileEncryptionCodec,
        )

        val complete = task
            .fileLoader(
                url = "https://example.com/payload.bin",
                key = key,
                writer = DownloadWriter.SinkWriter(sink),
            )
            .filterIsInstance<DownloadProgress.Complete>()
            .single()

        assertIs<Either.Right<String?>>(complete.result)
        assertContentEquals(plain, sink.readByteArray())
    }
}

@Suppress("FunctionNaming")
class DownloadTaskJvmFailureAndEdgeCaseTest {
    @Test
    fun `url loader leaves sink untouched after failed decrypt`() = runTest {
        val original = "original".encodeToByteArray()
        val sink = Buffer().apply {
            write(original)
        }
        val task = downloadTask(
            responseBody = "encrypted".encodeToByteArray(),
            fileEncryptionCodec = FailingFileEncryptionCodec(),
        )

        val complete = task
            .fileLoader(
                url = "https://example.com/payload.bin",
                key = byteArrayOf(1),
                writer = DownloadWriter.SinkWriter(sink),
            )
            .filterIsInstance<DownloadProgress.Complete>()
            .single()

        assertIs<Either.Left<Throwable>>(complete.result)
        assertContentEquals(original, sink.readByteArray())
    }

    @Test
    fun `url loader creates empty local path file for empty response`() = runTest {
        withTempDirectory("download-task") { root ->
            val output = root.resolve("payload.bin")

            output.toFile().writeText("original")
            val task = downloadTask(responseBody = ByteArray(0))

            val complete = task
                .fileLoader(
                    url = "https://example.com/payload.bin",
                    key = null,
                    writer = output.localPathWriter(),
                )
                .filterIsInstance<DownloadProgress.Complete>()
                .single()

            assertIs<Either.Right<String?>>(complete.result)
            assertContentEquals(ByteArray(0), output.readBytes())
        }
    }

    @Test
    fun `byte array loader decrypts and writes local path download`() = runTest {
        withTempDirectory("download-task") { root ->
            // Longer than one read of the loader, so that it has to continue where it stopped.
            val plain = ByteArray(3 * 64 * 1024 + 1) { index ->
                (index % TEST_BYTE_PATTERN_MODULUS).toByte()
            }
            val key = ByteArray(FILE_ENCRYPTION_KEY_SIZE_BYTES) { index -> index.toByte() }
            val fileEncryptionCodec = FileEncryptionCodecJvm(CryptoGeneratorJvm())
            val task = downloadTask(
                responseBody = ByteArray(0),
                fileEncryptionCodec = fileEncryptionCodec,
            )

            val downloads = listOf<Pair<ByteArray?, ByteArray>>(
                key to fileEncryptionCodec.encrypt(plain, key),
                null to plain,
            )
            downloads.forEachIndexed { index, (downloadKey, data) ->
                val output = root.resolve("nested-$index").resolve("payload.bin")
                val complete = task
                    .fileLoader(
                        data = data,
                        key = downloadKey,
                        writer = output.localPathWriter(existingRoot = root),
                    )
                    .filterIsInstance<DownloadProgress.Complete>()
                    .single()

                val result = assertIs<Either.Right<String?>>(complete.result)
                assertEquals(output.toFile().toURI().toString(), result.value)
                assertContentEquals(plain, output.readBytes())
            }
        }
    }

    @Test
    fun `url loader preserves local path file after failed decrypt`() = runTest {
        withTempDirectory("download-task") { root ->
            val output = root.resolve("payload.bin")
            val data = "encrypted".encodeToByteArray()
            val original = "original".encodeToByteArray()

            output.toFile().writeBytes(original)
            val task = downloadTask(
                responseBody = data,
                fileEncryptionCodec = FailingFileEncryptionCodec(),
            )

            val complete = task
                .fileLoader(
                    url = "https://example.com/payload.bin",
                    key = byteArrayOf(1),
                    writer = output.localPathWriter(),
                )
                .filterIsInstance<DownloadProgress.Complete>()
                .single()

            assertIs<Either.Left<Throwable>>(complete.result)
            assertContentEquals(original, output.readBytes())
        }
    }

    @Test
    fun `url loader preserves http status failure`() = runTest {
        withTempDirectory("download-task") { root ->
            val output = root.resolve("payload.bin")
            val original = "original".encodeToByteArray()

            output.toFile().writeBytes(original)
            val task = downloadTask(
                responseBody = "missing".encodeToByteArray(),
                responseStatus = HttpStatusCode.NotFound,
            )

            val complete = task
                .fileLoader(
                    url = "https://example.com/payload.bin",
                    key = null,
                    writer = output.localPathWriter(),
                )
                .filterIsInstance<DownloadProgress.Complete>()
                .single()

            val result = assertIs<Either.Left<Throwable>>(complete.result)
            val error = assertIs<HttpException>(result.value)
            assertEquals(HttpStatusCode.NotFound, error.statusCode)
            assertContentEquals(original, output.readBytes())
        }
    }

    @Test
    fun `url loader leaves sink untouched after response fails mid body`() = runTest {
        val original = "original".encodeToByteArray()
        val sink = Buffer().apply {
            write(original)
        }
        val task = downloadTask(
            responseBody = FailingResponseBody(
                partial = "partial".encodeToByteArray(),
            ),
        )

        val complete = task
            .fileLoader(
                url = "https://example.com/payload.bin",
                key = null,
                writer = DownloadWriter.SinkWriter(sink),
            )
            .filterIsInstance<DownloadProgress.Complete>()
            .single()

        assertIs<Either.Left<Throwable>>(complete.result)
        assertContentEquals(original, sink.readByteArray())
    }

    @Test
    fun `cancelling direct data loader stops streaming reads and discards provisional output`() = runBlocking<Unit> {
        lateinit var collection: Job
        var source: Source? = null
        var stagedOutput: Sink? = null
        var firstRead = 0L
        var probeObservedCancellation = false
        var nextReadObservedCancellation = false
        var processedAfterCancellation = false
        var completed = false
        val original = "original".encodeToByteArray()
        val sink = Buffer().apply { write(original) }
        val codec = object : FileEncryptionCodec by CopyingFileEncryptionCodec() {
            override fun decrypt(input: ByteArray, key: ByteArray): ByteArray =
                error("Direct downloads must use the streaming codec")

            override fun decrypt(
                input: Source,
                output: Sink,
                key: ByteArray,
                checkCancellation: () -> Unit,
            ) {
                source = input
                stagedOutput = output
                val buffer = Buffer()
                firstRead = input.readAtMostTo(buffer, 64L * 1024)
                output.write(buffer, firstRead)
                collection.cancel()
                probeObservedCancellation =
                    runCatching(checkCancellation).exceptionOrNull() is CancellationException
                try {
                    input.readAtMostTo(buffer, 64L * 1024)
                    processedAfterCancellation = true
                } catch (failure: CancellationException) {
                    nextReadObservedCancellation = true
                    throw failure
                }
            }
        }
        val task = downloadTask(responseBody = ByteArray(0), fileEncryptionCodec = codec)
        collection = launch(start = CoroutineStart.LAZY) {
            task.fileLoader(
                data = ByteArray(128 * 1024) { it.toByte() },
                key = byteArrayOf(1),
                writer = DownloadWriter.SinkWriter(sink),
            ).collect { progress ->
                if (progress is DownloadProgress.Complete) completed = true
            }
        }
        collection.start()
        collection.join()

        assertTrue(collection.isCancelled)
        assertTrue(firstRead > 0L)
        assertTrue(probeObservedCancellation)
        assertTrue(nextReadObservedCancellation)
        assertFalse(processedAfterCancellation)
        assertFalse(completed)
        assertContentEquals(original, sink.readByteArray())
        assertFailsWith<IllegalStateException> { requireNotNull(source).readByte() }
        assertFailsWith<IllegalStateException> { requireNotNull(stagedOutput).writeByte(1) }
    }

    @Test
    fun `cancelling url loader cancels the call without publishing staged bytes`() =
        assertLoaderCancellation()

    @Test
    fun `cancelling encrypted url loader abandons authenticated file staging`() {
        val codec = FileEncryptionCodecJvm(CryptoGeneratorJvm())
        val key = ByteArray(FILE_ENCRYPTION_KEY_SIZE_BYTES) { it.toByte() }
        val frame = codec.encrypt(ByteArray(128 * 1024) { it.toByte() }, key)
        assertLoaderCancellation(
            key = key,
            codec = codec,
            prefix = frame.copyOf(FileEncryptionFormat.HEADER_LENGTH + 64 * 1024),
        )
    }

    private fun assertLoaderCancellation(
        key: ByteArray? = null,
        codec: FileEncryptionCodec = CopyingFileEncryptionCodec(),
        prefix: ByteArray = byteArrayOf(),
    ) = runBlocking {
        val original = "original".encodeToByteArray()
        val sink = Buffer().apply {
            write(original)
        }
        val responseBody = CancellableResponseBody(prefix)
        downloadHttpClient(responseBody).use { httpClient ->
            val task = DownloadTaskImpl(httpClient = httpClient, fileEncryptionCodec = codec)
            val completed = AtomicBoolean(false)

            val collection = launch(
                context = Dispatchers.Default,
                start = CoroutineStart.UNDISPATCHED,
            ) {
                task
                    .fileLoader(
                        url = "https://example.com/payload.bin",
                        key = key,
                        writer = DownloadWriter.SinkWriter(sink),
                    )
                    .collect { progress ->
                        if (progress is DownloadProgress.Complete) {
                            completed.set(true)
                        }
                    }
            }

            try {
                assertTrue(
                    responseBody.readStarted.await(
                        CALL_CANCELLATION_TIMEOUT_SECONDS,
                        TimeUnit.SECONDS,
                    ),
                    "Response body read did not start",
                )
                withTimeout(CALL_CANCELLATION_TIMEOUT_SECONDS.seconds) {
                    collection.cancelAndJoin()
                }

                assertTrue(responseBody.call.isCanceled())
                // Ktor can finish collecting before its engine closes the response body.
                assertTrue(
                    responseBody.closed.await(
                        CALL_CANCELLATION_TIMEOUT_SECONDS,
                        TimeUnit.SECONDS,
                    ),
                    "Response body did not close after call cancellation",
                )
                assertFalse(completed.get())
                assertContentEquals(original, sink.readByteArray())
            } finally {
                withTimeout(CALL_CANCELLATION_TIMEOUT_SECONDS.seconds) {
                    collection.cancelAndJoin()
                }
            }
        }
    }
}

private fun downloadTask(
    responseBody: ByteArray,
    responseStatus: HttpStatusCode = HttpStatusCode.OK,
    fileEncryptionCodec: FileEncryptionCodec = CopyingFileEncryptionCodec(),
    stagingSpoolFactory: StagingSpoolFactory = DefaultStagingSpoolFactory(),
) = downloadTask(
    responseBody = responseBody.toResponseBody(),
    responseStatus = responseStatus,
    fileEncryptionCodec = fileEncryptionCodec,
    stagingSpoolFactory = stagingSpoolFactory,
)

private fun downloadTask(
    responseBody: ResponseBody,
    responseStatus: HttpStatusCode = HttpStatusCode.OK,
    fileEncryptionCodec: FileEncryptionCodec = CopyingFileEncryptionCodec(),
    stagingSpoolFactory: StagingSpoolFactory = DefaultStagingSpoolFactory(),
) = DownloadTaskImpl(
    httpClient = downloadHttpClient(responseBody, responseStatus),
    fileEncryptionCodec = fileEncryptionCodec,
    stagingSpoolFactory = stagingSpoolFactory,
)

private fun downloadHttpClient(
    responseBody: ResponseBody,
    responseStatus: HttpStatusCode = HttpStatusCode.OK,
) = HttpClient(OkHttp) {
    engine {
        preconfigured = okHttpClient(
            responseBody = responseBody,
            responseStatus = responseStatus,
        )
    }
}

private fun okHttpClient(
    responseBody: ResponseBody,
    responseStatus: HttpStatusCode,
) = OkHttpClient.Builder()
    .addInterceptor { chain ->
        if (responseBody is CancellableResponseBody) {
            responseBody.call = chain.call()
        }
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(responseStatus.value)
            .message(responseStatus.description)
            .body(responseBody)
            .build()
    }
    .build()

private class FailingResponseBody(
    partial: ByteArray,
) : ResponseBody() {
    private val responseSource = object : okio.Source {
        private val partialBuffer = OkioBuffer().apply {
            write(partial)
        }
        private var failed = false

        override fun read(
            sink: OkioBuffer,
            byteCount: Long,
        ): Long {
            if (failed) {
                throw IOException("Response body failed")
            }
            val read = partialBuffer.read(sink, byteCount)
            if (read < 0L) {
                failed = true
                throw IOException("Response body failed")
            }
            return read
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() = Unit
    }.buffer()

    override fun contentType(): MediaType? = null

    override fun contentLength(): Long = -1L

    override fun source() = responseSource
}

private class CancellableResponseBody(prefix: ByteArray = byteArrayOf()) : ResponseBody() {
    private val initialBytes = OkioBuffer().write(prefix)
    lateinit var call: Call
    val readStarted = CountDownLatch(1)
    val closed = CountDownLatch(1)

    private val responseSource = object : okio.Source {
        override fun read(
            sink: OkioBuffer,
            byteCount: Long,
        ): Long {
            if (initialBytes.size > 0L) return initialBytes.read(sink, byteCount)
            readStarted.countDown()
            while (!call.isCanceled()) {
                Thread.yield()
            }
            throw IOException("Canceled")
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {
            closed.countDown()
        }
    }.buffer()

    override fun contentType(): MediaType? = null

    override fun contentLength(): Long = -1L

    override fun source() = responseSource
}

private class TrackingRawSink : RawSink {
    val data = Buffer()
    var flushCount = 0
    var closeCount = 0

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        data.write(source, byteCount)
    }

    override fun flush() {
        flushCount += 1
    }

    override fun close() {
        closeCount += 1
    }
}

private class CopyingFileEncryptionCodec : FileEncryptionCodec {
    override fun decrypt(
        input: ByteArray,
        key: ByteArray,
    ): ByteArray = input

    override fun decrypt(
        input: Source,
        output: Sink,
        key: ByteArray,
        checkCancellation: () -> Unit,
    ) {
        output.write(input.readByteArray())
    }

    override fun encrypt(
        data: ByteArray,
        key: ByteArray,
    ): ByteArray = data

    override fun encrypt(
        input: Source,
        output: Sink,
        key: ByteArray,
        checkCancellation: () -> Unit,
    ): FileEncryptionCodec.EncryptionResult {
        val data = input.readByteArray()
        output.write(data)
        return FileEncryptionCodec.EncryptionResult(
            plainSize = data.size.toLong(),
            encryptedSize = data.size.toLong(),
        )
    }
}

private class FailingFileEncryptionCodec : FileEncryptionCodec {
    override fun decrypt(
        input: ByteArray,
        key: ByteArray,
    ): ByteArray = throw IOException("Message authentication codes do not match!")

    override fun decrypt(
        input: Source,
        output: Sink,
        key: ByteArray,
        checkCancellation: () -> Unit,
    ) {
        output.write("partial".encodeToByteArray())
        throw IOException("Message authentication codes do not match!")
    }

    override fun encrypt(
        data: ByteArray,
        key: ByteArray,
    ): ByteArray = data

    override fun encrypt(
        input: Source,
        output: Sink,
        key: ByteArray,
        checkCancellation: () -> Unit,
    ): FileEncryptionCodec.EncryptionResult {
        val data = input.readByteArray()
        output.write(data)
        return FileEncryptionCodec.EncryptionResult(
            plainSize = data.size.toLong(),
            encryptedSize = data.size.toLong(),
        )
    }
}

private fun java.nio.file.Path.localPathWriter(
    existingRoot: java.nio.file.Path = requireNotNull(parent),
): DownloadWriter.LocalPathWriter {
    val relativeComponents = existingRoot
        .normalize()
        .relativize(normalize())
        .map { component ->
            AtomicPathComponent.parse(component.toString())
        }
    return DownloadWriter.LocalPathWriter(
        destination = AtomicFileDestination(
            root = existingRoot.toLocalPath(),
            relativePath = AtomicRelativePath.fromComponents(
                first = relativeComponents.first(),
                *relativeComponents.drop(1).toTypedArray(),
            ),
        ),
    )
}
