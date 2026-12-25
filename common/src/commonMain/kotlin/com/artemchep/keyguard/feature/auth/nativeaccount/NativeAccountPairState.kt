package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep

@Immutable
data class NativeAccountPairState(
    /** The pairing in progress, or `null` until it starts. */
    val step: PairingStep? = null,
    val onGiveAccess: (() -> Unit)? = null,
)
