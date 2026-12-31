package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError

@Immutable
data class NativeAccountPairState(
    /** The pairing in progress, or `null` until it starts. */
    val step: PairingStep? = null,
    /** Where to go on the other device, while a code shows or is read; only where a device is added. */
    val instructions: String? = null,
    /** What the device whose code is read here gets, while this device, which has the account, reads it. */
    val warning: String? = null,
    val onGiveAccess: (() -> Unit)? = null,
) {
    val pairingRequiresPremium: Boolean
        get() = when (step) {
            is PairingStep.Failed -> step.error
            is PairingStep.ShowCode -> step.error
            else -> null
        } == KeyguardPairingError.RELAY_PREMIUM_REQUIRED
}
