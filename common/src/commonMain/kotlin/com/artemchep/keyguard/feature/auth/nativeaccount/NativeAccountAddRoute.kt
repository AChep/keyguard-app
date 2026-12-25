package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.navigation.Route

/** Adds a private or shared vault. */
data class NativeAccountAddRoute(
    /** The type of the new account, fixed once it is made. */
    val type: NativeAccountToken.Type,
) : Route {
    @Composable
    override fun Content() {
        NativeAccountAddScreen(
            type = type,
        )
    }
}
