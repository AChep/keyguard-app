package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.RouteForResult
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter

internal data class NativeAccountRelayRoute(val accountId: String) : Route {
    @Composable
    override fun Content() {
        NativeAccountRelayScreen(produceNativeAccountRelayState(accountId))
    }
}

/** Read the pending settings from the add screen. Back discards edits. */
internal class NativeAccountAddRelayRoute(val initial: () -> P2pNetwork) : RouteForResult<P2pNetwork> {
    @Composable
    override fun Content(transmitter: RouteResultTransmitter<P2pNetwork>) {
        NativeAccountRelayScreen(produceDraftRelayState(initial, transmitter), creating = true)
    }
}
