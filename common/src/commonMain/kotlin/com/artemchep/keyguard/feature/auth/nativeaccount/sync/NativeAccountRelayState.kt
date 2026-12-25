package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel

@Immutable
internal data class NativeAccountRelayState(
    val name: String,
    val storage: SwitchFieldModel,
)
