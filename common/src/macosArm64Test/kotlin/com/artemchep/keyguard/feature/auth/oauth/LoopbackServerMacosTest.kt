@file:OptIn(ExperimentalForeignApi::class)

package com.artemchep.keyguard.feature.auth.oauth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.connect
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.socket
import platform.posix.close as closeDescriptor

class LoopbackServerMacosTest {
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
            val server = async(Dispatchers.IO) {
                serveLoopback(
                    isDone = { result.isCompleted },
                    handler = handler,
                    finish = { result.complete(it) },
                    launch = { origin.complete(it) },
                )
            }
            val url = origin.await()
            assertTrue(url.startsWith("http://127.0.0.1:"), url)
            val port = url.substringAfterLast(':').toInt()

            assertTrue(send(port, "/other").startsWith("HTTP/1.1 404"))
            assertTrue(send(port, "/done", host = "localhost:$port").startsWith("HTTP/1.1 404"))
            // Leaves before sending a whole header; the attempt goes on.
            send(port, "/done", host = "127.0.0.1:$port", complete = false)
            val response = send(port, "/done")
            assertTrue(response.startsWith("HTTP/1.1 200"), response)
            assertTrue(response.endsWith("\r\n\r\nbye"), response)
            assertEquals("ok", result.await())
            server.await()
        }
    }

    private suspend fun send(
        port: Int,
        path: String,
        host: String = "127.0.0.1:$port",
        complete: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        check(fd >= 0)
        try {
            noSigpipe(fd)
            // A sockaddr_in: its length, the family, the port and 127.0.0.1, in network order.
            val address = ByteArray(16).also {
                it[0] = 16
                it[1] = AF_INET.toByte()
                it[2] = (port shr 8).toByte()
                it[3] = port.toByte()
                it[4] = 127
                it[7] = 1
            }
            val connected = address.usePinned {
                connect(fd, it.addressOf(0).reinterpret<sockaddr>(), address.size.convert())
            }
            check(connected == 0) { "Could not connect" }
            val request = "GET $path HTTP/1.1\r\nHost: $host" + if (complete) "\r\n\r\n" else ""
            val bytes = request.encodeToByteArray()
            bytes.usePinned { send(fd, it.addressOf(0), bytes.size.convert(), 0) }
            if (!complete) return@withContext ""
            readAll(fd)
        } finally {
            closeDescriptor(fd)
        }
    }

    private fun readAll(fd: Int): String {
        val buffer = ByteArray(4096)
        val out = StringBuilder()
        while (true) {
            val count = buffer.usePinned { recv(fd, it.addressOf(0), buffer.size.convert(), 0) }
            if (count <= 0L) break
            out.append(buffer.decodeToString(0, count.toInt()))
        }
        return out.toString()
    }

    private fun noSigpipe(fd: Int) = memScoped {
        val enabled = alloc<IntVar> { value = 1 }
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, enabled.ptr, sizeOf<IntVar>().convert())
    }
}
