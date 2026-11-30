package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.build.BuildKonfig

/** The desktop OAuth client of this build, if it has one. */
internal fun desktopGoogleTokenSource(): GoogleTokenSource {
    val clientId = BuildKonfig.googleDriveDesktopClientId
    if (clientId.isBlank()) {
        return GoogleTokenSource.Unavailable
    }
    return GoogleTokenSource.Pkce(
        client = GoogleOAuthClientConfig(
            clientId = clientId,
            clientSecret = BuildKonfig.googleDriveDesktopClientSecret.takeIf { it.isNotBlank() },
            redirect = GoogleOAuthRedirect.Loopback,
        ),
    )
}
