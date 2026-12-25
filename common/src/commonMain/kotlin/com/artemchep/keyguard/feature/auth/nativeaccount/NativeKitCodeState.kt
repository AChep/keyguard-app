package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Immutable

/** Copying leaves the dialog open. Only save and discard return a result. */
@Immutable
internal data class NativeKitCodeState(
    val onCopy: ((String) -> Unit)? = null,
    val onSaved: (() -> Unit)? = null,
    val onDiscard: (() -> Unit)? = null,
)
