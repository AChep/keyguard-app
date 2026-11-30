package com.artemchep.keyguard.feature.googledrive

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.auth.AuthTabIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import com.artemchep.keyguard.android.GoogleOAuthRedirectActivity
import com.artemchep.keyguard.common.exception.GoogleDriveUnavailableException
import com.artemchep.keyguard.common.service.deeplink.DeeplinkService
import com.artemchep.keyguard.common.service.googledrive.AndroidGoogleTokenSource
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorizationPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleBrowserPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthRedirect
import com.artemchep.keyguard.common.service.googledrive.GooglePlatformPrompt
import com.artemchep.keyguard.feature.auth.oauth.callback
import com.artemchep.keyguard.feature.auth.oauth.failed
import com.artemchep.keyguard.feature.auth.oauth.launchAuthTab
import com.artemchep.keyguard.feature.auth.oauth.rememberAuthTabProvider
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import org.koin.compose.koinInject

@Composable
internal actual fun GoogleAuthorizationEffect(
    prompt: GoogleAuthorizationPrompt,
) {
    key(prompt) {
        when (prompt) {
            is GoogleBrowserPrompt -> GoogleBrowserContent(prompt)
            is GooglePlatformPrompt -> GooglePlatformContent(prompt)
        }
    }
}

@Composable
private fun GoogleBrowserContent(
    prompt: GoogleBrowserPrompt,
) {
    val controller = LocalNavigationController.current
    val deeplinkService = koinInject<DeeplinkService>()
    val authTabProvider = rememberAuthTabProvider()
    val launcher = rememberLauncherForActivityResult(AuthTabIntent.AuthenticateUserResultContract()) { result ->
        prompt.finish(callback = result.callback, failed = result.failed)
    }
    LaunchedEffect(prompt) {
        prompt.drive {
            // Android clients of Google redirect to the app's custom scheme only.
            val redirectUri = (prompt.client.redirect as? GoogleOAuthRedirect.CustomScheme)?.uri
            checkNotNull(redirectUri) {
                "Google sign-in on Android needs a custom scheme redirect."
            }
            val url = prompt.browserUrl(redirectUri)
            if (authTabProvider != null) {
                launcher.launchAuthTab(authTabProvider, Uri.parse(url), redirectUri.substringBefore(':'))
                prompt.result.await()
            } else {
                // Other browsers hand the redirect to GoogleOAuthRedirectActivity.
                val key = GoogleOAuthRedirectActivity.DEEPLINK_KEY
                deeplinkService.clear(key)
                controller.queue(NavigationIntent.NavigateToBrowser(url))
                val response = deeplinkService.getFlow(key)
                    .filterNotNull()
                    // A redirect of another attempt keeps waiting.
                    .mapNotNull { prompt.request.accept(it, redirectUri) }
                    .first()
                deeplinkService.clear(key)
                prompt.complete(response)
            }
        }
    }
}

@Composable
private fun GooglePlatformContent(
    prompt: GooglePlatformPrompt,
) {
    val results = remember { Channel<ActivityResult>(Channel.CONFLATED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        results.trySend(result)
    }
    LaunchedEffect(prompt) {
        prompt.drive {
            val source = prompt.source as? AndroidGoogleTokenSource
                ?: throw GoogleDriveUnavailableException()
            val tokens = source.authorize(
                loginHint = prompt.loginHint,
                selectAccount = prompt.selectAccount,
            ) { intentSender ->
                launcher.launch(IntentSenderRequest.Builder(intentSender).build())
                results.receive()
            }
            if (tokens != null) {
                prompt.complete(tokens)
            } else {
                prompt.cancel()
            }
        }
    }
}
