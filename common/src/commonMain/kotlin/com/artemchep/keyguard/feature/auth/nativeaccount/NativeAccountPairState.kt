package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError

@Immutable
data class NativeAccountPairState(
    /** The pairing in progress, or `null` until it starts. */
    val step: PairingStep? = null,
    val onGiveAccess: (() -> Unit)? = null,
) {
    val pairingRequiresPremium: Boolean
        get() = when (step) {
            is PairingStep.Failed -> step.error
            is PairingStep.ShowCode -> step.error
            else -> null
        } == KeyguardPairingError.RELAY_PREMIUM_REQUIRED
}
