package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.relays.api.anonaddy.AnonAddyEmailRelay
import com.artemchep.keyguard.common.service.relays.api.cloudflare.CloudflareEmailRelay
import com.artemchep.keyguard.common.service.relays.api.fastmail.FastmailEmailRelay
import com.artemchep.keyguard.common.service.relays.api.firefoxrelay.FirefoxRelayEmailRelay
import com.artemchep.keyguard.common.service.relays.api.forwardemail.ForwardEmailEmailRelay
import com.artemchep.keyguard.common.service.relays.api.simplelogin.SimpleLoginEmailRelay
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.test.TestCryptoGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EmailRelayCancellationTest {
    @Test
    fun `Cloudflare propagates cancellation while decoding a successful response`() = runTest {
        assertDecodeCancellation(HttpStatusCode.OK) { client ->
            val crypto = object : TestCryptoGenerator() {
                override fun random(range: IntRange) = range.first
            }
            CloudflareEmailRelay(client, crypto).generate(
                context = GeneratorContext(host = "example.org"),
                config = persistentMapOf(
                    "apiToken" to "MY_TOKEN",
                    "zoneId" to "ZONE_ID",
                    "domain" to "example.com",
                    "destinationEmail" to "user@example.net",
                ),
            ).bind()
        }
    }

    @Test
    fun `Fastmail propagates cancellation while decoding an error response`() = runTest {
        assertDecodeCancellation(HttpStatusCode.BadRequest) { client ->
            FastmailEmailRelay(client).generate(
                context = GeneratorContext(host = "example.org"),
                config = persistentMapOf("apiKey" to "MY_TOKEN"),
            ).bind()
        }
    }

    @Test
    fun `AnonAddy propagates cancellation while decoding an error response`() = runTest {
        assertErrorDecodeCancellation(::AnonAddyEmailRelay)
    }

    @Test
    fun `Firefox Relay propagates cancellation while decoding an error response`() = runTest {
        assertErrorDecodeCancellation(::FirefoxRelayEmailRelay)
    }

    @Test
    fun `Forward Email propagates cancellation while decoding an error response`() = runTest {
        assertErrorDecodeCancellation { ForwardEmailEmailRelay(Base64ServiceImpl(), it) }
    }

    @Test
    fun `SimpleLogin propagates cancellation while decoding an error response`() = runTest {
        assertErrorDecodeCancellation(::SimpleLoginEmailRelay)
    }

    @Test
    fun `relay errors preserve provider messages and fall back to the HTTP status`() = runTest {
        val body = """{"message":"First","detail":"Details","error":"Second"}"""
        assertRelayError("First", body, ::AnonAddyEmailRelay)
        assertRelayError("Details", body, ::FirefoxRelayEmailRelay)
        assertRelayError("Second", body, ::SimpleLoginEmailRelay)
        val forward = { client: HttpClient -> ForwardEmailEmailRelay(Base64ServiceImpl(), client) }
        assertRelayError("First", body, forward)
        assertRelayError("Second", """{"error":"Second"}""", forward)
        assertRelayError("Bad Request", "invalid JSON", forward)
    }

    private suspend fun assertRelayError(expected: String, body: String, relay: (HttpClient) -> EmailRelay) {
        val client = HttpClient(MockEngine {
            respond(body, HttpStatusCode.BadRequest, headersOf(HttpHeaders.ContentType, "application/json"))
        }) {
            install(ContentNegotiation) {
                register(ContentType.Application.Json, KotlinxSerializationConverter(Json))
            }
        }
        try {
            val error = assertFailsWith<IllegalArgumentException> { generate(relay(client)) }
            assertEquals(expected, error.message)
        } finally {
            client.close()
        }
    }

    private suspend fun assertErrorDecodeCancellation(relay: (HttpClient) -> EmailRelay) {
        assertDecodeCancellation(HttpStatusCode.BadRequest) { client -> generate(relay(client)) }
    }

    private suspend fun generate(relay: EmailRelay) = relay.generate(
        context = GeneratorContext(host = "example.org"),
        config = persistentMapOf("apiKey" to "MY_TOKEN", "domain" to "example.com"),
    ).bind()

    private suspend fun assertDecodeCancellation(
        status: HttpStatusCode,
        generate: suspend (HttpClient) -> Unit,
    ) {
        val plugin = createClientPlugin("CancelDecode") {
            transformResponseBody { _, _, requestedType ->
                if (requestedType.type == JsonObject::class) {
                    throw CancellationException("Decode cancelled")
                }
                null
            }
        }
        val client = HttpClient(MockEngine { respond("{}", status) }) {
            install(plugin)
            install(ContentNegotiation) {
                register(ContentType.Application.Json, KotlinxSerializationConverter(Json))
            }
        }
        try {
            val error = assertFailsWith<CancellationException> { generate(client) }
            assertEquals("Decode cancelled", error.message)
        } finally {
            client.close()
        }
    }
}
