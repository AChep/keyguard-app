package com.artemchep.keyguard.feature.auth.oauth

import io.ktor.http.Url
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class LoopbackServerTest {
    private val handler = LoopbackHandler { request, origin ->
        if (request?.path == "/done" && request.isFor(origin)) {
            LoopbackExchange(LoopbackHttpResponse(status = 200, body = "bye".encodeToByteArray()), "ok")
        } else {
            LoopbackExchange(LoopbackHttpResponse(status = 404))
        }
    }

    @Test
    fun `the server answers on 127_0_0_1 until a request completes the attempt`() = runBlocking {
        withTimeout(10.seconds) {
            val result = CompletableDeferred<String>()
            val origin = CompletableDeferred<String>()
            val server = async {
                serveLoopback(
                    isDone = { result.isCompleted },
                    handler = handler,
                    finish = { result.complete(it) },
                    launch = { origin.complete(it) },
                )
            }
            val url = Url(origin.await())
            assertEquals("127.0.0.1", url.host)

            assertTrue(send(url, "/other").startsWith("HTTP/1.1 404"))
            assertTrue(send(url, "/done", host = "localhost:${url.port}").startsWith("HTTP/1.1 404"))
            val response = send(url, "/done")
            assertTrue(response.startsWith("HTTP/1.1 200"))
            assertTrue(response.endsWith("\r\n\r\nbye"))
            assertEquals("ok", result.await())
            server.await()
        }
    }

    @Test
    fun `a broken request does not end the attempt`() = runBlocking {
        withTimeout(10.seconds) {
            val result = CompletableDeferred<String>()
            val origin = CompletableDeferred<String>()
            val server = async {
                serveLoopback(
                    isDone = { result.isCompleted },
                    handler = handler,
                    finish = { result.complete(it) },
                    launch = { origin.complete(it) },
                )
            }
            val url = Url(origin.await())
            withContext(Dispatchers.IO) {
                // Connects and leaves before sending a whole header.
                Socket("127.0.0.1", url.port).use { it.getOutputStream().write("GET /done".toByteArray()) }
            }

            assertTrue(send(url, "/done").startsWith("HTTP/1.1 200"))
            assertEquals("ok", result.await())
            server.await()
        }
    }

    private suspend fun send(
        url: Url,
        path: String,
        host: String = "127.0.0.1:${url.port}",
    ): String = withContext(Dispatchers.IO) {
        Socket("127.0.0.1", url.port).use { socket ->
            val request = listOf("GET $path HTTP/1.1", "Host: $host")
                .joinToString("\r\n", postfix = "\r\n\r\n")
            socket.getOutputStream().write(request.toByteArray())
            socket.getInputStream().readBytes().decodeToString()
        }
    }
}
