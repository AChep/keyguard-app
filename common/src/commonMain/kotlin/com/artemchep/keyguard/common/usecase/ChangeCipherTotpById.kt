package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

/**
 * Sets the one-time password of logins, keyed by the cipher id. A login
 * is set only if it still holds the [Request.expectedTotp], so a value
 * that changed in the meantime is never overwritten. Returns the ids of
 * the logins that now hold their requested value.
 */
interface ChangeCipherTotpById : (
    Map<String, ChangeCipherTotpById.Request>,
) -> IO<Set<String>> {
    data class Request(
        /**
         * The one-time password the login must hold, or `null` for none.
         */
        val expectedTotp: String?,
        val totp: String,
    )
}
