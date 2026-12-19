package com.artemchep.keyguard.provider.bitwarden.api.builder

import com.artemchep.keyguard.provider.bitwarden.entity.ErrorEntity
import com.artemchep.keyguard.test.assertResponseDecodeCancellation
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.reflect.KClass
import kotlin.test.Test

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
        assertResponseDecodeCancellation(status, type) { client ->
            client.get("https://example.com/").bodyOrApiException<Payload>()
        }
    }
}
