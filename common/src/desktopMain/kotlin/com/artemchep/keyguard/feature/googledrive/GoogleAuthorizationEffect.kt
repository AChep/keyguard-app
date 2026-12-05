package com.artemchep.keyguard.feature.googledrive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorizationPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleBrowserPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthRedirect
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun GoogleAuthorizationEffect(
    prompt: GoogleAuthorizationPrompt,
) {
    val controller = LocalNavigationController.current
    val success = stringResource(Res.string.sso_browser_success)
    LaunchedEffect(prompt) {
        prompt.drive {
            // Desktop clients of Google sign in in the browser, and redirect
            // to a loopback address only.
            check(prompt is GoogleBrowserPrompt && prompt.client.redirect == GoogleOAuthRedirect.Loopback) {
                "Google sign-in on desktop needs a loopback redirect."
            }
            receiveGoogleLoopback(prompt, success) { url ->
                controller.queue(NavigationIntent.NavigateToBrowser(url))
            }
        }
    }
}
