package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardNetworkState

@Immutable
internal data class NativeAccountRelayState(
    val network: KeyguardNetworkState,
    val onCopyRelay: (() -> Unit)?,
    val onSave: (() -> Unit)?,
)
