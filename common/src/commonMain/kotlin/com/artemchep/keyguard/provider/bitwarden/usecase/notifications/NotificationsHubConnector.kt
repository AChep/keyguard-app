package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken

/**
 * Opens one connection to the notifications hub of an account.
 */
internal fun interface NotificationsHubConnector {
    /**
     * Connects to the hub with the access token of the [user] and suspends
     * while the connection is open. Returns when the connection closes cleanly,
     * throws when it fails. The callbacks run on the calling coroutine.
     */
    suspend fun connect(
        user: BitwardenToken,
        onConnected: () -> Unit,
        onMessage: (Any) -> Unit,
    )
}
