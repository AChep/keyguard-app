package com.artemchep.keyguard.feature.passkeys

import androidx.compose.runtime.Immutable
import arrow.core.Either
import com.artemchep.keyguard.common.model.DSecret

data class PasskeysCredentialViewState(
    val content: Either<Throwable, Content>,
    val onClose: (() -> Unit)? = null,
) {
    @Immutable
    data class Content(
        val model: DSecret.Login.Fido2Credentials,
        val createdAt: String,
        /** Formatted key algorithm, e.g. `ES256 (ECDSA P-256)`. */
        val algorithm: String? = null,
        val onUse: (() -> Unit)? = null,
    ) {
        companion object
    }
}