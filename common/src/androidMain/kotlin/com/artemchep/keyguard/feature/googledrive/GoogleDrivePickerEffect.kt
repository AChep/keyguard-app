package com.artemchep.keyguard.feature.googledrive

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.browser.auth.AuthTabIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.artemchep.keyguard.feature.auth.oauth.callback
import com.artemchep.keyguard.feature.auth.oauth.launchAuthTab
import com.artemchep.keyguard.feature.auth.oauth.rememberAuthTabProvider
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent

@Composable
internal actual fun GoogleDrivePickerEffect(
    picker: GoogleDriveSettingsState.Picker,
) {
    val context = LocalContext.current
    val controller = LocalNavigationController.current
    val authTabProvider = rememberAuthTabProvider()
    val launcher = rememberLauncherForActivityResult(AuthTabIntent.AuthenticateUserResultContract()) { result ->
        // The page reports a pick to the app directly, then redirects to the
        // app's scheme; a tab that closes without that cancels the pick.
        if (result.callback == null) {
            picker.onCancel()
        }
    }
    // The address is unique to each pick, so it opens once.
    LaunchedEffect(picker.url) {
        if (authTabProvider != null) {
            val scheme = context.packageName
            val url = Uri.parse(picker.url)
                .buildUpon()
                .appendQueryParameter("close", "$scheme:/oauth2redirect")
                .build()
            launcher.launchAuthTab(authTabProvider, url, scheme)
        } else {
            // Other browsers stay open after the pick; the page says so.
            controller.queue(NavigationIntent.NavigateToBrowser(picker.url))
        }
    }
}
