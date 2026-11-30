package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.exception.GoogleDriveAuthorizationRequiredException
import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens

/** How this build of the app gets Google access tokens. */
sealed interface GoogleTokenSource {
    /** This build has no Google OAuth client for the platform. */
    data object Unavailable : GoogleTokenSource

    /** Sign-in in the browser with PKCE, which grants a refresh token. */
    data class Pkce(
        val client: GoogleOAuthClientConfig,
    ) : GoogleTokenSource

    /**
     * The platform keeps the grant and issues the access tokens, such as
     * Google Play services on Android.
     */
    interface Platform : GoogleTokenSource {
        /**
         * Returns an access token of the account with [email] without
         * asking the user. The server has rejected the [rejectedToken], so
         * it must not be returned again. Fails with
         * [GoogleDriveAuthorizationRequiredException] when only the user
         * can allow the access again.
         */
        suspend fun accessToken(
            email: String,
            rejectedToken: String?,
        ): GoogleOAuthTokens
    }
}

/** A Google OAuth client that is registered for this platform. */
class GoogleOAuthClientConfig(
    val clientId: String,
    /** Only desktop clients have one; Google does not treat it as confidential. */
    val clientSecret: String?,
    val redirect: GoogleOAuthRedirect,
) {
    init {
        require(clientId.isNotBlank()) {
            "Google OAuth client ID must not be blank."
        }
    }

    override fun toString(): String = "GoogleOAuthClientConfig(clientId=$clientId, redirect=$redirect)"
}

sealed interface GoogleOAuthRedirect {
    /** `http://127.0.0.1:<port>`, received by a local server. Desktop clients only. */
    data object Loopback : GoogleOAuthRedirect

    /** A URI with a custom scheme, which the platform hands back to the app. */
    data class CustomScheme(
        val uri: String,
    ) : GoogleOAuthRedirect {
        init {
            require(':' in uri && '?' !in uri && '#' !in uri) {
                "Google OAuth redirect must be a URI without a query or a fragment."
            }
        }
    }
}
