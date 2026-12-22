package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.relays.api.anonaddy.AnonAddyEmailRelay
import com.artemchep.keyguard.common.service.relays.api.duckduckgo.DuckDuckGoEmailRelay
import com.artemchep.keyguard.common.service.relays.api.firefoxrelay.FirefoxRelayEmailRelay
import com.artemchep.keyguard.common.service.relays.api.forwardemail.ForwardEmailEmailRelay
import com.artemchep.keyguard.common.service.relays.api.improvmx.ImprovMxEmailRelay
import com.artemchep.keyguard.common.service.relays.api.mailcow.MailcowEmailRelay
import com.artemchep.keyguard.common.service.relays.api.migadu.MigaduEmailRelay
import com.artemchep.keyguard.common.service.relays.api.simplelogin.SimpleLoginEmailRelay
import com.artemchep.keyguard.common.service.relays.api.stalwart.StalwartEmailRelay
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_invalid_domain
import com.artemchep.keyguard.test.TestCryptoGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class EmailRelayContractTest {
    private val context = GeneratorContext("example.org")
    private val config = persistentMapOf("apiKey" to " key ", "domain" to "Example.COM")

    @Test
    fun `local parts consume eight draws from the full lowercase alphanumeric alphabet`() {
        var draws = 0
        val crypto = object : TestCryptoGenerator() {
            override fun random(range: IntRange): Int {
                assertEquals(0..35, range)
                return draws++ % 36
            }
        }
        val parts = List(5) { crypto.generateRelayLocalPart() }
        assertEquals(listOf("abcdefgh", "ijklmnop", "qrstuvwx", "yz012345", "6789abcd"), parts)
        assertEquals(40, draws)
    }

    @Test
    fun `a supplied domain that becomes empty is invalid even when the field is optional`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val invalid = config.putting("domain", " @ ")
            .putting("email", "admin@example.org")
            .putting("base_url", "https://mail.example.org")
        client("{}", requests = requests).use { http ->
            val crypto = TestCryptoGenerator()
            val base64 = Base64ServiceImpl()
            val relays = listOf(
                ImprovMxEmailRelay(base64, http, crypto),
                MailcowEmailRelay(http, crypto),
                MigaduEmailRelay(base64, http, crypto),
                StalwartEmailRelay(http),
            )
            for (relay in relays) {
                val error = assertFailsWith<IllegalArgumentException>(relay.name) {
                    relay.generate(context, invalid).bind()
                }
                assertEquals("${relay.name} email alias request failed", error.message)
                assertEquals(TextHolder.Res(Res.string.error_invalid_domain), assertIs<Readable>(error).title)
            }
        }
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `providers that require only presence keep raw credentials and distinct alias formats`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val body = """{
            "data":{"email":"addy@example.org"}, "address":"prefix", "full_address":"firefox@example.org",
            "alias":"simple@example.org", "name":"forward", "domain":{}
        }"""
        client(body, requests = requests).use { http ->
            assertEquals("addy@example.org", AnonAddyEmailRelay(http).generate(context, config).bind())
            assertEquals("prefix@duck.com", DuckDuckGoEmailRelay(http).generate(context, config).bind())
            assertEquals("firefox@example.org", FirefoxRelayEmailRelay(http).generate(context, config).bind())
            val forward = ForwardEmailEmailRelay(Base64ServiceImpl(), http)
            assertEquals("forward@Example.COM", forward.generate(context, config).bind())
            val simple = config.putting("base_url", " https://login.example.org/self/ ").putting("mode", "word")
            assertEquals("simple@example.org", SimpleLoginEmailRelay(http).generate(context, simple).bind())
        }

        assertEquals(
            listOf("Bearer  key ", "Bearer  key ", "Token  key ", "Basic IGtleSA6", null),
            requests.map { it.headers[HttpHeaders.Authorization] },
        )
        val simple = requests.last()
        assertEquals(" key ", simple.headers["Authentication"])
        assertEquals(
            "https://login.example.org/self/api/alias/random/new?hostname=example.org&mode=word",
            simple.url.toString(),
        )
    }

    @Test
    fun `missing keys and missing aliases keep their original errors`() = runTest {
        client("{}").use { http ->
            val relays = listOf(
                AnonAddyEmailRelay(http),
                DuckDuckGoEmailRelay(http),
                FirefoxRelayEmailRelay(http),
                ForwardEmailEmailRelay(Base64ServiceImpl(), http),
                SimpleLoginEmailRelay(http),
            )
            for (relay in relays) {
                val missingKey = assertFailsWith<IllegalArgumentException>(relay.name) {
                    relay.generate(context, persistentMapOf()).bind()
                }
                assertEquals("API key is required for creating an email alias.", missingKey.message)
                val missingAlias = assertFailsWith<IllegalArgumentException>(relay.name) {
                    relay.generate(context, config.putting("apiKey", "")).bind()
                }
                assertEquals(
                    "Email alias is missing from the response. Please report this to the developer.",
                    missingAlias.message,
                )
            }
        }
    }

    @Test
    fun `DuckDuckGo ignores the error body and Forward Email stops on a malformed message`() = runTest {
        client("""{"message":{},"error":"Other"}""", HttpStatusCode.BadRequest).use { http ->
            for (relay in listOf(DuckDuckGoEmailRelay(http), ForwardEmailEmailRelay(Base64ServiceImpl(), http))) {
                val error = assertFailsWith<IllegalArgumentException> { relay.generate(context, config).bind() }
                assertEquals("Bad Request", error.message)
            }
        }
    }

    private fun client(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
        requests: MutableList<HttpRequestData> = mutableListOf(),
    ) = HttpClient(
        MockEngine { request ->
            requests += request
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        },
    ) {
        install(ContentNegotiation) {
            register(ContentType.Application.Json, KotlinxSerializationConverter(Json))
        }
    }
}
