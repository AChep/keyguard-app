package com.artemchep.keyguard.util.webdav

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Where the limits of a recursive listing are, at their real size. A native debug build takes seconds to parse the
 * responses, so only the desktop JVM runs these. `KtorWebDavClientTest` checks on every platform, with lower
 * limits, what counts towards them.
 */
class WebDavListingLimitTest {
    @Test
    fun `a listing takes 100000 entries and not one more`() = runTest {
        // The initial stat and the ten folders are 11 entries.
        assertEquals(99_989, clientWithFiles(99_989).list("").size)

        val error = assertFailsWith<WebDavException.Protocol> { clientWithFiles(99_990).list("") }
        assertEquals("9", error.path)
    }

    @Test
    fun `a listing takes 64 MiB of XML`() = runTest {
        val page = "$START<!--".padEnd(8 * 1024 * 1024 - PAGE_END.length, 'x') + PAGE_END
        val client = client { page }

        // The root responses and seven full 8 MiB pages leave less than 8 MiB for the eighth.
        val error = assertFailsWith<WebDavException.Protocol> { client.list("") }
        assertEquals("7", error.path)
    }

    /** A client of a server with [count] files, spread over ten folders. */
    private fun clientWithFiles(count: Int): KtorWebDavClient = client { folder ->
        val path = "$ROOT$folder/"
        val files = count / FOLDERS + if (folder < count % FOLDERS) 1 else 0
        (0 until files).joinToString(separator = "", prefix = START, postfix = END) { response("$path$it") }
    }

    /** A client of a server with ten folders, each with the PROPFIND response [content] returns for its index. */
    private fun client(content: (folder: Int) -> String): KtorWebDavClient {
        val folders = (0 until FOLDERS).joinToString(separator = "") { response("$ROOT$it/") }
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            val xml = when {
                request.headers["Depth"] == "0" -> "$START${response(ROOT, COLLECTION)}$END"
                path == ROOT -> "$START$folders$END"
                else -> content(path.removePrefix(ROOT).removeSuffix("/").toInt())
            }
            respond(xml, status = HttpStatusCode(207, "Multi-Status"))
        }
        return KtorWebDavClient(HttpClient(engine), WebDavClientConfig("https://example.com$ROOT"))
    }

    private fun response(
        href: String,
        properties: String = "",
    ) = "<response><href>$href</href>$properties</response>"

    private companion object {
        const val ROOT = "/dav/root/"
        const val FOLDERS = 10
        const val START = "<multistatus xmlns='DAV:'>"
        const val END = "</multistatus>"
        const val PAGE_END = "-->$END"
        const val COLLECTION = "<propstat><prop><resourcetype><collection/></resourcetype></prop>" +
            "<status>HTTP/1.1 200 OK</status></propstat>"
    }
}
