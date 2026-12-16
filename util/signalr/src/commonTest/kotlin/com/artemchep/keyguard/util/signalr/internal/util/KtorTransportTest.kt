package com.artemchep.keyguard.util.signalr.internal.util

import com.artemchep.keyguard.util.signalr.HubConnectionHttpException
import com.artemchep.keyguard.util.signalr.internal.FakeWebSocketSession
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class KtorTransportTest {
    @Test
    fun `uppercase HTTP schemes are converted to websocket schemes`() = runTest {
        assertWebSocketUrl(
            url = "HTTPS://example.com/hub",
            expectedUrl = "wss://example.com/hub",
        )
        assertWebSocketUrl(
            url = "HTTP://example.com/hub",
            expectedUrl = "ws://example.com/hub",
        )
    }

    @Test
    fun `HTTP prefix without scheme delimiter is not converted`() = runTest {
        assertWebSocketUrl(
            url = "https-example.com/hub",
            expectedUrl = "https-example.com/hub",
        )
    }

    @Test
    fun `closed client cancels the websocket upgrade before its coroutine starts`() = runTest {
        val client = HttpClient(MockEngine { error("Unexpected upgrade") }) {
            install(WebSockets)
        }
        client.close()
        client.coroutineContext.job.join()

        val cancellation = assertFailsWith<CancellationException> {
            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) {
                    client.connectTransport("https://example.com/hub", emptyMap())
                }
            }
        }
        assertFalse(cancellation is TimeoutCancellationException)
    }

    @Test
    fun `websocket upgrade opens transport`() = runTest {
        val session = FakeWebSocketSession(handshakePayload = null)
        val client = HttpClient(
            MockEngine {
                HttpResponseData(
                    statusCode = HttpStatusCode.SwitchingProtocols,
                    requestTime = GMTDate(),
                    headers = headersOf(),
                    version = HttpProtocolVersion.HTTP_1_1,
                    body = session,
                    callContext = currentCoroutineContext(),
                )
            },
        ) {
            install(WebSockets)
        }

        try {
            val transport = client.connectTransport(
                url = "https://example.com/hub",
                headers = emptyMap(),
            )

            withTimeout(5.seconds) {
                transport.stop()
            }
        } finally {
            client.close()
            session.dispose()
        }
    }

    @Test
    fun `websocket upgrade failure preserves HTTP status`() = runTest {
        val client = HttpClient(
            MockEngine {
                respond(
                    content = "Unauthorized",
                    status = HttpStatusCode.Unauthorized,
                )
            },
        ) {
            expectSuccess = true
            install(WebSockets)
        }

        try {
            val exception = assertFailsWith<HubConnectionHttpException> {
                client.connectTransport(
                    url = "https://example.com/hub",
                    headers = emptyMap(),
                )
            }

            assertEquals(HttpStatusCode.Unauthorized, exception.statusCode)
        } finally {
            client.close()
        }
    }

    @Test
    fun `websocket upgrade exception is retried by the client by default`() = runTest {
        var requestCount = 0
        val client = retryingHttpClient(
            MockEngine {
                requestCount += 1
                throw IOException("Connection reset")
            },
        )

        try {
            val exception = assertFailsWith<IOException> {
                client.connectTransport(
                    url = "https://example.com/hub",
                    headers = emptyMap(),
                )
            }

            assertEquals("Connection reset", exception.message)
            assertEquals(6, requestCount)
        } finally {
            client.close()
        }
    }

    @Test
    fun `websocket upgrade exception is not retried when the request turns retries off`() = runTest {
        var requestCount = 0
        val client = retryingHttpClient(
            MockEngine {
                requestCount += 1
                throw IOException("Connection reset")
            },
        )

        try {
            val exception = assertFailsWith<IOException> {
                client.connectTransport(
                    url = "https://example.com/hub",
                    headers = emptyMap(),
                    webSocketSessionConnector = noRetryWebSocketSessionConnector(),
                )
            }

            assertEquals("Connection reset", exception.message)
            assertEquals(1, requestCount)
        } finally {
            client.close()
        }
    }

    @Test
    fun `websocket upgrade server error is not retried when the request turns retries off`() = runTest {
        var requestCount = 0
        val client = retryingHttpClient(
            MockEngine {
                requestCount += 1
                respond(
                    content = "Service Unavailable",
                    status = HttpStatusCode.ServiceUnavailable,
                )
            },
        )

        try {
            val exception = assertFailsWith<HubConnectionHttpException> {
                client.connectTransport(
                    url = "https://example.com/hub",
                    headers = emptyMap(),
                    webSocketSessionConnector = noRetryWebSocketSessionConnector(),
                )
            }

            assertEquals(HttpStatusCode.ServiceUnavailable, exception.statusCode)
            assertEquals(1, requestCount)
        } finally {
            client.close()
        }
    }

    @Test
    fun `cancelling websocket upgrade cancels request`() = runTest {
        val upgradeStarted = CompletableDeferred<Unit>()
        val upgradeCancelled = CompletableDeferred<Unit>()
        val releaseUpgrade = CompletableDeferred<Unit>()
        val client = HttpClient(
            MockEngine {
                try {
                    upgradeStarted.complete(Unit)
                    releaseUpgrade.await()
                } finally {
                    upgradeCancelled.complete(Unit)
                }
                respond(
                    content = "Upgrade released",
                    status = HttpStatusCode.ServiceUnavailable,
                )
            },
        ) {
            install(WebSockets)
        }

        try {
            val connectJob = launch {
                client.connectTransport(
                    url = "https://example.com/hub",
                    headers = emptyMap(),
                )
            }
            upgradeStarted.await()

            connectJob.cancelAndJoin()

            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) {
                    upgradeCancelled.await()
                }
            }
            assertTrue(client.coroutineContext[Job]?.isActive == true)
        } finally {
            releaseUpgrade.complete(Unit)
            client.close()
        }
    }
}

/**
 * Retries a failed request at once, as the app's shared
 * client does after a delay.
 */
private fun retryingHttpClient(
    engine: MockEngine,
) = HttpClient(engine) {
    install(WebSockets)
    install(HttpRequestRetry) {
        retryOnExceptionOrServerErrors(maxRetries = 5)
        delayMillis { 0L }
    }
}

private fun noRetryWebSocketSessionConnector() = defaultWebSocketSessionConnector {
    retry {
        noRetry()
    }
}

private suspend fun assertWebSocketUrl(
    url: String,
    expectedUrl: String,
) {
    val session = FakeWebSocketSession(handshakePayload = null)
    val client = HttpClient(
        MockEngine { error("Unexpected HTTP request.") },
    )

    try {
        var connectedUrl: String? = null
        val transport = client.connectTransport(
            url = url,
            headers = emptyMap(),
            webSocketSessionConnector = { _, actualUrl, _ ->
                connectedUrl = actualUrl
                session
            },
        )

        assertEquals(expectedUrl, connectedUrl)
        withTimeout(5.seconds) {
            transport.stop()
        }
    } finally {
        client.close()
        session.dispose()
    }
}
