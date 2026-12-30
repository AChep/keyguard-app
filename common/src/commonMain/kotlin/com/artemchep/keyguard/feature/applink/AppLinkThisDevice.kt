package com.artemchep.keyguard.feature.applink

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardRelayItem
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.native_device_details
import com.artemchep.keyguard.res.rename
import com.artemchep.keyguard.ui.button.TooltipIconButton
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
    onDetails: (() -> Unit)? = null,
    inbox: (@Composable () -> Unit)? = null,
) {
    Section(
        text = stringResource(Res.string.app_link_this_device),
    )
    ItemGroup {
        item { AppLinkThisDeviceNameItem(thisDevice, fingerprint, onDetails) }
        item {
            KeyguardRelayItem(
                name = thisDevice.relayText,
                status = thisDevice.lanText,
                onClick = thisDevice.onConnection,
            )
        }
        if (inbox != null) item { inbox() }
    }
}

/** Before linking, the whole row renames the device. */
@Composable
private fun AppLinkThisDeviceNameItem(
    thisDevice: AppLinkState.ThisDevice,
    fingerprint: String?,
    onDetails: (() -> Unit)?,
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
            val rename = stringResource(Res.string.rename)
            if (onDetails == null) {
                Icon(Icons.Outlined.Edit, contentDescription = rename)
            } else {
                TooltipIconButton(Icons.Outlined.Edit, rename, thisDevice.onRename)
            }
        },
        rowModifier = if (onDetails != null) {
            val label = stringResource(Res.string.native_device_details)
            Modifier.semantics { onClick(label = label, action = null) }
        } else {
            Modifier
        },
        onClick = onDetails ?: thisDevice.onRename,
    )
}
