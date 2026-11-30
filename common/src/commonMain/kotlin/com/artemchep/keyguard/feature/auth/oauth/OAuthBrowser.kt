package com.artemchep.keyguard.feature.auth.oauth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * Runs the browser hand-off of a sign-in attempt: a failure completes the
 * [result], a cancellation cancels it.
 */
// Presentation boundary: surface browser, network, and protocol failures; cancellation is rethrown.
@Suppress("TooGenericExceptionCaught")
suspend fun driveOAuthBrowser(
    result: CompletableDeferred<*>,
    block: suspend () -> Unit,
) {
    try {
        block()
    } catch (error: CancellationException) {
        result.cancel()
        throw error
    } catch (error: Exception) {
        result.completeExceptionally(error)
    }
}
