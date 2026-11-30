package com.artemchep.keyguard.feature.googledrive

import com.artemchep.keyguard.common.service.googledrive.GoogleBrowserPrompt
import com.artemchep.keyguard.feature.auth.oauth.OAuthLoopbackAddress
import com.artemchep.keyguard.feature.auth.oauth.OAuthLoopbackCallbacks
import com.artemchep.keyguard.feature.auth.oauth.receiveOAuthLoopback

/**
 * Receives the redirect of a Google sign-in on `http://127.0.0.1:<port>`.
 * Google lets desktop clients use any port of the IPv4 loopback address,
 * so the system picks a free one. The attempt's owner bounds it with a
 * timeout.
 */
internal suspend fun receiveGoogleLoopback(
    prompt: GoogleBrowserPrompt,
    successText: String,
    launch: suspend (String) -> Unit,
) = receiveOAuthLoopback(
    address = OAuthLoopbackAddress(
        host = "127.0.0.1",
        ports = 0..0,
    ),
    successText = successText,
    callbacks = OAuthLoopbackCallbacks(
        isDone = { prompt.result.isCompleted },
        // An unrelated request keeps the receiver listening.
        accept = prompt.request::accept,
        finish = prompt::complete,
    ),
    launch = { redirect -> launch(prompt.browserUrl(redirect)) },
)
