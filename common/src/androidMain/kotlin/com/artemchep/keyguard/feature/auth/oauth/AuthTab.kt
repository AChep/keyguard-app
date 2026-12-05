package com.artemchep.keyguard.feature.auth.oauth

import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The browser that opens Auth Tabs, if any; other browsers need another way
 * back to the app. Resolved once per screen, not per attempt.
 */
@Composable
internal fun rememberAuthTabProvider(): String? {
    val context = LocalContext.current
    return remember(context) {
        CustomTabsClient.getPackageName(context, emptyList())
            ?.takeIf { CustomTabsClient.isAuthTabSupported(context, it) }
    }
}

/** Opens [url] in an Auth Tab of [provider]; it ends when the page redirects to [redirectScheme]. */
internal fun ActivityResultLauncher<Intent>.launchAuthTab(
    provider: String,
    url: Uri,
    redirectScheme: String,
) {
    val intent = AuthTabIntent.Builder().build()
    intent.intent.setPackage(provider)
    intent.launch(this, url, redirectScheme)
}

/** The redirect that ended the Auth Tab, if it ended with one. */
internal val AuthTabIntent.AuthResult.callback: String?
    get() = resultUri?.toString()?.takeIf { resultCode == AuthTabIntent.RESULT_OK }

/** Whether the Auth Tab failed, rather than was closed by the user. */
internal val AuthTabIntent.AuthResult.failed: Boolean
    get() = resultCode != AuthTabIntent.RESULT_CANCELED
