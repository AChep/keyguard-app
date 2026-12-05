package com.artemchep.keyguard.util.googledrive

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import io.ktor.http.parseQueryString
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class KtorGoogleOAuthClientTest {
    private suspend fun <T> withClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        block: suspend (KtorGoogleOAuthClient) -> T,
    ): T {
        val http = HttpClient(MockEngine(handler)) {
            followRedirects = false
        }
        return try {
            block(KtorGoogleOAuthClient(http))
        } finally {
            http.close()
        }
    }

    private fun MockRequestHandleScope.json(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = respond(
        content = body,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )

    private suspend fun HttpRequestData.form(): Parameters =
        parseQueryString(body.toByteArray().decodeToString())

    @Test
    fun `a desktop code exchange sends the client secret`() = runTest {
        lateinit var form: Parameters
        val tokens = withClient(
            handler = { request ->
                assertEquals(HttpMethod.Post, request.method)
                assertEquals("/token", request.url.encodedPath)
                form = request.form()
                json(
                    """{"access_token":"at","expires_in":3599,"refresh_token":"rt",
                        |"scope":"https://www.googleapis.com/auth/drive.file","token_type":"Bearer"}
                    """.trimMargin(),
                )
            },
        ) { client ->
            client.exchangeCode(
                clientId = "client",
                clientSecret = "secret",
                code = "code",
                codeVerifier = "verifier",
                redirectUri = "http://127.0.0.1:1234",
            )
        }

        assertEquals("authorization_code", form["grant_type"])
        assertEquals("code", form["code"])
        assertEquals("verifier", form["code_verifier"])
        assertEquals("http://127.0.0.1:1234", form["redirect_uri"])
        assertEquals("secret", form["client_secret"])
        assertEquals("at", tokens.accessToken)
        assertEquals("rt", tokens.refreshToken)
        assertEquals(3599.seconds, tokens.expiresIn)
        assertEquals(setOf(GoogleDrive.SCOPE_FILE), tokens.scopes)
        assertFalse("rt" in tokens.toString().replace("refreshToken", ""))
    }

    @Test
    fun `a mobile refresh sends no client secret`() = runTest {
        lateinit var form: Parameters
        val tokens = withClient(
            handler = { request ->
                form = request.form()
                json("""{"access_token":"at","expires_in":3599,"token_type":"Bearer"}""")
            },
        ) { client ->
            client.refresh(clientId = "client", clientSecret = null, refreshToken = "rt")
        }

        assertEquals("refresh_token", form["grant_type"])
        assertEquals("rt", form["refresh_token"])
        assertNull(form["client_secret"])
        assertNull(tokens.refreshToken)
    }

    @Test
    fun `a revoked refresh token is an invalid grant`() = runTest {
        withClient(
            handler = {
                json(
                    """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""",
                    status = HttpStatusCode.BadRequest,
                )
            },
        ) { client ->
            assertFailsWith<GoogleOAuthException.InvalidGrant> {
                client.refresh(clientId = "client", clientSecret = null, refreshToken = "rt")
            }
        }
    }

    @Test
    fun `an unknown client is an invalid client`() = runTest {
        withClient(
            handler = { json("""{"error":"invalid_client"}""", status = HttpStatusCode.Unauthorized) },
        ) { client ->
            assertFailsWith<GoogleOAuthException.InvalidClient> {
                client.refresh(clientId = "client", clientSecret = null, refreshToken = "rt")
            }
        }
    }

    @Test
    fun `a server error is transient`() = runTest {
        withClient(
            handler = { json("""{"error":"internal_failure"}""", status = HttpStatusCode.ServiceUnavailable) },
        ) { client ->
            val e = assertFailsWith<GoogleOAuthException.Transient> {
                client.refresh(clientId = "client", clientSecret = null, refreshToken = "rt")
            }
            assertEquals(true, e.retryable)
        }
    }

    @Test
    fun `a response without an access token is rejected`() = runTest {
        withClient(
            handler = { json("""{"expires_in":3599}""") },
        ) { client ->
            assertFailsWith<GoogleOAuthException.Protocol> {
                client.refresh(clientId = "client", clientSecret = null, refreshToken = "rt")
            }
        }
    }
}
