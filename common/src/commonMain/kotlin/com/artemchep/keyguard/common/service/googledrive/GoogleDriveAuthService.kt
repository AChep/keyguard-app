package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.exception.GoogleDriveAuthorizationRequiredException
import com.artemchep.keyguard.common.exception.GoogleDriveScopeDeniedException
import com.artemchep.keyguard.common.exception.GoogleDriveSignInException
import com.artemchep.keyguard.common.exception.GoogleDriveUnavailableException
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveUser
import com.artemchep.keyguard.util.googledrive.GoogleOAuthClient
import com.artemchep.keyguard.util.googledrive.GoogleOAuthException
import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens
import kotlin.time.Clock

/** Signs in to Google Drive, and gets access tokens for the signed-in accounts. */
interface GoogleDriveAuthService {
    /** Whether this build can use Google Drive on this platform. */
    val isAvailable: Boolean

    /**
     * Starts a sign-in in the browser, or in the UI of the platform.
     * [loginHint] preselects an account; [selectAccount] shows the account
     * chooser.
     */
    fun newPrompt(
        loginHint: String? = null,
        selectAccount: Boolean = false,
    ): GoogleAuthorizationPrompt

    /** Redeems the result of a finished [GoogleAuthorizationPrompt]. */
    suspend fun signIn(
        authorization: GoogleAuthorization,
    ): OAuthAccount

    /**
     * Returns an access token of the [account]. With [forceRefresh], the
     * server has rejected the previous token. Fails with
     * [GoogleDriveAuthorizationRequiredException] when only the user can
     * renew the access.
     */
    suspend fun accessToken(
        account: OAuthAccount,
        forceRefresh: Boolean = false,
    ): String
}

