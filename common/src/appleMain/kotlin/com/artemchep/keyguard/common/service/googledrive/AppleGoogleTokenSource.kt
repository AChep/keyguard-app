package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.build.BuildKonfig

/**
 * The iOS OAuth client of this build, if it has one. The iOS and macOS apps
 * share it. Google redirects an iOS client to its own ID, reversed, as a
 * custom scheme, which `ASWebAuthenticationSession` receives.
 */
fun appleGoogleTokenSource(): GoogleTokenSource {
    val clientId = BuildKonfig.googleDriveAppleClientId
    val scheme = appleGoogleRedirectScheme()
        ?: return GoogleTokenSource.Unavailable
    return GoogleTokenSource.Pkce(
        client = GoogleOAuthClientConfig(
            clientId = clientId,
            clientSecret = null,
            redirect = GoogleOAuthRedirect.CustomScheme("$scheme:/oauth2redirect"),
        ),
    )
}

/**
 * The custom scheme of the iOS OAuth client of this build: its ID, reversed.
 * `ASWebAuthenticationSession` ends when a page redirects to it, as the
 * Google Drive file picker page does too.
 */
fun appleGoogleRedirectScheme(): String? = BuildKonfig.googleDriveAppleClientId
    .takeIf { it.isNotBlank() }
    ?.let { clientId -> "com.googleusercontent.apps." + clientId.removeSuffix(".apps.googleusercontent.com") }
