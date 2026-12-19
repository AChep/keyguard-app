package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.relays.api.simplelogin.SimpleLoginEmailRelay
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

class BrowserAliasClientTest {
    @Test
    fun `a creation POST is never replayed even on a lost response or server failure`() = runBlocking {
        val count = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val status = AtomicInteger(201)
        server.createContext("/api/alias/random/new") { exchange ->
            exchange.use {
                count.incrementAndGet()
                if (status.get() == 0) return@use
                if (status.get() == 503) it.responseHeaders.add("Retry-After", "0")
                val body = """{"alias":"mint@example.net"}""".encodeToByteArray()
                it.responseHeaders.add("Content-Type", "application/json")
                it.sendResponseHeaders(status.get(), body.size.toLong())
                it.responseBody.write(body)
            }
        }
        server.start()
        try {
            browserAliasClient(OkHttpClient(), Json).use { client ->
                val relay = SimpleLoginEmailRelay(client)
                val config = persistentMapOf(
                    "apiKey" to "test",
                    "base_url" to "http://127.0.0.1:${server.address.port}",
                )
                val create = relay.generate(GeneratorContext(null), config)
                assertEquals("mint@example.net", create.bind())
                assertEquals(1, count.getAndSet(0))
                for (failure in listOf(429, 503, 0)) {
                    status.set(failure)
                    assertFails { create.bind() }
                    assertEquals(1, count.getAndSet(0), "status $failure")
                }
            }
        } finally {
            server.stop(0)
        }
    }
}
