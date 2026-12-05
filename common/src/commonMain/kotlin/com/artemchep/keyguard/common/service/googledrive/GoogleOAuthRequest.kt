package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.feature.auth.oauth.OAuthPkce
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleOAuth
import io.ktor.http.Parameters
import io.ktor.http.formUrlEncode
import io.ktor.http.parseQueryString

/**
 * A browser sign-in attempt with PKCE. It is deliberately not serializable
 * and never prints its secrets.
 */
class GoogleOAuthRequest(
    val state: String,
    val verifier: String,
    val challenge: String,
    /** The email of the account to preselect, if any. */
    val loginHint: String? = null,
    /** Shows the account chooser, also when the browser has one account. */
    val selectAccount: Boolean = false,
) {
    fun browserUrl(
        clientId: String,
        redirectUri: String,
    ): String {
        val query = Parameters.build {
            append("client_id", clientId)
            append("redirect_uri", redirectUri)
            append("response_type", "code")
            append("scope", GoogleDrive.SCOPE_FILE)
            append("code_challenge", challenge)
            append("code_challenge_method", "S256")
            append("state", state)
            loginHint?.let { append("login_hint", it) }
            if (selectAccount) {
                append("prompt", "select_account")
            }
        }.formUrlEncode()
        return GoogleOAuth.AUTHORIZATION_URL + "?" + query
    }

    /**
     * Reads a redirect of the browser to [redirectUri]. Returns null when the
     * [callback] does not belong to this attempt, such as an unrelated local
     * request.
     */
    fun accept(
        callback: String,
        redirectUri: String,
    ): GoogleAuthorizationResponse? {
        val parameters = callbackQueryOrNull(callback, redirectUri)
            ?.let(::parseQueryString)
            ?.takeIf(::belongsToAttempt)
            ?: return null
        val errors = parameters.getAll("error")
        return when {
            errors != null -> if (errors.singleOrNull() == ERROR_ACCESS_DENIED) {
                GoogleAuthorizationResponse.Denied
            } else {
                GoogleAuthorizationResponse.Failed
            }

            else -> parameters.getAll("code")
                ?.singleOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { code ->
                    GoogleAuthorizationResponse.Granted(
                        GoogleAuthorizationCode(
                            code = code,
                            verifier = verifier,
                            redirectUri = redirectUri,
                        ),
                    )
                }
        }
    }

    private fun belongsToAttempt(
        parameters: Parameters,
    ): Boolean {
        val stateMatches = parameters.getAll("state")?.singleOrNull() == state
        // RFC 9207: a response that names an issuer must name Google.
        val issuers = parameters.getAll("iss")
        val issuerMatches = issuers == null || issuers.singleOrNull() == GOOGLE_ISSUER
        return stateMatches && issuerMatches
    }

    companion object {
        private const val GOOGLE_ISSUER = "https://accounts.google.com"
        private const val ERROR_ACCESS_DENIED = "access_denied"

        fun create(
            crypto: CryptoGenerator,
            base64: Base64Service,
            loginHint: String?,
            selectAccount: Boolean,
        ): GoogleOAuthRequest {
            val pkce = OAuthPkce.create(crypto, base64)
            return GoogleOAuthRequest(
                state = pkce.state,
                verifier = pkce.verifier,
                challenge = pkce.challenge,
                loginHint = loginHint,
                selectAccount = selectAccount,
            )
        }
    }
}

/**
 * Returns the query of a [callback] to [redirectUri], or null for a
 * callback to another address. The match is an exact prefix: a URI with a
 * custom scheme has no host, so it can not be compared as a URL.
 */
private fun callbackQueryOrNull(
    callback: String,
    redirectUri: String,
): String? {
    val prefix = "$redirectUri?"
    return callback
        .takeIf { it.startsWith(prefix) && '#' !in it }
        ?.removePrefix(prefix)
}

/** A redirect of the browser that ends a sign-in attempt. */
sealed interface GoogleAuthorizationResponse {
    class Granted(
        val code: GoogleAuthorizationCode,
    ) : GoogleAuthorizationResponse

    /** The user declined to allow access. */
    data object Denied : GoogleAuthorizationResponse

    /** Google reported an error. */
    data object Failed : GoogleAuthorizationResponse
}
