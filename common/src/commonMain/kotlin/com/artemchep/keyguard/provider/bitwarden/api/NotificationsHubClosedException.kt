package com.artemchep.keyguard.provider.bitwarden.api

/**
 * The notifications hub sent a SignalR Close message.
 *
 * @param error the error the server attached to the Close message, if any
 * @property allowReconnect whether the server allows the client to reconnect
 */
internal class NotificationsHubClosedException(
    error: String?,
    val allowReconnect: Boolean,
) : RuntimeException(error ?: "Server closed")
