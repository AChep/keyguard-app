package com.artemchep.keyguard.feature.auth.bitwarden.sso

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.browser.auth.AuthTabIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import com.artemchep.keyguard.feature.auth.oauth.callback
import com.artemchep.keyguard.feature.auth.oauth.failed
import com.artemchep.keyguard.feature.auth.oauth.launchAuthTab
import com.artemchep.keyguard.feature.auth.oauth.rememberAuthTabProvider
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun SsoBrowserEffect(prompt: SsoBrowserPrompt) {
    val authTabProvider = rememberAuthTabProvider()
    key(prompt) { SsoBrowserContent(prompt, authTabProvider) }
}

@Composable
private fun SsoBrowserContent(prompt: SsoBrowserPrompt, authTabProvider: String?) {
    val controller = LocalNavigationController.current
    val success = stringResource(Res.string.sso_browser_success)
    val launcher = rememberLauncherForActivityResult(AuthTabIntent.AuthenticateUserResultContract()) { result ->
        prompt.finish(callback = result.callback, failed = result.failed)
    }
    LaunchedEffect(prompt) {
        prompt.drive {
            if (authTabProvider != null) {
                val url = Uri.parse(prompt.request.browserUrl(SsoRequest.NATIVE_CALLBACK))
                launcher.launchAuthTab(authTabProvider, url, "bitwarden")
                prompt.result.await()
            } else {
                receiveSsoLoopback(prompt, success) { controller.queue(NavigationIntent.NavigateToBrowser(it)) }
            }
        }
    }
}
