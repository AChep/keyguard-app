package com.artemchep.keyguard.provider.bitwarden.api.builder

import com.artemchep.keyguard.provider.bitwarden.entity.ErrorEntity
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HttpResponseCancellationTest {
    @Test
    fun `successful response decoding propagates cancellation`() = runTest {
        assertDecodeCancellation(HttpStatusCode.OK, Payload::class)
    }

    @Test
    fun `API error decoding propagates cancellation`() = runTest {
        assertDecodeCancellation(HttpStatusCode.BadRequest, ErrorEntity::class)
    }

    @Test
    fun `fallback JSON decoding propagates cancellation`() = runTest {
        // Without a converter for ErrorEntity, decoding falls through to JsonObject.
        assertDecodeCancellation(HttpStatusCode.BadRequest, JsonObject::class)
    }

    private class Payload

    private suspend fun assertDecodeCancellation(status: HttpStatusCode, type: KClass<*>) {
        val plugin = createClientPlugin("CancelDecode") {
            transformResponseBody { _, _, requestedType ->
                if (requestedType.type == type) {
                    throw CancellationException("Decode cancelled")
                }
                null
            }
        }
        val client = HttpClient(MockEngine { respond("{}", status) }) {
            install(plugin)
        }
        try {
            val response = client.get("https://example.com/")
            val error = assertFailsWith<CancellationException> {
                response.bodyOrApiException<Payload>()
            }
            assertEquals("Decode cancelled", error.message)
        } finally {
            client.close()
        }
    }
}
