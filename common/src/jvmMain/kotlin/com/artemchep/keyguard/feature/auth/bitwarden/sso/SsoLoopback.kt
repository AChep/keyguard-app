package com.artemchep.keyguard.feature.auth.bitwarden.sso

import com.artemchep.keyguard.feature.auth.oauth.LOOPBACK_READ_TIMEOUT_MS
import com.artemchep.keyguard.feature.auth.oauth.OAuthLoopbackAddress
import com.artemchep.keyguard.feature.auth.oauth.OAuthLoopbackCallbacks
import com.artemchep.keyguard.feature.auth.oauth.OAuthLoopbackPortsException
import com.artemchep.keyguard.feature.auth.oauth.receiveOAuthLoopback
import kotlinx.coroutines.completeWith

private const val FIRST_CALLBACK_PORT = 8065
private const val LAST_CALLBACK_PORT = 8070

/**
 * Receives the SSO callback on the server's registered desktop redirects,
 * `http://localhost:8065` to `http://localhost:8070`.
 * The attempt's owner bounds it with a timeout.
 */
internal suspend fun receiveSsoLoopback(
    prompt: SsoBrowserPrompt,
    successText: String,
    readTimeoutMs: Int = LOOPBACK_READ_TIMEOUT_MS,
    launch: suspend (String) -> Unit,
) {
    val address = OAuthLoopbackAddress(
        host = "localhost",
        ports = FIRST_CALLBACK_PORT..LAST_CALLBACK_PORT,
    )
    val callbacks = OAuthLoopbackCallbacks(
        isDone = { prompt.result.isCompleted },
        accept = { callback, redirect ->
            runCatching { prompt.request.accept(callback, redirect) }
                // A denial with the correct state is also a terminal callback. Unrelated requests keep listening.
                .takeIf {
                    it.isSuccess || (it.exceptionOrNull() as? SsoException)?.failure == SsoFailure.AUTHENTICATION
                }
        },
        finish = { result -> prompt.result.completeWith(result) },
    )
    try {
        receiveOAuthLoopback(
            address = address,
            successText = successText,
            callbacks = callbacks,
            readTimeoutMs = readTimeoutMs,
            launch = { redirect -> launch(prompt.request.browserUrl(redirect)) },
        )
    } catch (_: OAuthLoopbackPortsException) {
        throw SsoException(SsoFailure.PORTS)
    }
}
