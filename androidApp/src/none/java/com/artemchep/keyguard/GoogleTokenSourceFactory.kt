package com.artemchep.keyguard

import android.content.Context
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthClientConfig
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthRedirect
import com.artemchep.keyguard.common.service.googledrive.GoogleTokenSource

/**
 * Signs in to Google Drive in the browser. Google redirects an Android
 * client to the package name as a custom scheme.
 */
internal fun createGoogleTokenSource(
    context: Context,
): GoogleTokenSource {
    val clientId = BuildConfig.GOOGLE_DRIVE_CLIENT_ID
        .takeIf { it.isNotBlank() }
        ?: return GoogleTokenSource.Unavailable
    val client = GoogleOAuthClientConfig(
        clientId = clientId,
        clientSecret = null,
        redirect = GoogleOAuthRedirect.CustomScheme("${context.packageName}:/oauth2redirect"),
    )
    return GoogleTokenSource.Pkce(client)
}
