package com.artemchep.keyguard.common.service.authrequest

import com.artemchep.keyguard.common.model.AccountId
import kotlinx.coroutines.flow.Flow

/**
 * The single entry point of the news about the access requests of
 * the accounts, whichever channel brings them: the notifications
 * hub, a push message or an answer given on this device.
 */
interface AuthRequestEvents {
    /** Emits an account each time its pending requests change. */
    val changes: Flow<AccountId>

    /** Another device asks to log in with the account. */
    suspend fun onAuthRequest(
        accountId: AccountId,
        requestId: String,
    )

    /**
     * A device answered the request. The servers report only the
     * approvals made on other devices: a denial deletes the request
     * silently.
     */
    suspend fun onAuthResponse(
        accountId: AccountId,
        requestId: String,
    )
}
