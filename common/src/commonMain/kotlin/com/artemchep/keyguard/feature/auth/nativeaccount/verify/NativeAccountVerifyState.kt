package com.artemchep.keyguard.feature.auth.nativeaccount.verify

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.collections.immutable.ImmutableList

/** The fingerprint to compare across devices and the actions available on this platform. */
@Immutable
data class NativeAccountVerifyState(
    /** The 30 digits in six groups of five. */
    val groups: ImmutableList<String>,
    /** Copy the digits, and show them in large type. */
    val actions: ImmutableList<FlatItemAction>,
)
