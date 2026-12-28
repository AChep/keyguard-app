package com.artemchep.keyguard.util.googledrive

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import kotlinx.io.write
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class KtorGoogleDriveClientTest {
    private val clients = mutableListOf<KtorGoogleDriveClient>()

    @AfterTest
    fun closeClients() = runTest {
        clients.forEach { it.close() }
    }

    private fun client(
        tokens: GoogleDriveAccessTokenProvider = GoogleDriveAccessTokenProvider { "token" },
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): KtorGoogleDriveClient {
        val http = HttpClient(MockEngine(handler)) {
            followRedirects = false
        }
        return KtorGoogleDriveClient(
            httpClient = http,
            config = GoogleDriveClientConfig(accessTokenProvider = tokens),
            closeHttpClient = true,
        ).also(clients::add)
    }

    private fun MockRequestHandleScope.json(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
        extraHeaders: Map<String, String> = emptyMap(),
    ) = respond(
        content = body,
        status = status,
        headers = headersOf(
            *(mapOf(HttpHeaders.ContentType to "application/json") + extraHeaders)
                .map { (name, value) -> name to listOf(value) }
                .toTypedArray(),
        ),
    )

    private fun MockRequestHandleScope.error(
        status: HttpStatusCode,
        reason: String? = null,
    ) = json(
        body = """{"error":{"code":${status.value},"message":"m","errors":[{"reason":"${reason ?: "x"}"}]}}""",
        status = status,
    )

    private fun fileJson(
        id: String = "file1",
        name: String = "vault.kdbx",
        size: String? = "3",
        headRevisionId: String = "rev1",
    ) = """
        {"id":"$id","name":"$name","mimeType":"application/x-keepass2",
         ${size?.let { """"size":"$it",""" }.orEmpty()}
         "createdTime":"2026-11-26T10:00:00.000Z","modifiedTime":"2026-11-26T11:00:00.000Z",
         "headRevisionId":"$headRevisionId","md5Checksum":"abc","parents":["folder1"],
         "trashed":false,"appProperties":{"keyguard":"kdbx"}}
    """.trimIndent()

    /** Drive treats a file in a shared drive as missing without it. */
    private val HttpRequestData.supportsAllDrives: String?
        get() = url.parameters["supportsAllDrives"]

    @Test
    fun `about sends the access token and parses the user`() = runTest {
        val client = client { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/drive/v3/about", request.url.encodedPath)
            assertEquals("user(permissionId,emailAddress,displayName)", request.url.parameters["fields"])
            assertEquals("Bearer token", request.headers[HttpHeaders.Authorization])
            assertEquals("identity", request.headers[HttpHeaders.AcceptEncoding])
            json("""{"user":{"permissionId":"p1","emailAddress":"user@example.com","displayName":"User"}}""")
        }

        assertEquals(
            GoogleDriveUser(permissionId = "p1", emailAddress = "user@example.com", displayName = "User"),
            client.about(),
        )
    }

    @Test
    fun `get file parses the metadata`() = runTest {
        val client = client { request ->
            assertEquals("/drive/v3/files/file1", request.url.encodedPath)
            assertEquals("true", request.supportsAllDrives)
            json(fileJson())
        }

        val file = client.getFile("file1")!!
        assertEquals("file1", file.id)
        assertEquals(3L, file.size)
        assertEquals("rev1", file.headRevisionId)
        assertEquals(Instant.parse("2026-11-26T11:00:00Z"), file.modifiedTime)
        assertEquals(listOf("folder1"), file.parents)
        assertEquals(mapOf("keyguard" to "kdbx"), file.appProperties)
    }

    @Test
    fun `update file properties patches only the app properties`() = runTest {
        val client = client { request ->
            assertEquals(HttpMethod.Patch, request.method)
            assertEquals("/drive/v3/files/file1", request.url.encodedPath)
            assertEquals("true", request.supportsAllDrives)
            val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            assertEquals(setOf("appProperties"), body.keys)
            assertEquals("kdbx", body["appProperties"]!!.jsonObject["keyguard"]!!.jsonPrimitive.content)
            json(fileJson())
        }

        val file = client.updateFileProperties("file1", mapOf("keyguard" to "kdbx"))
        assertEquals("vault.kdbx", file.name)
        assertEquals(mapOf("keyguard" to "kdbx"), file.appProperties)
    }

    @Test
    fun `update file properties of a file without access fails`() = runTest {
        val client = client { error(HttpStatusCode.NotFound, "notFound") }

        assertFailsWith<GoogleDriveException.NotFound> {
            client.updateFileProperties("file1", mapOf("keyguard" to "kdbx"))
        }
    }

    @Test
    fun `get file returns null for a missing file`() = runTest {
        val client = client { error(HttpStatusCode.NotFound, "notFound") }

        assertNull(client.getFile("file1"))
    }

    @Test
    fun `an invalid file ID fails before any request`() = runTest {
        val client = client { error("no request expected") }

        assertFailsWith<IllegalArgumentException> { client.getFile("../about") }
        assertFailsWith<IllegalArgumentException> { client.deleteFile("a b") }
    }

    @Test
    fun `download streams the file`() = runTest {
        val client = client { request ->
            assertEquals("/drive/v3/files/file1", request.url.encodedPath)
            assertEquals("media", request.url.parameters["alt"])
            assertEquals("true", request.supportsAllDrives)
            respond(
                content = byteArrayOf(1, 2, 3),
                headers = headersOf(HttpHeaders.ContentLength, "3"),
            )
        }

        val bytes = client.download("file1").use { it.readByteArray() }
        assertContentEquals(byteArrayOf(1, 2, 3), bytes)
    }

    @Test
    fun `a truncated download fails`() = runTest {
        val client = client {
            respond(
                content = byteArrayOf(1, 2, 3),
                headers = headersOf(HttpHeaders.ContentLength, "5"),
            )
        }

        val e = assertFailsWith<GoogleDriveException.Protocol> {
            client.download("file1").use { it.readByteArray() }
        }
        assertTrue(e.retryable)
    }

    @Test
    fun `a ranged download checks the content range`() = runTest {
        var contentRange: String? = "bytes 2-3/10"
        var content = byteArrayOf(3, 4)
        val client = client { request ->
            assertEquals("bytes=2-3", request.headers[HttpHeaders.Range])
            respond(
                content = content,
                status = HttpStatusCode.PartialContent,
                headers = headersOf(
                    HttpHeaders.ContentLength to listOf(content.size.toString()),
                    HttpHeaders.ContentRange to listOfNotNull(contentRange),
                ),
            )
        }
        val range = GoogleDriveByteRange(offset = 2, length = 2)

        val bytes = client.download("file1", range).use { it.readByteArray() }
        assertContentEquals(byteArrayOf(3, 4), bytes)

        // The body of each answer agrees with its headers, so only the comparison with the
        // requested range can tell that the bytes are the wrong ones.
        listOf(
            "bytes 1-3/10" to byteArrayOf(2, 3, 4),
            "bytes 2-2/10" to byteArrayOf(3),
            null to byteArrayOf(3, 4),
        ).forEach { (otherRange, otherContent) ->
            contentRange = otherRange
            content = otherContent
            val e = assertFailsWith<GoogleDriveException.Protocol>("Content-Range: $otherRange") {
                client.download("file1", range).use { it.readByteArray() }
            }
            assertTrue(e.retryable)
        }
    }

    @Test
    fun `a whole file sent for a range is cut or refused`() = runTest {
        val client = client {
            respond(
                content = byteArrayOf(1, 2, 3, 4),
                headers = headersOf(HttpHeaders.ContentLength, "4"),
            )
        }

        val bytes = client.download("file1", GoogleDriveByteRange(offset = 0, length = 2))
            .use { it.readByteArray() }
        assertContentEquals(byteArrayOf(1, 2), bytes)
        assertFailsWith<GoogleDriveException.Protocol> {
            client.download("file1", GoogleDriveByteRange(offset = 2, length = 2)).use { it.readByteArray() }
        }
    }

    @Test
    fun `list renders the query and pages`() = runTest {
        val tokens = mutableListOf<String?>()
        val client = client { request ->
            assertEquals("/drive/v3/files", request.url.encodedPath)
            assertEquals(
                """trashed = false and 'folder1' in parents and name = 'it\'s \\ here'""",
                request.url.parameters["q"],
            )
            assertEquals("drive", request.url.parameters["spaces"])
            // Drive leaves out the items of a shared drive without both.
            assertEquals("true", request.url.parameters["includeItemsFromAllDrives"])
            assertEquals("true", request.supportsAllDrives)
            tokens += request.url.parameters["pageToken"]
            if (request.url.parameters["pageToken"] == null) {
                json("""{"files":[${fileJson(id = "a")}],"nextPageToken":"next"}""")
            } else {
                json("""{"files":[${fileJson(id = "b")}]}""")
            }
        }
        val query = GoogleDriveFileQuery(parentId = "folder1", name = "it's \\ here")

        val first = client.listFiles(query)
        val second = client.listFiles(query, pageToken = first.nextPageToken)

        assertEquals(listOf("a"), first.files.map { it.id })
        assertEquals(listOf("b"), second.files.map { it.id })
        assertNull(second.nextPageToken)
        assertEquals(listOf(null, "next"), tokens)
    }

    @Test
    fun `generated IDs are validated`() = runTest {
        val client = client { request ->
            assertEquals("/drive/v3/files/generateIds", request.url.encodedPath)
            assertEquals("2", request.url.parameters["count"])
            // The method has no such parameter.
            assertNull(request.supportsAllDrives)
            json("""{"ids":["good","bad id"]}""")
        }

        assertFailsWith<GoogleDriveException.Protocol> { client.generateFileIds(2) }
    }

    @Test
    fun `create file starts a session and uploads the content to it`() = runTest {
        val requests = mutableListOf<Pair<HttpRequestData, ByteArray>>()
        val client = client { request ->
            requests += request to request.body.toByteArray()
            when (request.method) {
                HttpMethod.Post -> respond(
                    content = "",
                    headers = headersOf(
                        HttpHeaders.Location,
                        "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=u1",
                    ),
                )

                else -> json(fileJson(id = "reserved"))
            }
        }

        val file = client.createFile(
            file = GoogleDriveNewFile(
                id = "reserved",
                name = "vault.kdbx",
                parentId = "folder1",
                mimeType = "application/x-keepass2",
                appProperties = mapOf("keyguard" to "kdbx"),
            ),
            contentLength = 3,
        ) { sink -> sink.write(byteArrayOf(7, 8, 9)) }

        assertEquals("reserved", file.id)
        val (start, metadata) = requests[0]
        assertEquals("/upload/drive/v3/files", start.url.encodedPath)
        assertEquals("resumable", start.url.parameters["uploadType"])
        assertEquals("true", start.supportsAllDrives)
        assertEquals("3", start.headers["X-Upload-Content-Length"])
        assertEquals("application/x-keepass2", start.headers["X-Upload-Content-Type"])
        val json = Json.parseToJsonElement(metadata.decodeToString()).jsonObject
        assertEquals("reserved", json["id"]?.jsonPrimitive?.content)
        assertEquals("folder1", json["parents"]?.jsonArray?.single()?.jsonPrimitive?.content)
        assertEquals("kdbx", json["appProperties"]?.jsonObject?.get("keyguard")?.jsonPrimitive?.content)

        val (put, content) = requests[1]
        assertEquals(HttpMethod.Put, put.method)
        assertEquals("u1", put.url.parameters["upload_id"])
        assertNull(put.headers[HttpHeaders.Authorization])
        assertContentEquals(byteArrayOf(7, 8, 9), content)
    }

    @Test
    fun `an upload session on another host is refused`() = runTest {
        val methods = mutableListOf<HttpMethod>()
        val client = client { request ->
            methods += request.method
            respond(
                content = "",
                headers = headersOf(HttpHeaders.Location, "https://attacker.example/upload?upload_id=u1"),
            )
        }

        assertFailsWith<GoogleDriveException.Protocol> {
            client.updateFileContent("file1", contentLength = 1) { it.writeByte(1) }
        }
        assertEquals(listOf(HttpMethod.Patch), methods)
    }

    @Test
    fun `update file content patches the existing file`() = runTest {
        val paths = mutableListOf<String>()
        val client = client { request ->
            paths += "${request.method.value} ${request.url.encodedPath} ${request.supportsAllDrives}"
            when (request.method) {
                HttpMethod.Patch -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.Location, "https://www.googleapis.com/upload?upload_id=u2"),
                )

                else -> json(fileJson(id = "file1", headRevisionId = "rev2"))
            }
        }

        val file = client.updateFileContent("file1", contentLength = 1) { it.writeByte(1) }

        assertEquals("rev2", file.headRevisionId)
        assertEquals(listOf("PATCH /upload/drive/v3/files/file1 true", "PUT /upload null"), paths)
    }

    /** A v2 entity tag has quotes, which JSON escapes. */
    private fun versionJson(
        trashed: Boolean = false,
    ) = """
        {"id":"file1","etag":"\"etag2\"","headRevisionId":"rev2","fileSize":"3",
         "modifiedDate":"2026-11-26T11:00:00.000Z","labels":{"trashed":$trashed}}
    """.trimIndent()

    @Test
    fun `get file version reads the entity tag from v2`() = runTest {
        val client = client { request ->
            assertEquals("/drive/v2/files/file1", request.url.encodedPath)
            assertEquals("true", request.supportsAllDrives)
            assertEquals(
                "id,etag,headRevisionId,fileSize,modifiedDate,labels/trashed",
                request.url.parameters["fields"],
            )
            json(versionJson(trashed = true))
        }

        val version = client.getFileVersion("file1")!!
        assertEquals("\"etag2\"", version.etag)
        assertEquals("rev2", version.headRevisionId)
        assertEquals(3L, version.size)
        assertEquals(Instant.parse("2026-11-26T11:00:00Z"), version.modifiedTime)
        assertTrue(version.trashed)
    }

    @Test
    fun `get file version returns null for a missing file`() = runTest {
        val client = client { error(HttpStatusCode.NotFound, "notFound") }

        assertNull(client.getFileVersion("file1"))
    }

    @Test
    fun `a conditional update starts a v2 session with the entity tag`() = runTest {
        val requests = mutableListOf<String>()
        val allDrives = mutableListOf<String?>()
        val client = client { request ->
            requests += "${request.method.value} ${request.url.encodedPath} ${request.headers[HttpHeaders.IfMatch]}"
            allDrives += request.supportsAllDrives
            when (request.url.encodedPath) {
                "/upload/drive/v2/files/file1" -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.Location, "https://www.googleapis.com/upload?upload_id=u4"),
                )

                else -> json(versionJson())
            }
        }

        val version = client.updateFileContentIfMatch("file1", "\"etag1\"", contentLength = 1) { it.writeByte(1) }

        assertEquals("\"etag2\"", version.etag)
        assertEquals(listOf("PUT /upload/drive/v2/files/file1 \"etag1\"", "PUT /upload null"), requests)
        assertEquals(listOf("true", null), allDrives)
    }

    @Test
    fun `a conditional update of a changed file fails the precondition`() = runTest {
        val client = client { request ->
            when (request.url.encodedPath) {
                "/upload/drive/v2/files/file1" -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.Location, "https://www.googleapis.com/upload?upload_id=u5"),
                )

                else -> error(HttpStatusCode.PreconditionFailed, "conditionNotMet")
            }
        }

        assertFailsWith<GoogleDriveException.PreconditionFailed> {
            client.updateFileContentIfMatch("file1", "\"etag1\"", contentLength = 1) { it.writeByte(1) }
        }
    }

    @Test
    fun `a failed upload is not retried`() = runTest {
        var puts = 0
        val client = client { request ->
            when (request.method) {
                HttpMethod.Post -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.Location, "https://www.googleapis.com/upload?upload_id=u3"),
                )

                else -> {
                    puts += 1
                    error(HttpStatusCode.ServiceUnavailable)
                }
            }
        }

        assertFailsWith<GoogleDriveException.Transient> {
            client.createFile(GoogleDriveNewFile(name = "a", parentId = "root"), contentLength = 1) {
                it.writeByte(1)
            }
        }
        assertEquals(1, puts)
    }

    @Test
    fun `a reserved ID in use is reported as already existing`() = runTest {
        val client = client { error(HttpStatusCode.Conflict, "fileIdInUse") }

        assertFailsWith<GoogleDriveException.AlreadyExists> {
            client.createFile(GoogleDriveNewFile(id = "reserved", name = "a", parentId = "root"), 1) {
                it.writeByte(1)
            }
        }
    }

    @Test
    fun `an upload body of the wrong length fails`() = runTest {
        val client = client { request ->
            when (request.method) {
                HttpMethod.Post -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.Location, "https://www.googleapis.com/upload?upload_id=u4"),
                )

                else -> {
                    // Engines report a failed body as a transport failure.
                    try {
                        (request.body as OutgoingContent.WriteChannelContent).writeTo(ByteChannel())
                    } catch (e: Exception) {
                        throw IOException("broken pipe", e)
                    }
                    json(fileJson())
                }
            }
        }

        assertFailsWith<IllegalStateException> {
            client.createFile(GoogleDriveNewFile(name = "a", parentId = "root"), contentLength = 3) {
                it.writeByte(1)
            }
        }
    }

    @Test
    fun `a failure of the upload body is rethrown as is`() = runTest {
        val failure = IOException("local file is gone")
        val client = client { request ->
            when (request.method) {
                HttpMethod.Patch -> respond(
                    content = "",
                    headers = headersOf(HttpHeaders.Location, "https://www.googleapis.com/upload?upload_id=u5"),
                )

                else -> {
                    try {
                        (request.body as OutgoingContent.WriteChannelContent).writeTo(ByteChannel())
                    } catch (e: Exception) {
                        throw IOException("broken pipe", e)
                    }
                    json(fileJson())
                }
            }
        }

        val e = assertFailsWith<IOException> {
            client.updateFileContent("file1", contentLength = 1) { throw failure }
        }
        assertSame(failure, e)
    }

    @Test
    fun `a rejected token is refreshed once`() = runTest {
        val refreshes = mutableListOf<Boolean>()
        val client = client(
            tokens = { forceRefresh ->
                refreshes += forceRefresh
                if (forceRefresh) "fresh" else "stale"
            },
        ) { request ->
            if (request.headers[HttpHeaders.Authorization] == "Bearer stale") {
                error(HttpStatusCode.Unauthorized, "authError")
            } else {
                json(fileJson())
            }
        }

        client.getFile("file1")

        assertEquals(listOf(false, true), refreshes)
    }

    @Test
    fun `a token rejected after a refresh fails`() = runTest {
        var requests = 0
        val client = client {
            requests += 1
            error(HttpStatusCode.Unauthorized, "authError")
        }

        assertFailsWith<GoogleDriveException.AuthenticationFailed> { client.about() }
        assertEquals(2, requests)
    }

    @Test
    fun `a read is retried after a transient failure`() = runTest {
        var requests = 0
        val client = client {
            requests += 1
            when (requests) {
                1 -> error(HttpStatusCode.ServiceUnavailable, "backendError")
                2 -> error(HttpStatusCode.Forbidden, "userRateLimitExceeded")
                else -> json(fileJson())
            }
        }

        client.getFile("file1")

        assertEquals(3, requests)
    }

    @Test
    fun `create folder posts the folder metadata`() = runTest {
        val client = client { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("/drive/v3/files", request.url.encodedPath)
            assertEquals("true", request.supportsAllDrives)
            val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            assertEquals(GoogleDrive.MIME_TYPE_FOLDER, body["mimeType"]?.jsonPrimitive?.content)
            assertEquals("root", body["parents"]?.jsonArray?.single()?.jsonPrimitive?.content)
            json(fileJson(id = "folder2", name = "Keyguard"))
        }

        assertEquals("folder2", client.createFolder("Keyguard", "root").id)
    }

    @Test
    fun `a folder creation is not retried`() = runTest {
        var requests = 0
        val client = client {
            requests += 1
            error(HttpStatusCode.ServiceUnavailable, "backendError")
        }

        assertFailsWith<GoogleDriveException.Transient> { client.createFolder("Keyguard", "root") }
        assertEquals(1, requests)
    }

    @Test
    fun `a full drive is reported as such`() = runTest {
        val client = client { error(HttpStatusCode.Forbidden, "storageQuotaExceeded") }

        assertFailsWith<GoogleDriveException.QuotaExceeded> { client.createFolder("Keyguard", "root") }
    }

    @Test
    fun `other forbidden responses are a denied permission`() = runTest {
        val client = client { error(HttpStatusCode.Forbidden, "appNotAuthorizedToFile") }

        assertFailsWith<GoogleDriveException.PermissionDenied> { client.getFile("file1") }
    }

    @Test
    fun `deleting a missing file succeeds`() = runTest {
        val client = client { request ->
            assertEquals(HttpMethod.Delete, request.method)
            assertEquals("true", request.supportsAllDrives)
            error(HttpStatusCode.NotFound, "notFound")
        }

        client.deleteFile("file1")
    }

    @Test
    fun `a client that follows redirects is rejected`() {
        val http = HttpClient(MockEngine { respond("") })
        try {
            assertFailsWith<IllegalArgumentException> {
                KtorGoogleDriveClient(http, GoogleDriveClientConfig({ "token" }))
            }
        } finally {
            http.close()
        }
    }
}
