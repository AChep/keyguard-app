package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountRelayStorage
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardRelayScreen
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_sync_relay_storage_text

@Composable
internal fun NativeAccountRelayScreen(state: Loadable<NativeAccountRelayState>) {
    KeyguardRelayScreen(loadableState = state) { relay ->
        ItemGroup {
            item("relay") {
                FlatItemSimpleExpressive(
                    elevation = 1.dp,
                    leading = { Icon(Icons.Outlined.Dns, contentDescription = null) },
                    title = { Text(relay.name) },
                    enabled = true,
                )
            }
            item("storage") {
                NativeAccountRelayStorage(
                    relayStorage = relay.storage,
                    description = Res.string.native_sync_relay_storage_text,
                    elevation = 1.dp,
                )
            }
        }
    }
}
