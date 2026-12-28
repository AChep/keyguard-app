package com.artemchep.keyguard.feature.applink

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardRelayItem
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.rename
import com.artemchep.keyguard.ui.theme.monoFontFamily
import org.jetbrains.compose.resources.stringResource

/**
 * This device: its name and the relay it reaches the other devices through. Both belong
 * to the device, not to a pairing, so they are set here, linked or not.
 *
 * @param fingerprint the fingerprint of this device, once it is linked.
 */
@Composable
internal fun AppLinkThisDeviceSection(
    thisDevice: AppLinkState.ThisDevice,
    fingerprint: String?,
) {
    Section(
        text = stringResource(Res.string.app_link_this_device),
    )
    ItemGroup {
        item { AppLinkThisDeviceNameItem(thisDevice, fingerprint) }
        item {
            KeyguardRelayItem(
                name = thisDevice.relayText,
                status = thisDevice.lanText,
                onClick = thisDevice.onConnection,
            )
        }
    }
}

/** The name of this device; renames it. */
@Composable
private fun AppLinkThisDeviceNameItem(
    thisDevice: AppLinkState.ThisDevice,
    fingerprint: String?,
) {
    FlatItemSimpleExpressive(
        elevation = 1.dp,
        leading = {
            Icon(
                imageVector = keyguardPlatformIcon(thisDevice.platform),
                contentDescription = null,
            )
        },
        title = {
            Text(text = thisDevice.label)
        },
        text = if (fingerprint != null) {
            {
                Text(
                    text = fingerprint,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = monoFontFamily,
                )
            }
        } else {
            null
        },
        trailing = {
            Icon(
                imageVector = Icons.Outlined.Edit,
                contentDescription = stringResource(Res.string.rename),
            )
        },
        onClick = thisDevice.onRename,
    )
}
