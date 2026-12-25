package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

/**
 * How the sync of the native account [accountId], by its local id, is doing: the other devices
 * with what waits to be sent to each, the relay, the last check of the mailbox, what waits on this
 * device, and what the account takes on it. The route has no descriptor, as
 * [com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesRoute].
 */
data class NativeAccountSyncRoute(val accountId: String) : Route {
    @Composable
    override fun Content() {
        NativeAccountSyncScreen(
            accountId = accountId,
        )
    }
}
