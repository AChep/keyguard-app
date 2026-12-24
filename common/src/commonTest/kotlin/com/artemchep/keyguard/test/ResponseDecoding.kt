package com.artemchep.keyguard.test

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal suspend fun assertResponseDecodeCancellation(
    status: HttpStatusCode,
    type: KClass<*>,
    configure: HttpClientConfig<*>.() -> Unit = {},
    call: suspend (HttpClient) -> Unit,
) {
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
        configure()
    }
    try {
        val error = assertFailsWith<CancellationException> { call(client) }
        assertEquals("Decode cancelled", error.message)
    } finally {
        client.close()
    }
}
