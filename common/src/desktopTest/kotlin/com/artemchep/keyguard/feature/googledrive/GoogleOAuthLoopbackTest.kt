package com.artemchep.keyguard.feature.googledrive

import com.artemchep.keyguard.common.exception.GoogleDriveSignInException
import com.artemchep.keyguard.common.service.googledrive.GoogleBrowserPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthClientConfig
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthRedirect
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthRequest
import io.ktor.http.Url
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class GoogleOAuthLoopbackTest {
    @BeforeTest
    fun setup() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @AfterTest
    fun teardown() {
        Dispatchers.resetMain()
    }

    private fun prompt() = GoogleBrowserPrompt(
        request = GoogleOAuthRequest(state = "state1", verifier = "verifier1", challenge = "challenge1"),
        client = GoogleOAuthClientConfig(
            clientId = "client1",
            clientSecret = "secret1",
            redirect = GoogleOAuthRedirect.Loopback,
        ),
    )

    /** Starts the receiver; returns it and the redirect URI that it hands to the browser. */
    private suspend fun CoroutineScope.startReceiver(
        prompt: GoogleBrowserPrompt,
    ): Pair<Deferred<Unit>, Url> {
        val redirect = CompletableDeferred<Url>()
        val receiver = async {
            receiveGoogleLoopback(prompt, "Complete") { browserUrl ->
                redirect.complete(Url(Url(browserUrl).parameters["redirect_uri"]!!))
            }
        }
        return receiver to redirect.await()
    }

    @Test
    fun theRedirectUsesTheIpv4LoopbackAddressOnAFreePort() = runBlocking<Unit> {
        withTimeout(10_000) {
            val (receiver, url) = startReceiver(prompt())
            assertEquals("http", url.protocol.name)
            assertEquals("127.0.0.1", url.host)
            assertTrue(url.port > 0)
            receiver.cancelAndJoin()
            assertPortReleased(url.port)
        }
    }

    @Test
    fun ignoresAnUnrelatedRequestThenAcceptsTheCallback() = runBlocking<Unit> {
        withTimeout(10_000) {
            val prompt = prompt()
            val (receiver, url) = startReceiver(prompt)
            assertTrue(send(url, "state=other&code=c1").startsWith("HTTP/1.1 400"))
            // The Host header must name the redirect host.
            assertTrue(send(url, "state=state1&code=c1", host = "localhost").startsWith("HTTP/1.1 400"))
            assertFalse(prompt.result.isCompleted)

            val response = send(url, "state=state1&code=c1&scope=https://www.googleapis.com/auth/drive.file")
            assertTrue(response.startsWith("HTTP/1.1 200"))
            assertTrue(response.endsWith("Complete"))
            val code = prompt.result.await()
            assertEquals("c1", code.code)
            assertEquals(url.toString().removeSuffix("/"), code.redirectUri)
            receiver.await()
            assertPortReleased(url.port)
        }
    }

    @Test
    fun aDeclinedConsentCancelsThePrompt() = runBlocking<Unit> {
        withTimeout(10_000) {
            val prompt = prompt()
            val (receiver, url) = startReceiver(prompt)
            assertTrue(send(url, "state=state1&error=access_denied").startsWith("HTTP/1.1 200"))
            receiver.await()
            assertTrue(prompt.result.isCancelled)
        }
    }

    @Test
    fun aGoogleErrorFailsThePrompt() = runBlocking<Unit> {
        withTimeout(10_000) {
            val prompt = prompt()
            val (receiver, url) = startReceiver(prompt)
            assertTrue(send(url, "state=state1&error=server_error").startsWith("HTTP/1.1 200"))
            receiver.await()
            assertFailsWith<GoogleDriveSignInException> { prompt.result.await() }
        }
    }

    private suspend fun send(
        url: Url,
        query: String,
        host: String = "127.0.0.1",
    ): String = withContext(Dispatchers.IO) {
        Socket("127.0.0.1", url.port).use { socket ->
            socket.soTimeout = 3000
            socket.getOutputStream().write(
                listOf(
                    "GET /?$query HTTP/1.1",
                    "Host: $host:${url.port}",
                ).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray(),
            )
            socket.getInputStream().bufferedReader().readText()
        }
    }
}

private fun assertPortReleased(port: Int) {
    ServerSocket().use { socket ->
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
    }
}
