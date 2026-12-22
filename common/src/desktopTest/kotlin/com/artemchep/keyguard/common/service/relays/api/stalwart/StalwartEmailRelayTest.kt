package com.artemchep.keyguard.common.service.relays.api.stalwart

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StalwartEmailRelayTest {
    private val config = persistentMapOf(
        "base_url" to " https://mail.example.org:8443/stalwart/ ",
        "apiKey" to " API_example ",
    )
    private val address = "zxyfllrzrnh2rder.a7yy1000nmnenfufngx6ua75@example.org"
    private val success = """{"methodResponses":[["x:MaskedEmail/set",{
        "accountId":"b","created":{"new":{"email":"$address","id":"abc"}}
    },"0"]],"sessionState":"a"}"""

    @Test
    fun `creates a masked address for the site on the selected domain`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        client(requests).use { http ->
            val alias = StalwartEmailRelay(http).generate(
                GeneratorContext(host = " example.com "),
                config.putting("domain", " @Example.ORG "),
            ).bind()
            assertEquals(address, alias)
        }
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("https://mail.example.org:8443/stalwart/jmap/", request.url.toString())
        assertEquals("Bearer API_example", request.headers[HttpHeaders.Authorization])
        assertEquals(ContentType.Application.Json, request.body.contentType)
        assertRequest(request, """{"emailDomain":"example.org","forDomain":"https://example.com"}""")
    }

    @Test
    fun `omits absent fields and sends only the website origin`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        client(requests).use { http ->
            val relay = StalwartEmailRelay(http)
            assertEquals(address, relay.generate(GeneratorContext(null), config).bind())
            relay.generate(GeneratorContext(" "), config.putting("domain", " ")).bind()
            relay.generate(GeneratorContext("https://example.net/login?next=private#form"), config).bind()
        }
        assertEquals(3, requests.size)
        assertRequest(requests[0], "{}")
        assertRequest(requests[1], "{}")
        assertRequest(requests[2], """{"forDomain":"https://example.net"}""")
    }

    @Test
    fun `validates configuration before contacting a server`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        client(requests).use { http ->
            val relay = StalwartEmailRelay(http)
            for (key in config.keys) {
                for (invalid in listOf(config.removing(key), config.putting(key, " "))) {
                    val error = assertFailsWith<IllegalArgumentException> {
                        relay.generate(GeneratorContext(null), invalid).bind()
                    }
                    assertEquals(relay.schema.getValue(key).title, assertIs<Readable>(error).title)
                }
            }
            for (url in listOf(
                "mail.example.org",
                "file:///etc",
                "https:///path",
                "https://user:pass@example.org",
                "https://example.org?key=value",
                "https://example.org#fragment",
            )) {
                val error = assertFailsWith<IllegalArgumentException>(url) {
                    relay.generate(GeneratorContext(null), config.putting("base_url", url)).bind()
                }
                assertEquals(TextHolder.Res(Res.string.error_invalid_url), assertIs<Readable>(error).title)
            }
            val error = assertFailsWith<IllegalArgumentException> {
                relay.generate(GeneratorContext(null), config.putting("domain", "example.org/path")).bind()
            }
            assertEquals(TextHolder.Res(Res.string.error_invalid_domain), assertIs<Readable>(error).title)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `surfaces JMAP method and creation errors on HTTP success`() = runTest {
        for ((call, expected) in listOf(
            """["error",{"type":"unknownMethod"},"0"]""" to "unknownMethod",
            """["error",{"description":" ","type":"unknownMethod"},"0"]""" to "unknownMethod",
            """["x:MaskedEmail/set",{
                "created":{"new":{"email":"$address"}},
                "notCreated":{"new":{"type":"forbidden"}}
            },"0"]""" to "forbidden",
            """["x:MaskedEmail/set",{"notCreated":{"new":{"type":"overQuota","description":"Limit reached"}}},"0"]""" to
                    "Limit reached",
            """["x:MaskedEmail/set",{"notCreated":{"new":{"type":"forbidden"}}},"0"]""" to "forbidden",
        )) {
            client(content = """{"methodResponses":[$call]}""").use { http ->
                val error = assertFailsWith<IllegalArgumentException> {
                    StalwartEmailRelay(http).generate(GeneratorContext(null), config).bind()
                }
                assertEquals(TextHolder.Value(expected), assertIs<Readable>(error).text)
            }
        }
    }

    @Test
    fun `rejects malformed or unrelated responses`() = runTest {
        for (body in listOf(
            "not JSON",
            "{}",
            """{"methodResponses":[[]]}""",
            success.replace("x:MaskedEmail/set", "MaskedEmail/set"),
            success.replace("\"0\"", "\"other\""),
            success.replace("\"0\"", "0"),
            success.replace("\"0\"]", "\"0\"],[\"error\",{},\"1\"]"),
            success.replace("\"new\"", "\"other\""),
            success.replace("\"$address\"", "null"),
            success.replace(address, "not an address"),
        )) {
            client(content = body).use { http ->
                assertFailsWith<IllegalArgumentException>(body) {
                    StalwartEmailRelay(http).generate(GeneratorContext(null), config).bind()
                }
            }
        }
    }

    @Test
    fun `does not redirect or retry a failed creation`() = runTest {
        for ((status, body, expected) in listOf(
            Triple(HttpStatusCode.TemporaryRedirect, success, "Temporary Redirect"),
            Triple(HttpStatusCode.Unauthorized, """{"detail":"Invalid token"}""", "Invalid token"),
            Triple(HttpStatusCode.BadGateway, "<html>Gateway error</html>", "Bad Gateway"),
        )) {
            val requests = mutableListOf<HttpRequestData>()
            client(requests, body, status).use { http ->
                val error = assertFailsWith<IllegalArgumentException> {
                    StalwartEmailRelay(http).generate(GeneratorContext(null), config).bind()
                }
                assertEquals(TextHolder.Value(expected), assertIs<Readable>(error).text)
            }
            assertEquals(1, requests.size)
        }
    }

    private fun assertRequest(request: HttpRequestData, fields: String) {
        val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
        val expected = """{
            "using":["urn:ietf:params:jmap:core","urn:stalwart:jmap"],
            "methodCalls":[["x:MaskedEmail/set",{"create":{"new":$fields}},"0"]]
        }"""
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(body))
    }

    private fun client(
        requests: MutableList<HttpRequestData> = mutableListOf(),
        content: String = success,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = HttpClient(MockEngine { request ->
        requests += request
        respond(content, status, Headers.build {
            append(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            if (status == HttpStatusCode.TemporaryRedirect) {
                append(HttpHeaders.Location, "https://other.example.org/jmap/")
            }
        })
    }) {
        install(ContentNegotiation) {
            register(ContentType.Application.Json, KotlinxSerializationConverter(Json))
        }
        install(HttpRequestRetry) { retryOnServerErrors(maxRetries = 1) }
    }
}
