package com.artemchep.keyguard.feature.auth.nativeaccount.verify

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

/**
 * The fingerprint of the vault of the native account [accountId], by its local id, to compare
 * with the other people and devices of the account. The route has no descriptor, as
 * [com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesRoute].
 */
data class NativeAccountVerifyRoute(val accountId: String) : Route {
    @Composable
    override fun Content() {
        NativeAccountVerifyScreen(
            accountId = accountId,
        )
    }
}
