package com.artemchep.keyguard.util.googledrive

import com.artemchep.keyguard.util.googledrive.internal.DriveAboutDto
import com.artemchep.keyguard.util.googledrive.internal.DriveFileDto
import com.artemchep.keyguard.util.googledrive.internal.DriveFileListDto
import com.artemchep.keyguard.util.googledrive.internal.DriveFilePropertiesDto
import com.artemchep.keyguard.util.googledrive.internal.DriveGeneratedIdsDto
import com.artemchep.keyguard.util.googledrive.internal.DriveNewFileDto
import com.artemchep.keyguard.util.googledrive.internal.DriveV2FileDto
import com.artemchep.keyguard.util.googledrive.internal.ExactLengthSink
import com.artemchep.keyguard.util.googledrive.internal.FILE_FIELDS
import com.artemchep.keyguard.util.googledrive.internal.FILE_VERSION_FIELDS
import com.artemchep.keyguard.util.googledrive.internal.FailureRecordingSink
import com.artemchep.keyguard.util.googledrive.internal.GoogleDriveJson
import com.artemchep.keyguard.util.googledrive.internal.STATUS_OK
import com.artemchep.keyguard.util.googledrive.internal.STATUS_PARTIAL_CONTENT
import com.artemchep.keyguard.util.googledrive.internal.decodeDriveJson
import com.artemchep.keyguard.util.googledrive.internal.googleDriveBodySource
import com.artemchep.keyguard.util.googledrive.internal.limitedGoogleDriveBodySource
import com.artemchep.keyguard.util.googledrive.internal.mapGoogleDriveError
import com.artemchep.keyguard.util.googledrive.internal.mapGoogleDriveTransportException
import com.artemchep.keyguard.util.googledrive.internal.parseDriveErrorOrNull
import com.artemchep.keyguard.util.googledrive.internal.readGoogleDriveErrorText
import com.artemchep.keyguard.util.googledrive.internal.readGoogleDriveText
import com.artemchep.keyguard.util.googledrive.internal.requestGoogleDriveStreamingSource
import com.artemchep.keyguard.util.googledrive.internal.toDriveQuery
import com.artemchep.keyguard.util.googledrive.internal.toHttpRangeHeader
import com.artemchep.keyguard.util.googledrive.internal.toModel
import com.artemchep.keyguard.util.googledrive.internal.validateGoogleDriveBodyEncoding
import com.artemchep.keyguard.util.googledrive.internal.validateGoogleDriveReadHeaders
import com.artemchep.keyguard.util.googledrive.internal.validatingGoogleDriveBodySource
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.cache.HttpCache
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.asSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A [GoogleDriveClient] that sends requests with the [httpClient].
 *
 * The [httpClient] must not follow redirects, so that neither the access
 * token nor file content can be sent to another host. It must not cache
 * or decompress responses either, also not in its engine.
 *
 * Requests that change nothing are retried after a transient failure,
 * after the [retryDelays]. Any request is sent once more with a fresh
 * access token after the server rejects the token.
 */
