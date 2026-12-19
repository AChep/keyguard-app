package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.util.canRetry
import com.artemchep.keyguard.common.util.getHttpCode
import com.artemchep.keyguard.common.util.isHttpStatusCode
import com.artemchep.keyguard.provider.bitwarden.api.NotificationsHubClosedException
import io.ktor.http.HttpStatusCode

/**
 * Why a notifications hub connection attempt failed, or why a
 * connected session ended.
 */
internal sealed interface NotificationsHubFailure {
    /**
     * The [getHttpCode] of the cause, or one of the
     * [com.artemchep.keyguard.core.store.bitwarden.BitwardenService.Error]
     * codes.
     */
    val code: Int

    /** The exception behind the failure, if any. */
    val cause: Throwable?

    /**
     * A failure that is likely to go away on its own: no network,
     * a timeout, a server error, an unknown error and so on.
     */
    data class Transient(
        override val code: Int,
        override val cause: Throwable?,
    ) : NotificationsHubFailure

    /**
     * The server answered 401. A token refresh might fix it, unless
     * the refresh itself failed this way.
     */
    data object Unauthorized : NotificationsHubFailure {
        override val code: Int = HttpStatusCode.Unauthorized.value
        override val cause: Throwable? = null
    }

    /**
     * The server answered, but not with a hub connection: a client error
     * status, a web page, or a Close message that forbids reconnecting.
     * Retrying soon is unlikely to help.
     */
    data class Rejected(
        override val code: Int,
        override val cause: Throwable?,
    ) : NotificationsHubFailure
}

/**
 * Classifies a failure of connecting to, or of a session with, the
 * notifications hub, or of refreshing the access token before connecting.
 * Catch the failure with
 * [com.artemchep.keyguard.common.io.runCatchingUnlessCancelled], so the
 * cancellation of the caller is never classified.
 */
internal fun classifyNotificationsHubFailure(
    e: Throwable,
): NotificationsHubFailure {
    val code = e.getHttpCode()
    val rejected = when {
        e is NotificationsHubClosedException -> !e.allowReconnect
        code == HttpStatusCode.Unauthorized.value -> return NotificationsHubFailure.Unauthorized
        // Any other answer that is not a successful upgrade, for
        // example a client error or a 200 with a login page.
        else -> code.isHttpStatusCode() && !code.canRetry()
    }
    return if (rejected) {
        NotificationsHubFailure.Rejected(
            code = code,
            cause = e,
        )
    } else {
        NotificationsHubFailure.Transient(
            code = code,
            cause = e,
        )
    }
}
