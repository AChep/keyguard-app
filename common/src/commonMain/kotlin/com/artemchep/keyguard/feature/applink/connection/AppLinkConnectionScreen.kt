package com.artemchep.keyguard.feature.applink.connection

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardNetworkFields
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardRelayScreen

/** The relay this device reaches its linked apps through; the same for every link. */
@Composable
fun AppLinkConnectionScreen() {
    val state = produceAppLinkConnectionScreenState()
    KeyguardRelayScreen(
        loadableState = state,
        onSave = state.getOrNull()?.onSave,
    ) {
        KeyguardNetworkFields(network = it.network)
    }
}