@Suppress("TooManyFunctions")
class KtorGoogleDriveClient(
    private val httpClient: HttpClient,
    private val config: GoogleDriveClientConfig,
    private val closeHttpClient: Boolean = false,
    private val retryDelays: List<Duration> = DEFAULT_RETRY_DELAYS,
) : GoogleDriveClient {
    init {
        require(httpClient.pluginOrNull(HttpRedirect) == null) {
            "Google Drive requests need an HTTP client that does not follow redirects."
        }
        require(httpClient.pluginOrNull(HttpCache) == null) {
            "Google Drive requests need an HTTP client that does not cache responses."
        }
        require(httpClient.pluginOrNull(ContentEncoding) == null) {
            "Google Drive requests need an HTTP client that does not decompress file bytes."
        }
    }

    private val apiBaseUrl = Url(config.apiBaseUrl).also { url ->
        require(url.protocol == URLProtocol.HTTPS) {
            "Google Drive API base URL must use HTTPS."
        }
    }

    override suspend fun about(): GoogleDriveUser {
        val url = apiUrl(
            path = listOf("drive", "v3", "about"),
            parameters = listOf("fields" to "user(permissionId,emailAddress,displayName)"),
        )
        return withRetries(idempotent = true) { token ->
            send(GoogleDriveOperation.About, null, HttpMethod.Get, url, token) { response ->
                val text = response.readGoogleDriveText(GoogleDriveOperation.About, null, MAX_METADATA_BYTES)
                decodeDriveJson<DriveAboutDto>(GoogleDriveOperation.About, null, text).user.toModel()
            }
        }
    }

    override suspend fun getFile(
        fileId: String,
    ): GoogleDriveFile? {
        requireGoogleDriveId(fileId)
        val url = fileApiUrl(
            path = listOf("drive", "v3", "files", fileId),
            parameters = listOf("fields" to FILE_FIELDS),
        )
        return withRetries(idempotent = true) { token ->
            try {
                send(GoogleDriveOperation.GetFile, fileId, HttpMethod.Get, url, token) { response ->
                    response.readFile(GoogleDriveOperation.GetFile, fileId)
                }
            } catch (_: GoogleDriveException.NotFound) {
                null
            }
        }
    }

    override suspend fun updateFileProperties(
        fileId: String,
        appProperties: Map<String, String>,
    ): GoogleDriveFile {
        requireGoogleDriveId(fileId)
        val url = fileApiUrl(
            path = listOf("drive", "v3", "files", fileId),
            parameters = listOf("fields" to FILE_FIELDS),
        )
        val metadata = DriveFilePropertiesDto(appProperties = appProperties)
        val body = GoogleDriveJson.encodeToString(DriveFilePropertiesDto.serializer(), metadata)
        // Setting the same properties again changes nothing.
        return withRetries(idempotent = true) { token ->
            send(
                operation = GoogleDriveOperation.UpdateFile,
                fileId = fileId,
                method = HttpMethod.Patch,
                url = url,
                accessToken = token,
                configure = {
                    setBody(TextContent(body, ContentType.Application.Json))
                },
            ) { response -> response.readFile(GoogleDriveOperation.UpdateFile, fileId) }
        }
    }

    override suspend fun getFileVersion(
        fileId: String,
    ): GoogleDriveFileVersion? {
        requireGoogleDriveId(fileId)
        val url = fileApiUrl(
            path = listOf("drive", "v2", "files", fileId),
            parameters = listOf("fields" to FILE_VERSION_FIELDS),
        )
        return withRetries(idempotent = true) { token ->
            try {
                send(GoogleDriveOperation.GetFile, fileId, HttpMethod.Get, url, token) { response ->
                    response.readFileVersion(GoogleDriveOperation.GetFile, fileId)
                }
            } catch (_: GoogleDriveException.NotFound) {
                null
            }
        }
    }

    override suspend fun download(
        fileId: String,
        range: GoogleDriveByteRange?,
    ): Source {
        requireGoogleDriveId(fileId)
        val url = fileApiUrl(
            path = listOf("drive", "v3", "files", fileId),
            parameters = listOf("alt" to "media"),
        )
        return withRetries(idempotent = true) { token ->
            httpClient.requestGoogleDriveStreamingSource(
                operation = GoogleDriveOperation.Download,
                fileId = fileId,
                url = url,
                configure = {
                    setUpRequest(HttpMethod.Get, token)
                    range?.let { header(HttpHeaders.Range, it.toHttpRangeHeader()) }
                },
            ) { response -> response.toDownloadSource(fileId, range) }
        }
    }

    @Suppress("ThrowsCount")
    private suspend fun HttpResponse.toDownloadSource(
        fileId: String,
        range: GoogleDriveByteRange?,
    ): Source {
        if (!status.isSuccess()) {
            throw toException(GoogleDriveOperation.Download, fileId)
        }
        // A server may ignore the range and send the whole file, which
        // still starts with the requested bytes when the range does.
        val wholeFile = range != null && range.offset == 0L && status.value == STATUS_OK
        val expectedStatus = if (range == null || wholeFile) STATUS_OK else STATUS_PARTIAL_CONTENT
        if (status.value != expectedStatus) {
            bodyAsChannel().cancel(CancellationException("Rejected an unexpected Google Drive response"))
            throw GoogleDriveException.Protocol(
                operation = GoogleDriveOperation.Download,
                fileId = fileId,
                detail = if (range != null && status.value == STATUS_OK) {
                    "the server ignored the requested range"
                } else {
                    "unexpected download status"
                },
                statusCode = status.value,
            )
        }
        val expectedSize = try {
            validateGoogleDriveBodyEncoding(call.attributes, fileId)
            validateGoogleDriveReadHeaders(headers, fileId, range.takeUnless { wholeFile })
        } catch (e: GoogleDriveException) {
            bodyAsChannel().cancel(CancellationException("Rejected an inconsistent Google Drive response"))
            throw e
        }
        val upstream = googleDriveBodySource(GoogleDriveOperation.Download, fileId)
        val limit = range?.length?.takeIf { wholeFile }
            ?: return validatingGoogleDriveBodySource(upstream, fileId, expectedSize)
        return validatingGoogleDriveBodySource(
            upstream = limitedGoogleDriveBodySource(upstream, limit),
            fileId = fileId,
            expectedSize = expectedSize?.coerceAtMost(limit),
        )
    }

    override suspend fun listFiles(
        query: GoogleDriveFileQuery,
        pageToken: String?,
        pageSize: Int?,
    ): GoogleDriveFilePage {
        require(pageSize == null || pageSize in 1..MAX_PAGE_SIZE) {
            "Google Drive page size must be between 1 and $MAX_PAGE_SIZE."
        }
        // Without both shared drive flags, a list of a folder in a
        // shared drive is empty.
        val url = fileApiUrl(
            path = listOf("drive", "v3", "files"),
            parameters = buildList {
                add("q" to query.toDriveQuery())
                add("fields" to "nextPageToken,files($FILE_FIELDS)")
                add("spaces" to "drive")
                add("includeItemsFromAllDrives" to "true")
                add("orderBy" to "createdTime")
                add("pageSize" to (pageSize ?: MAX_PAGE_SIZE).toString())
                pageToken?.let { add("pageToken" to it) }
            },
        )
        return withRetries(idempotent = true) { token ->
            send(GoogleDriveOperation.List, null, HttpMethod.Get, url, token) { response ->
                val text = response.readGoogleDriveText(GoogleDriveOperation.List, null, MAX_LIST_BYTES)
                val page = decodeDriveJson<DriveFileListDto>(GoogleDriveOperation.List, null, text)
                GoogleDriveFilePage(
                    files = page.files.map { it.toModel(GoogleDriveOperation.List) },
                    nextPageToken = page.nextPageToken?.takeIf { it.isNotEmpty() },
                )
            }
        }
    }

    override suspend fun generateFileIds(
        count: Int,
    ): List<String> {
        require(count in 1..MAX_GENERATED_IDS) {
            "Google Drive can generate between 1 and $MAX_GENERATED_IDS IDs at once."
        }
        val url = apiUrl(
            path = listOf("drive", "v3", "files", "generateIds"),
            parameters = listOf(
                "count" to count.toString(),
                "space" to "drive",
                "type" to "files",
            ),
        )
        return withRetries(idempotent = true) { token ->
            send(GoogleDriveOperation.GenerateIds, null, HttpMethod.Get, url, token) { response ->
                val text = response.readGoogleDriveText(GoogleDriveOperation.GenerateIds, null, MAX_METADATA_BYTES)
                val ids = decodeDriveJson<DriveGeneratedIdsDto>(GoogleDriveOperation.GenerateIds, null, text).ids
                if (ids.size != count || !ids.all(::isValidGoogleDriveId)) {
                    throw GoogleDriveException.Protocol(
                        operation = GoogleDriveOperation.GenerateIds,
                        fileId = null,
                        detail = "the server returned invalid IDs",
                    )
                }
                ids
            }
        }
    }

    override suspend fun createFolder(
        name: String,
        parentId: String,
        appProperties: Map<String, String>,
    ): GoogleDriveFile {
        require(name.isNotEmpty()) {
            "Google Drive folder name must not be empty."
        }
        requireGoogleDriveId(parentId)
        val url = fileApiUrl(
            path = listOf("drive", "v3", "files"),
            parameters = listOf("fields" to FILE_FIELDS),
        )
        val metadata = DriveNewFileDto(
            name = name,
            mimeType = GoogleDrive.MIME_TYPE_FOLDER,
            parents = listOf(parentId),
            appProperties = appProperties.takeIf { it.isNotEmpty() },
        )
        val body = GoogleDriveJson.encodeToString(DriveNewFileDto.serializer(), metadata)
        // A retry could create a second folder.
        return withRetries(idempotent = false) { token ->
            send(
                operation = GoogleDriveOperation.CreateFolder,
                fileId = null,
                method = HttpMethod.Post,
                url = url,
                accessToken = token,
                configure = {
                    setBody(TextContent(body, ContentType.Application.Json))
                },
            ) { response -> response.readFile(GoogleDriveOperation.CreateFolder, null) }
        }
    }

    override suspend fun createFile(
        file: GoogleDriveNewFile,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFile {
        require(contentLength >= 0L) {
            "Google Drive upload length must not be negative."
        }
        val metadata = DriveNewFileDto(
            id = file.id,
            name = file.name,
            mimeType = file.mimeType,
            parents = listOf(file.parentId),
            appProperties = file.appProperties.takeIf { it.isNotEmpty() },
        )
        val contentType = file.mimeType ?: DEFAULT_CONTENT_TYPE
        val sessionUrl = startUpload(
            operation = GoogleDriveOperation.CreateFile,
            fileId = file.id,
            method = HttpMethod.Post,
            url = fileApiUrl(
                path = listOf("upload", "drive", "v3", "files"),
                parameters = listOf("uploadType" to "resumable", "fields" to FILE_FIELDS),
            ),
            metadata = GoogleDriveJson.encodeToString(DriveNewFileDto.serializer(), metadata),
            contentType = contentType,
            contentLength = contentLength,
        )
        return upload(
            operation = GoogleDriveOperation.CreateFile,
            fileId = file.id,
            sessionUrl = sessionUrl,
            contentType = contentType,
            contentLength = contentLength,
            body = body,
        ) { response -> response.readFile(GoogleDriveOperation.CreateFile, file.id) }
    }

    override suspend fun updateFileContent(
        fileId: String,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFile {
        requireGoogleDriveId(fileId)
        require(contentLength >= 0L) {
            "Google Drive upload length must not be negative."
        }
        val sessionUrl = startUpload(
            operation = GoogleDriveOperation.UpdateFile,
            fileId = fileId,
            method = HttpMethod.Patch,
            url = fileApiUrl(
                path = listOf("upload", "drive", "v3", "files", fileId),
                parameters = listOf("uploadType" to "resumable", "fields" to FILE_FIELDS),
            ),
            metadata = "{}",
            contentType = DEFAULT_CONTENT_TYPE,
            contentLength = contentLength,
        )
        return upload(
            operation = GoogleDriveOperation.UpdateFile,
            fileId = fileId,
            sessionUrl = sessionUrl,
            contentType = DEFAULT_CONTENT_TYPE,
            contentLength = contentLength,
            body = body,
        ) { response -> response.readFile(GoogleDriveOperation.UpdateFile, fileId) }
    }

    override suspend fun updateFileContentIfMatch(
        fileId: String,
        etag: String,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFileVersion {
        requireGoogleDriveId(fileId)
        require(etag.isNotBlank()) {
            "Google Drive entity tag must not be blank."
        }
        require(contentLength >= 0L) {
            "Google Drive upload length must not be negative."
        }
        // Drive checks the condition when the content arrives, so a change
        // that lands after the session starts fails the upload as well.
        val sessionUrl = startUpload(
            operation = GoogleDriveOperation.UpdateFile,
            fileId = fileId,
            method = HttpMethod.Put,
            url = fileApiUrl(
                path = listOf("upload", "drive", "v2", "files", fileId),
                parameters = listOf("uploadType" to "resumable", "fields" to FILE_VERSION_FIELDS),
            ),
            metadata = "{}",
            contentType = DEFAULT_CONTENT_TYPE,
            contentLength = contentLength,
            ifMatch = etag,
        )
        return upload(
            operation = GoogleDriveOperation.UpdateFile,
            fileId = fileId,
            sessionUrl = sessionUrl,
            contentType = DEFAULT_CONTENT_TYPE,
            contentLength = contentLength,
            body = body,
        ) { response -> response.readFileVersion(GoogleDriveOperation.UpdateFile, fileId) }
    }

    /**
     * Starts a resumable upload and returns its session URL. Starting a
     * session changes nothing yet, so it is retried like a read.
     */
    @Suppress("LongParameterList")
    private suspend fun startUpload(
        operation: GoogleDriveOperation,
        fileId: String?,
        method: HttpMethod,
        url: String,
        metadata: String,
        contentType: String,
        contentLength: Long,
        ifMatch: String? = null,
    ): String = withRetries(idempotent = true) { token ->
        send(
            operation = operation,
            fileId = fileId,
            method = method,
            url = url,
            accessToken = token,
            configure = {
                header(HEADER_UPLOAD_CONTENT_TYPE, contentType)
                header(HEADER_UPLOAD_CONTENT_LENGTH, contentLength.toString())
                ifMatch?.let { header(HttpHeaders.IfMatch, it) }
                setBody(TextContent(metadata, ContentType.Application.Json))
            },
        ) { response ->
            val location = response.headers[HttpHeaders.Location]
            location?.takeIf(::isUploadSessionUrl)
                ?: throw GoogleDriveException.Protocol(
                    operation = operation,
                    fileId = fileId,
                    detail = "the server did not return a valid upload session",
                    statusCode = response.status.value,
                )
        }
    }

    /** The session URL must point at the API host: it receives the file bytes. */
    private fun isUploadSessionUrl(
        value: String,
    ): Boolean {
        val url = try {
            Url(value)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return url.protocol == apiBaseUrl.protocol &&
            url.host.equals(apiBaseUrl.host, ignoreCase = true) &&
            url.port == apiBaseUrl.port
    }

    /**
     * Sends the content of a resumable upload in one request. The session
     * URL authorizes the upload, so the access token is not sent again.
     */
    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private suspend fun <T> upload(
        operation: GoogleDriveOperation,
        fileId: String?,
        sessionUrl: String,
        contentType: String,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
        read: suspend (HttpResponse) -> T,
    ): T {
        val parsedContentType = ContentType.parse(contentType)
        // Engines report a failed body as a transport failure, if at all:
        // Darwin waits for the rest of the declared length instead.
        var bodyFailure: Exception? = null
        return try {
            coroutineScope {
                val call = this
                send(
                    operation = operation,
                    fileId = fileId,
                    method = HttpMethod.Put,
                    url = sessionUrl,
                    accessToken = null,
                    configure = {
                        setBody(
                            object : OutgoingContent.WriteChannelContent() {
                                override val contentLength: Long = contentLength
                                override val contentType: ContentType = parsedContentType

                                override suspend fun writeTo(channel: ByteWriteChannel) {
                                    val transport = FailureRecordingSink(channel.asSink())
                                    try {
                                        val exact = ExactLengthSink(transport, contentLength)
                                        val sink = exact.buffered()
                                        body(sink)
                                        sink.flush()
                                        exact.checkComplete()
                                    } catch (e: Exception) {
                                        // A failed channel is a transport failure, which
                                        // the engine reports with the response, if any.
                                        if (e !is CancellationException && transport.failure == null) {
                                            bodyFailure = e
                                            call.cancel(CancellationException("Google Drive upload body failed", e))
                                        }
                                        throw e
                                    }
                                }
                            },
                        )
                    },
                ) { response -> read(response) }
            }
        } catch (e: Exception) {
            val failure = bodyFailure
            if (failure == null || !currentCoroutineContext().isActive) {
                throw e
            }
            throw failure
        }
    }

    override suspend fun deleteFile(
        fileId: String,
    ) {
        requireGoogleDriveId(fileId)
        val url = fileApiUrl(path = listOf("drive", "v3", "files", fileId))
        // A retry of a delete that went through finds no file, which is fine.
        withRetries(idempotent = true) { token ->
            try {
                send(GoogleDriveOperation.DeleteFile, fileId, HttpMethod.Delete, url, token) { }
            } catch (_: GoogleDriveException.NotFound) {
                // Already gone.
            }
        }
    }

    override suspend fun close() {
        if (closeHttpClient) {
            httpClient.close()
        }
    }

    /**
     * Runs [block] with an access token. After the server rejects the token,
     * runs it once more with a fresh one; after a transient failure of an
     * [idempotent] request, runs it again after each of the [retryDelays].
     */
    private suspend fun <T> withRetries(
        idempotent: Boolean,
        block: suspend (accessToken: String) -> T,
    ): T {
        var attempt = 0
        var forceRefresh = false
        var refreshed = false
        while (true) {
            val token = config.accessTokenProvider.accessToken(forceRefresh)
            forceRefresh = false
            try {
                return block(token)
            } catch (e: GoogleDriveException.AuthenticationFailed) {
                if (refreshed) {
                    throw e
                }
                refreshed = true
                forceRefresh = true
            } catch (e: GoogleDriveException) {
                val retryDelay = retryDelays.getOrNull(attempt)
                if (!idempotent || !e.retryable || retryDelay == null) {
                    throw e
                }
                attempt += 1
                delay(retryDelay)
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun <T> send(
        operation: GoogleDriveOperation,
        fileId: String?,
        method: HttpMethod,
        url: String,
        accessToken: String?,
        configure: HttpRequestBuilder.() -> Unit = {},
        transform: suspend (HttpResponse) -> T,
    ): T = mapGoogleDriveTransportException(operation, fileId) {
        httpClient.prepareRequest(url) {
            setUpRequest(method, accessToken)
            configure()
        }.execute { response ->
            if (!response.status.isSuccess()) {
                throw response.toException(operation, fileId)
            }
            transform(response)
        }
    }

    private fun HttpRequestBuilder.setUpRequest(
        method: HttpMethod,
        accessToken: String?,
    ) {
        this.method = method
        // Error statuses are mapped to typed exceptions instead.
        expectSuccess = false
        accessToken?.let { token ->
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        // Engines decompress transparently and then drop the Content-Length
        // that the read validation relies on.
        header(HttpHeaders.AcceptEncoding, "identity")
        config.userAgent?.let { value ->
            header(HttpHeaders.UserAgent, value)
        }
    }

    private suspend fun HttpResponse.readFile(
        operation: GoogleDriveOperation,
        fileId: String?,
    ): GoogleDriveFile {
        val text = readGoogleDriveText(operation, fileId, MAX_METADATA_BYTES)
        val file = decodeDriveJson<DriveFileDto>(operation, fileId, text).toModel(operation)
        if (fileId != null && fileId != GoogleDrive.ROOT_FOLDER_ID && file.id != fileId) {
            throw GoogleDriveException.Protocol(operation, fileId, "the server returned another file")
        }
        return file
    }

    private suspend fun HttpResponse.readFileVersion(
        operation: GoogleDriveOperation,
        fileId: String,
    ): GoogleDriveFileVersion {
        val text = readGoogleDriveText(operation, fileId, MAX_METADATA_BYTES)
        val version = decodeDriveJson<DriveV2FileDto>(operation, fileId, text).toModel(operation)
        if (version.id != fileId) {
            throw GoogleDriveException.Protocol(operation, fileId, "the server returned another file")
        }
        return version
    }

    private suspend fun HttpResponse.toException(
        operation: GoogleDriveOperation,
        fileId: String?,
    ): GoogleDriveException {
        val error = parseDriveErrorOrNull(readGoogleDriveErrorText(operation, fileId))
        return mapGoogleDriveError(operation, fileId, status.value, error)
    }

    private fun apiUrl(
        path: List<String>,
        parameters: List<Pair<String, String>> = emptyList(),
    ): String = URLBuilder(apiBaseUrl)
        .apply {
            appendPathSegments(path)
            parameters.forEach { (name, value) ->
                this.parameters.append(name, value)
            }
        }
        .buildString()

    /**
     * A URL of a request that reads, lists, writes or creates files. Drive
     * answers a request on a file in a shared drive as if the file did not
     * exist, unless the request says that it supports shared drives.
     */
    private fun fileApiUrl(
        path: List<String>,
        parameters: List<Pair<String, String>> = emptyList(),
    ): String = apiUrl(path, parameters + PARAMETER_SUPPORTS_ALL_DRIVES)

    private companion object {
        private const val HEADER_UPLOAD_CONTENT_TYPE = "X-Upload-Content-Type"
        private const val HEADER_UPLOAD_CONTENT_LENGTH = "X-Upload-Content-Length"
        private const val DEFAULT_CONTENT_TYPE = "application/octet-stream"

        private val PARAMETER_SUPPORTS_ALL_DRIVES = "supportsAllDrives" to "true"

        private const val MAX_PAGE_SIZE = 1000
        private const val MAX_GENERATED_IDS = 1000
        private const val MAX_METADATA_BYTES = 1L * 1024L * 1024L
        private const val MAX_LIST_BYTES = 16L * 1024L * 1024L

        private val DEFAULT_RETRY_DELAYS = listOf(1.seconds, 2.seconds, 4.seconds)
    }
}
