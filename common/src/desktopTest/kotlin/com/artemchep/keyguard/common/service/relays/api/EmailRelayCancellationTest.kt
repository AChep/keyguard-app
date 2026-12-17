package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.relays.api.cloudflare.CloudflareEmailRelay
import com.artemchep.keyguard.common.service.relays.api.fastmail.FastmailEmailRelay
import com.artemchep.keyguard.test.TestCryptoGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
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
