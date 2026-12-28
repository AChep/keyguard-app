package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardNetworkServerFields
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountRelayStorage
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardRelayScreen
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.addnative_copy_relay
import com.artemchep.keyguard.res.addnative_relay_storage_text
import com.artemchep.keyguard.res.app_link_connection_relay_url_hint
import com.artemchep.keyguard.res.native_sync_relay_hint
import com.artemchep.keyguard.res.native_sync_relay_storage_text
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeAccountRelayScreen(
    state: Loadable<NativeAccountRelayState>,
    creating: Boolean = false,
) {
    KeyguardRelayScreen(loadableState = state, onSave = state.getOrNull()?.onSave) { relay ->
        KeyguardNetworkServerFields(relay.network)
        Spacer(Modifier.height(8.dp))
        Text(
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
            text = stringResource(
                if (creating) Res.string.app_link_connection_relay_url_hint else Res.string.native_sync_relay_hint,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            modifier = Modifier.padding(horizontal = Dimens.buttonHorizontalPadding),
            onClick = { relay.onCopyRelay?.invoke() },
            enabled = relay.onCopyRelay != null,
        ) {
            Text(stringResource(Res.string.addnative_copy_relay))
        }
        Spacer(Modifier.height(8.dp))
        NativeAccountRelayStorage(
            relayStorage = relay.network.relayStorage,
            description = if (creating) {
                Res.string.addnative_relay_storage_text
            } else {
                Res.string.native_sync_relay_storage_text
            },
        )
    }
}
