package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

internal data class NativeAccountRelayRoute(val accountId: String) : Route {
    @Composable
    override fun Content() {
        NativeAccountRelayScreen(produceNativeAccountRelayState(accountId))
    }
}
