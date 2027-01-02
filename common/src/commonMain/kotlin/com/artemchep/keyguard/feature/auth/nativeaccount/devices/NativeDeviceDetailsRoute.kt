package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.Route

data class NativeDeviceDetailsRoute(
    val accountId: String,
    val device: Id,
) : Route {
    override fun toString() = "NativeDeviceDetailsRoute([redacted])"

    @Composable
    override fun Content() {
        NativeDeviceDetailsScreen(accountId, device)
    }
}
