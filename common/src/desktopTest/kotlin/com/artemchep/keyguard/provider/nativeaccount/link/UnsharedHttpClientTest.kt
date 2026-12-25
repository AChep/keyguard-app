package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Each account's HTTP client keeps connections of its own: a relay never sees two accounts
 * of one device on one connection that was kept alive.
 */
class UnsharedHttpClientTest {
    @Test
    fun `two clients, one request each to one server, arrive on two connections`() = runBlocking {
        val ports = Collections.synchronizedList(mutableListOf<Int>())
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            ports += exchange.remoteAddress.port
            val body = "ok".encodeToByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val json = createApplicationJson()
        val url = "http://127.0.0.1:${server.address.port}/"
        val clients = List(2) { unsharedHttpClient(json) }
        try {
            clients.forEach { client -> assertEquals("ok", client.get(url).bodyAsText()) }
            // A client's second request goes on the connection it kept alive: the server does keep them.
            assertEquals("ok", clients[0].get(url).bodyAsText())
            assertEquals(3, ports.size)
            assertEquals(ports[0], ports[2])
            assertNotEquals(ports[0], ports[1], "The two clients shared a connection.")
        } finally {
            clients.forEach { it.close() }
            server.stop(0)
        }
    }
}
