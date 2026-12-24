package com.artemchep.keyguard.integration.s3

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class S3HttpFixtureTest {
    @Test
    fun `failed writes followed by read timeouts do not acknowledge disconnect`() {
        val writeFailure = IOException("Write failed")
        val readTimeout = SocketTimeoutException("Read timed out")
        val socket = object : Socket() {
            override fun getOutputStream() = object : OutputStream() {
                override fun write(value: Int): Unit = throw writeFailure
            }

            override fun getInputStream() = object : InputStream() {
                override fun read(): Int = throw readTimeout
            }
        }

        val error = assertFailsWith<SocketTimeoutException> { socket.writeUntilDisconnected() }

        assertSame(readTimeout, error)
        assertTrue(writeFailure in error.suppressedExceptions)
    }

    @Test
    fun `EOF is observed while the response writer is blocked`() {
        val writing = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val writerTimedOut = AtomicBoolean()
        val socket = object : Socket() {
            override fun getOutputStream() = object : OutputStream() {
                override fun write(value: Int) {
                    writing.countDown()
                    writerTimedOut.set(!closed.await(5, TimeUnit.SECONDS))
                    throw IOException("Writer released")
                }
            }

            override fun getInputStream() = object : InputStream() {
                override fun read(): Int {
                    assertTrue(writing.await(5, TimeUnit.SECONDS), "Writer did not start")
                    return -1
                }
            }

            override fun close() {
                closed.countDown()
            }
        }

        socket.writeUntilDisconnected()

        assertFalse(writerTimedOut.get(), "Writer blocked the EOF observer")
        assertEquals(0L, closed.count, "Writer was not released after EOF")
    }

    @Test
    fun `worker failures interrupt completion waits`() = runTest {
        withContext(Dispatchers.IO) {
            withTimeout(5.seconds) {
                val failure = IOException("Fixture handler failed")
                val server = S3HttpFixture { _, _ -> throw failure }
                try {
                    val endpoint = URI(server.endpoint)
                    Socket(endpoint.host, endpoint.port).use { socket ->
                        val request = listOf("GET / HTTP/1.1", "Host: localhost")
                            .joinToString("\r\n", postfix = "\r\n\r\n")
                        socket.getOutputStream().write(request.encodeToByteArray())
                        socket.getOutputStream().flush()

                        val error = assertFailsWith<AssertionError> {
                            server.awaitCompletion(CompletableDeferred())
                        }
                        // Coroutine stacktrace recovery can insert a copy of the assertion error.
                        assertSame(failure, generateSequence<Throwable>(error) { it.cause }.last())
                    }
                } finally {
                    val error = assertFailsWith<AssertionError> { server.close() }
                    assertSame(failure, error.cause)
                }
            }
        }
    }
}
