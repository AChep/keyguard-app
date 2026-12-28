package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.exception.GoogleDriveAuthorizationRequiredException
import com.artemchep.keyguard.common.exception.GoogleDriveScopeDeniedException
import com.artemchep.keyguard.common.exception.GoogleDriveSignInException
import com.artemchep.keyguard.common.exception.GoogleDriveUnavailableException
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.test.TestCryptoGenerator
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import com.artemchep.keyguard.util.googledrive.GoogleDriveUser
import com.artemchep.keyguard.util.googledrive.GoogleOAuthClient
import com.artemchep.keyguard.util.googledrive.GoogleOAuthException
import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class GoogleDriveAuthServiceImplTest {
    private val desktopClient = GoogleOAuthClientConfig(
        clientId = "desktop-client",
        clientSecret = "desktop-secret",
        redirect = GoogleOAuthRedirect.Loopback,
    )

    private class MutableClock(var now: Instant) : Clock {
        override fun now(): Instant = now
    }

    private class FakeOAuthClient : GoogleOAuthClient {
        var exchanges = 0
        var refreshes = 0
        var scopes = setOf(GoogleDrive.SCOPE_FILE)
        var refreshToken: String? = "refresh-1"
        var refreshFailure: Exception? = null
        var refreshGate: CompletableDeferred<Unit>? = null
        var exchangeFailure: Exception? = null
        val refreshClients = mutableListOf<Pair<String, String?>>()

        override suspend fun exchangeCode(
            clientId: String,
            clientSecret: String?,
            code: String,
            codeVerifier: String,
            redirectUri: String,
        ): GoogleOAuthTokens {
            exchangeFailure?.let { throw it }
            exchanges += 1
            return GoogleOAuthTokens(
                accessToken = "access-from-code",
                expiresIn = 1.hours,
                refreshToken = refreshToken,
                scopes = scopes,
            )
        }

        override suspend fun refresh(
            clientId: String,
            clientSecret: String?,
            refreshToken: String,
        ): GoogleOAuthTokens {
            refreshFailure?.let { throw it }
            refreshes += 1
            refreshClients += clientId to clientSecret
            refreshGate?.await()
            return GoogleOAuthTokens(
                accessToken = "access-from-refresh-$refreshes",
                expiresIn = 1.hours,
                refreshToken = null,
                scopes = scopes,
            )
        }
    }

    private class FakePlatform : GoogleTokenSource.Platform {
        var issued = 0
        val requests = mutableListOf<Pair<String, String?>>()

        override suspend fun accessToken(
            email: String,
            rejectedToken: String?,
        ): GoogleOAuthTokens {
            issued += 1
            requests += email to rejectedToken
            return platformTokens("platform-$issued")
        }
    }

    private val clock = MutableClock(Instant.parse("2026-11-26T10:00:00Z"))
    private val oauth = FakeOAuthClient()
    private val identified = mutableListOf<String>()
    private var identifyFailure: Exception? = null

    private fun service(
        tokenSource: GoogleTokenSource = GoogleTokenSource.Pkce(desktopClient),
        email: String? = "user@example.com",
    ) = GoogleDriveAuthServiceImpl(
        tokenSource = tokenSource,
        oauthClient = lazyOf(oauth),
        identify = { accessToken ->
            identifyFailure?.let { throw it }
            identified += accessToken
            GoogleDriveUser(permissionId = "p1", emailAddress = email, displayName = "User")
        },
        cryptoGenerator = object : TestCryptoGenerator() {
            override fun seed(length: Int): ByteArray = ByteArray(length)

            override fun hashSha256(data: ByteArray): ByteArray = ByteArray(32)
        },
        base64Service = Base64ServiceImpl(),
        clock = clock,
    )

    private val code = GoogleAuthorizationCode(
        code = "code",
        verifier = "verifier",
        redirectUri = "http://127.0.0.1:1234",
    )

    private fun account(
        clientId: String = desktopClient.clientId,
    ) = OAuthAccount(
        providerAccountId = "p1",
        grant = OAuthGrant.RefreshToken(clientId = clientId, refreshToken = Password("refresh-1")),
    )

    @Test
    fun `an unavailable build can not sign in`() = runTest {
        val service = service(GoogleTokenSource.Unavailable)

        assertFalse(service.isAvailable)
        assertFailsWith<GoogleDriveUnavailableException> { service.newPrompt() }
        assertFailsWith<GoogleDriveUnavailableException> { service.signIn(code) }
    }

    @Test
    fun `a sign-in identifies the account and keeps its access token`() = runTest {
        val service = service()

        val account = service.signIn(code)

        assertEquals("p1", account.providerAccountId)
        assertEquals("user@example.com", account.email)
        val grant = assertIs<OAuthGrant.RefreshToken>(account.grant)
        assertEquals("desktop-client", grant.clientId)
        assertEquals("refresh-1", grant.refreshToken.value)
        assertEquals(listOf("access-from-code"), identified)
        // The token of the sign-in is reused.
        assertEquals("access-from-code", service.accessToken(account))
        assertEquals(0, oauth.refreshes)
    }

    @Test
    fun `a sign-in without access to Drive is refused`() = runTest {
        oauth.scopes = setOf("openid")

        assertFailsWith<GoogleDriveScopeDeniedException> { service().signIn(code) }
    }

    @Test
    fun `a sign-in without a refresh token fails`() = runTest {
        oauth.refreshToken = null

        assertFailsWith<GoogleDriveSignInException> { service().signIn(code) }
    }

    @Test
    fun `a failed code exchange fails the sign-in`() = runTest {
        val failures = listOf(
            GoogleOAuthException.InvalidGrant("invalid_grant", 400),
            GoogleOAuthException.Transient(statusCode = 503),
            GoogleOAuthException.Protocol(detail = "no access token"),
        )
        for (failure in failures) {
            oauth.exchangeFailure = failure

            val e = assertFailsWith<GoogleDriveSignInException> { service().signIn(code) }
            assertEquals(failure, e.cause)
        }
    }

    @Test
    fun `a failed identification fails the sign-in`() = runTest {
        identifyFailure = GoogleDriveException.Transient(GoogleDriveOperation.About, fileId = null, statusCode = 503)

        assertFailsWith<GoogleDriveSignInException> { service().signIn(code) }
        assertFailsWith<GoogleDriveSignInException> {
            service(FakePlatform()).signIn(GooglePlatformAuthorization(platformTokens("t")))
        }
    }

    @Test
    fun `an access token is refreshed when it expires`() = runTest {
        val service = service()
        val account = account()

        assertEquals("access-from-refresh-1", service.accessToken(account))
        assertEquals("access-from-refresh-1", service.accessToken(account))
        clock.now += 1.hours - 30.seconds
        assertEquals("access-from-refresh-2", service.accessToken(account))
        assertEquals<List<Pair<String, String?>>>(
            listOf("desktop-client" to "desktop-secret", "desktop-client" to "desktop-secret"),
            oauth.refreshClients,
        )
    }

    @Test
    fun `a rejected access token is refreshed`() = runTest {
        val service = service()
        val account = account()

        service.accessToken(account)
        assertEquals("access-from-refresh-2", service.accessToken(account, forceRefresh = true))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `concurrent requests refresh once`() = runTest {
        val gate = CompletableDeferred<Unit>()
        oauth.refreshGate = gate
        val service = service()
        val account = account()

        // Every request starts while the first refresh is still running.
        val requests = List(5) { async { service.accessToken(account) } }
        runCurrent()
        gate.complete(Unit)

        assertEquals(List(5) { "access-from-refresh-1" }, requests.awaitAll())
        assertEquals(1, oauth.refreshes)
    }

    @Test
    fun `a revoked grant needs a new sign-in`() = runTest {
        oauth.refreshFailure = GoogleOAuthException.InvalidGrant("invalid_grant", 400)

        assertFailsWith<GoogleDriveAuthorizationRequiredException> { service().accessToken(account()) }
    }

    @Test
    fun `a grant of another client needs a new sign-in without a request`() = runTest {
        assertFailsWith<GoogleDriveAuthorizationRequiredException> {
            service().accessToken(account(clientId = "android-client"))
        }
        assertFailsWith<GoogleDriveAuthorizationRequiredException> {
            service().accessToken(account().copy(grant = OAuthGrant.GooglePlayServices))
        }
        assertEquals(0, oauth.refreshes)
    }

    @Test
    fun `a transient failure is not a reason to sign in again`() = runTest {
        oauth.refreshFailure = GoogleOAuthException.Transient(statusCode = 503)

        assertFailsWith<GoogleOAuthException.Transient> { service().accessToken(account()) }
    }

    @Test
    fun `a browser build signs in in the browser`() = runTest {
        val prompt = service().newPrompt(loginHint = "user@example.com", selectAccount = true)

        val browser = assertIs<GoogleBrowserPrompt>(prompt)
        assertEquals("user@example.com", browser.request.loginHint)
        assertTrue(browser.request.selectAccount)
    }

    @Test
    fun `a platform build signs in with the platform`() = runTest {
        val platform = FakePlatform()
        val service = service(platform)

        val prompt = assertIs<GooglePlatformPrompt>(service.newPrompt(loginHint = "user@example.com"))
        assertEquals("user@example.com", prompt.loginHint)
        assertFalse(prompt.selectAccount)
        prompt.complete(platformTokens("platform-sign-in"))
        val account = service.signIn(prompt.result.await())

        assertEquals("p1", account.providerAccountId)
        assertEquals("user@example.com", account.email)
        assertEquals(OAuthGrant.GooglePlayServices, account.grant)
        assertEquals(listOf("platform-sign-in"), identified)
        // The token of the sign-in is reused.
        assertEquals("platform-sign-in", service.accessToken(account))
        assertEquals(0, platform.issued)
    }

    @Test
    fun `a platform sign-in without access to Drive is refused`() = runTest {
        val authorization = GooglePlatformAuthorization(platformTokens("t", scopes = setOf("openid")))

        assertFailsWith<GoogleDriveScopeDeniedException> { service(FakePlatform()).signIn(authorization) }
    }

    @Test
    fun `a platform sign-in without an email fails`() = runTest {
        val authorization = GooglePlatformAuthorization(platformTokens("t"))

        assertFailsWith<GoogleDriveSignInException> {
            service(FakePlatform(), email = null).signIn(authorization)
        }
    }

    @Test
    fun `a platform grant gets tokens for its email and hands back a rejected one`() = runTest {
        val platform = FakePlatform()
        val service = service(platform)
        val account = platformAccount()

        assertEquals("platform-1", service.accessToken(account))
        assertEquals("platform-1", service.accessToken(account))
        assertEquals("platform-2", service.accessToken(account, forceRefresh = true))
        assertEquals(
            listOf("user@example.com" to null, "user@example.com" to "platform-1"),
            platform.requests,
        )
    }

    @Test
    fun `a platform grant needs the platform and an email`() = runTest {
        val platform = FakePlatform()

        assertFailsWith<GoogleDriveAuthorizationRequiredException> {
            service(platform).accessToken(platformAccount().copy(email = null))
        }
        // A refresh token needs the browser client that it was issued to.
        assertFailsWith<GoogleDriveAuthorizationRequiredException> {
            service(platform).accessToken(account())
        }
        assertEquals(0, platform.issued)
    }

    private fun platformAccount() = OAuthAccount(
        providerAccountId = "p1",
        email = "user@example.com",
        grant = OAuthGrant.GooglePlayServices,
    )
}

private fun platformTokens(
    accessToken: String,
    scopes: Set<String> = setOf(GoogleDrive.SCOPE_FILE),
) = GoogleOAuthTokens(
    accessToken = accessToken,
    expiresIn = null,
    refreshToken = null,
    scopes = scopes,
)
