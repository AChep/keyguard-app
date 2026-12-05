package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.exception.GoogleDriveSignInException
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleOAuthRequestTest {
    private val request = GoogleOAuthRequest(
        state = "state1",
        verifier = "verifier1",
        challenge = "challenge1",
    )

    private val loopback = "http://127.0.0.1:1234"
    private val customScheme = "com.googleusercontent.apps.123:/oauth2redirect"

    @Test
    fun `the browser URL asks for the drive file scope with PKCE`() {
        val url = Url(
            GoogleOAuthRequest(
                state = "state1",
                verifier = "verifier1",
                challenge = "challenge1",
                loginHint = "user@example.com",
                selectAccount = true,
            ).browserUrl(clientId = "client1", redirectUri = loopback),
        )

        assertEquals("accounts.google.com", url.host)
        assertEquals("client1", url.parameters["client_id"])
        assertEquals(loopback, url.parameters["redirect_uri"])
        assertEquals("code", url.parameters["response_type"])
        assertEquals("https://www.googleapis.com/auth/drive.file", url.parameters["scope"])
        assertEquals("challenge1", url.parameters["code_challenge"])
        assertEquals("S256", url.parameters["code_challenge_method"])
        assertEquals("state1", url.parameters["state"])
        assertEquals("user@example.com", url.parameters["login_hint"])
        assertEquals("select_account", url.parameters["prompt"])
    }

    @Test
    fun `a loopback redirect is accepted`() {
        val callback = "$loopback?state=state1&code=c1"
        val response = assertIs<GoogleAuthorizationResponse.Granted>(request.accept(callback, loopback))
        assertEquals("c1", response.code.code)
        assertEquals("verifier1", response.code.verifier)
        assertEquals(loopback, response.code.redirectUri)
    }

    @Test
    fun `a custom scheme redirect is accepted`() {
        val callback = "$customScheme?state=state1&code=c1&scope=https://www.googleapis.com/auth/drive.file" +
            "&iss=https%3A%2F%2Faccounts.google.com"

        val response = assertIs<GoogleAuthorizationResponse.Granted>(request.accept(callback, customScheme))
        assertEquals("c1", response.code.code)
    }

    @Test
    fun `a redirect that does not belong to the attempt is ignored`() {
        listOf(
            // Another state.
            "$loopback?state=other&code=c1",
            // Another path; the loopback hands back the redirect as registered.
            "$loopback/?state=state1&code=c1",
            // Another port that starts with the same digits.
            "http://127.0.0.1:12345?state=state1&code=c1",
            // Another path of the custom scheme.
            "${customScheme}x?state=state1&code=c1",
            // A fragment.
            "$loopback?state=state1&code=c1#more",
            // Two codes or two states.
            "$loopback?state=state1&code=c1&code=c2",
            "$loopback?state=state1&state=state1&code=c1",
            // No code.
            "$loopback?state=state1",
            // Another issuer.
            "$loopback?state=state1&code=c1&iss=https%3A%2F%2Fevil.example",
        ).forEach { callback ->
            val redirect = if (callback.startsWith("http")) loopback else customScheme
            assertNull(request.accept(callback, redirect), callback)
        }
    }

    @Test
    fun `a declined consent is a denial and other errors are failures`() {
        assertEquals(
            GoogleAuthorizationResponse.Denied,
            request.accept("$loopback?state=state1&error=access_denied", loopback),
        )
        assertEquals(
            GoogleAuthorizationResponse.Failed,
            request.accept("$loopback?state=state1&error=server_error", loopback),
        )
    }

    @Test
    fun `a prompt maps native session results`() = runTest {
        val client = GoogleOAuthClientConfig(
            clientId = "client1",
            clientSecret = null,
            redirect = GoogleOAuthRedirect.CustomScheme(customScheme),
        )

        val granted = GoogleBrowserPrompt(request, client)
        granted.finish(callback = "$customScheme?state=state1&code=c1", failed = false)
        assertEquals("c1", granted.result.await().code)

        val closed = GoogleBrowserPrompt(request, client)
        closed.finish(callback = null, failed = false)
        assertFailsWith<CancellationException> { closed.result.await() }

        val declined = GoogleBrowserPrompt(request, client)
        declined.finish(callback = "$customScheme?state=state1&error=access_denied", failed = false)
        assertTrue(declined.result.isCancelled)

        val mismatched = GoogleBrowserPrompt(request, client)
        mismatched.finish(callback = "$customScheme?state=other&code=c1", failed = false)
        assertFailsWith<GoogleDriveSignInException> { mismatched.result.await() }
    }

    @Test
    fun `the code is not printed`() {
        val code = GoogleAuthorizationCode(code = "secret-code", verifier = "secret-verifier", redirectUri = loopback)
        assertFalse("secret" in code.toString())
    }
}
