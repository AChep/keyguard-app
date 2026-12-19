package com.artemchep.keyguard.apple.authrequest

import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.model.invokeAction

/**
 * One presentation of the access request screens: the pending requests of an account, or one
 * request to confirm or deny. Methods and callbacks are main-confined.
 */
class AuthRequestSession internal constructor(
    private val subscribe: (
        publish: (AuthRequestScreenSnapshot, Map<String, () -> Unit>) -> Unit,
        finish: () -> Unit,
    ) -> KeyguardCancellable,
) {
    private val session = DetailSession<AuthRequestScreenSnapshot, Map<String, () -> Unit>>()

    /** [onClose] runs once, after an answer or when the vault locks; the list never closes itself. */
    fun observe(onChange: (AuthRequestScreenSnapshot) -> Unit, onClose: () -> Unit): KeyguardCancellable =
        session.observe(onChange, onClose, subscribe)

    fun invokeAction(id: String) = session.withActions { it.invokeAction(id) }

    fun close() = session.close()
}