class GoogleDriveAuthServiceImpl(
    private val tokenSource: GoogleTokenSource,
    /**
     * Built on the first sign-in or refresh: screens ask the service only
     * whether Google Drive is available.
     */
    private val oauthClient: Lazy<GoogleOAuthClient>,
    /** Identifies the user of an access token. */
    private val identify: suspend (accessToken: String) -> GoogleDriveUser,
    private val cryptoGenerator: CryptoGenerator,
    private val base64Service: Base64Service,
    clock: Clock,
) : GoogleDriveAuthService {
    private val cache = GoogleAccessTokenCache(clock)

    override val isAvailable: Boolean
        get() = tokenSource !is GoogleTokenSource.Unavailable

    override fun newPrompt(
        loginHint: String?,
        selectAccount: Boolean,
    ): GoogleAuthorizationPrompt = when (val source = tokenSource) {
        is GoogleTokenSource.Platform -> GooglePlatformPrompt(
            source = source,
            loginHint = loginHint,
            selectAccount = selectAccount,
        )

        is GoogleTokenSource.Pkce -> {
            val request = GoogleOAuthRequest.create(
                crypto = cryptoGenerator,
                base64 = base64Service,
                loginHint = loginHint,
                selectAccount = selectAccount,
            )
            GoogleBrowserPrompt(request, source.client)
        }

        GoogleTokenSource.Unavailable -> throw GoogleDriveUnavailableException()
    }

    override suspend fun signIn(
        authorization: GoogleAuthorization,
    ): OAuthAccount = when (authorization) {
        is GoogleAuthorizationCode -> signInWithCode(authorization)
        is GooglePlatformAuthorization -> signInWithPlatform(authorization)
    }

    @Suppress("ThrowsCount")
    private suspend fun signInWithCode(
        code: GoogleAuthorizationCode,
    ): OAuthAccount {
        val client = requirePkceClient()
        val tokens = try {
            oauthClient.value.exchangeCode(
                clientId = client.clientId,
                clientSecret = client.clientSecret,
                code = code.code,
                codeVerifier = code.verifier,
                redirectUri = code.redirectUri,
            )
        } catch (e: GoogleOAuthException.InvalidClient) {
            throw GoogleDriveUnavailableException(e)
        } catch (e: GoogleOAuthException) {
            // A rejected code, a network failure, or a response
            // that we do not understand.
            throw GoogleDriveSignInException(e)
        }
        requireDriveScope(tokens)
        val refreshToken = tokens.refreshToken
            ?: throw GoogleDriveSignInException()
        val grant = OAuthGrant.RefreshToken(
            clientId = client.clientId,
            refreshToken = Password(refreshToken),
        )
        cache.put(grant.cacheKey(), tokens)
        val user = identifyUser(tokens.accessToken)
        return OAuthAccount(
            providerAccountId = user.permissionId,
            email = user.emailAddress,
            displayName = user.displayName,
            grant = grant,
            scopes = tokens.scopes,
        )
    }

    private suspend fun signInWithPlatform(
        authorization: GooglePlatformAuthorization,
    ): OAuthAccount {
        val tokens = authorization.tokens
        requireDriveScope(tokens)
        val user = identifyUser(tokens.accessToken)
        // The platform issues later tokens for the account's email.
        val email = user.emailAddress
            ?: throw GoogleDriveSignInException()
        cache.put(platformCacheKey(email), tokens)
        return OAuthAccount(
            providerAccountId = user.permissionId,
            email = email,
            displayName = user.displayName,
            grant = OAuthGrant.GooglePlayServices,
            scopes = tokens.scopes,
        )
    }

    private suspend fun identifyUser(
        accessToken: String,
    ): GoogleDriveUser = try {
        identify(accessToken)
    } catch (e: GoogleDriveException) {
        throw GoogleDriveSignInException(e)
    }

    /** With granular consent, a user may sign in without allowing access. */
    private fun requireDriveScope(
        tokens: GoogleOAuthTokens,
    ) {
        if (GoogleDrive.SCOPE_FILE !in tokens.scopes) {
            throw GoogleDriveScopeDeniedException()
        }
    }

    override suspend fun accessToken(
        account: OAuthAccount,
        forceRefresh: Boolean,
    ): String = when (val grant = account.grant) {
        is OAuthGrant.RefreshToken -> refreshTokenAccessToken(grant, forceRefresh)
        OAuthGrant.GooglePlayServices -> platformAccessToken(account, forceRefresh)
    }

    private suspend fun platformAccessToken(
        account: OAuthAccount,
        forceRefresh: Boolean,
    ): String {
        // Only the platform that keeps the grant can renew it, so a grant
        // made on another platform needs a new sign-in.
        val platform = tokenSource as? GoogleTokenSource.Platform
            ?: throw GoogleDriveAuthorizationRequiredException()
        val email = account.email
            ?: throw GoogleDriveAuthorizationRequiredException()
        return cache.get(platformCacheKey(email), forceRefresh) { rejectedToken ->
            platform.accessToken(email, rejectedToken)
        }
    }

    @Suppress("ThrowsCount")
    private suspend fun refreshTokenAccessToken(
        grant: OAuthGrant.RefreshToken,
        forceRefresh: Boolean,
    ): String {
        // Only the client that a refresh token was issued to can redeem it,
        // so a grant made on another platform needs a new sign-in.
        val client = pkceClientOrNull()
            ?.takeIf { it.clientId == grant.clientId }
            ?: throw GoogleDriveAuthorizationRequiredException()
        return cache.get(grant.cacheKey(), forceRefresh) {
            try {
                oauthClient.value.refresh(
                    clientId = client.clientId,
                    clientSecret = client.clientSecret,
                    refreshToken = grant.refreshToken.value,
                )
            } catch (e: GoogleOAuthException.InvalidGrant) {
                throw GoogleDriveAuthorizationRequiredException(e)
            } catch (e: GoogleOAuthException.InvalidClient) {
                throw GoogleDriveUnavailableException(e)
            }
        }
    }

    private fun pkceClientOrNull(): GoogleOAuthClientConfig? =
        (tokenSource as? GoogleTokenSource.Pkce)?.client

    private fun requirePkceClient(): GoogleOAuthClientConfig =
        pkceClientOrNull() ?: throw GoogleDriveUnavailableException()
}

private fun OAuthGrant.RefreshToken.cacheKey(): String = "$clientId\n${refreshToken.value}"

private fun platformCacheKey(email: String): String = "platform\n$email"
