package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.exception.GoogleDriveSignInException
import com.artemchep.keyguard.feature.auth.oauth.driveOAuthBrowser
import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens
import kotlinx.coroutines.CompletableDeferred

/** What a finished [GoogleAuthorizationPrompt] grants. */
sealed interface GoogleAuthorization

/** A single-use authorization code, with what is needed to redeem it. */
class GoogleAuthorizationCode(
    val code: String,
    val verifier: String,
    val redirectUri: String,
) : GoogleAuthorization {
    override fun toString(): String = "GoogleAuthorizationCode(redirectUri=$redirectUri)"
}

/** Tokens that the platform issued, without a refresh token. */
class GooglePlatformAuthorization(
    val tokens: GoogleOAuthTokens,
) : GoogleAuthorization {
    override fun toString(): String = "GooglePlatformAuthorization"
}

/**
 * A sign-in that needs the user. The [result] is cancelled when the user
 * closes the sign-in or declines.
 */
sealed class GoogleAuthorizationPrompt {
    abstract val result: CompletableDeferred<out GoogleAuthorization>

    fun cancel() {
        result.cancel()
    }

    fun fail(
        cause: Throwable? = null,
    ) {
        result.completeExceptionally(GoogleDriveSignInException(cause))
    }

    /** Runs the hand-off: a failure completes the prompt, a cancellation cancels it. */
    suspend fun drive(
        block: suspend () -> Unit,
    ) = driveOAuthBrowser(result, block)
}

/** Hands a sign-in over to the browser and waits for its redirect. */
class GoogleBrowserPrompt(
    val request: GoogleOAuthRequest,
    val client: GoogleOAuthClientConfig,
) : GoogleAuthorizationPrompt() {
    override val result = CompletableDeferred<GoogleAuthorizationCode>()

    fun browserUrl(
        redirectUri: String,
    ): String = request.browserUrl(client.clientId, redirectUri)

    fun complete(
        response: GoogleAuthorizationResponse,
    ) {
        when (response) {
            is GoogleAuthorizationResponse.Granted -> result.complete(response.code)
            GoogleAuthorizationResponse.Denied -> cancel()
            GoogleAuthorizationResponse.Failed -> fail()
        }
    }

    /** Maps a native browser session result: a callback, a failure, or a cancellation. */
    fun finish(
        callback: String?,
        failed: Boolean,
    ) {
        val redirectUri = (client.redirect as? GoogleOAuthRedirect.CustomScheme)?.uri
        val response = if (callback != null && redirectUri != null) {
            request.accept(callback, redirectUri)
        } else {
            null
        }
        when {
            response != null -> complete(response)
            callback != null || failed -> fail()
            else -> cancel()
        }
    }
}

/** Hands a sign-in over to the platform, such as Google Play services. */
class GooglePlatformPrompt(
    val source: GoogleTokenSource.Platform,
    /** The email of the account to preselect, if any. */
    val loginHint: String?,
    /** Shows the account chooser, also when the device has one account. */
    val selectAccount: Boolean,
) : GoogleAuthorizationPrompt() {
    override val result = CompletableDeferred<GooglePlatformAuthorization>()

    fun complete(
        tokens: GoogleOAuthTokens,
    ) {
        result.complete(GooglePlatformAuthorization(tokens))
    }
}
