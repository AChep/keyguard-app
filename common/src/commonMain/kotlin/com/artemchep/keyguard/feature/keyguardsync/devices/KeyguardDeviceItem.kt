package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_last_seen
import com.artemchep.keyguard.res.app_link_device_last_seen_at
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.res.native_device_details
import com.artemchep.keyguard.res.options
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.theme.ok
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun KeyguardStatusDot(
    color: Color,
) {
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(color, CircleShape),
    )
}

@Composable
internal fun KeyguardDevicesState.Health.color(): Color = when (this) {
    KeyguardDevicesState.Health.ERROR -> MaterialTheme.colorScheme.error
    KeyguardDevicesState.Health.OK -> MaterialTheme.colorScheme.ok
    KeyguardDevicesState.Health.NEUTRAL -> MaterialTheme.colorScheme.outline
    KeyguardDevicesState.Health.WARNING -> MaterialTheme.colorScheme.warning
}

@Composable
internal fun KeyguardDeviceItem(
    device: KeyguardDevicesState.Device,
    showThisDeviceBadge: Boolean = device.isThisDevice,
    reserveMenuSpace: Boolean = false,
) {
    val health = device.health
    val hasMenu = device.dropdown.isNotEmpty()
    val open = device.details?.onClick
    val label = stringResource(Res.string.native_device_details)
    val menuSlot = hasMenu || reserveMenuSpace || open != null
    FlatDropdownSimpleExpressive(
        elevation = 1.dp,
        leading = {
            Icon(
                imageVector = keyguardPlatformIcon(device.platform),
                contentDescription = null,
            )
        },
        title = {
            KeyguardDeviceTitle(device.label, showThisDeviceBadge)
        },
        text = {
            KeyguardDeviceText(
                device = device,
            )
        },
        trailing = if (health != null || menuSlot) {
            {
                if (health != null) {
                    KeyguardStatusDot(color = health.color())
                    if (menuSlot) Spacer(Modifier.width(8.dp))
                }
                if (menuSlot) KeyguardDeviceMenu(device)
            }
        } else {
            null
        },
        rowModifier = if (open != null) {
            Modifier.semantics { onClick(label = label, action = null) }
        } else {
            Modifier
        },
        onClick = open,
        dropdown = if (open == null) device.dropdown else emptyList(),
        // The status is still relevant when there are no actions.
        enabled = true,
    )
}

/** A row that opens details needs its own menu button. Other rows open the menu themselves. */
@Composable
private fun KeyguardDeviceMenu(device: KeyguardDevicesState.Device) {
    val hasMenu = device.dropdown.isNotEmpty()
    val opensDetails = device.details?.onClick != null
    when {
        hasMenu && opensDetails -> {
            OptionsButton(contentDescription = stringResource(Res.string.options)) {
                device.dropdown.forEach { DropdownMenuItemFlat(action = it) }
            }
        }

        hasMenu -> Icon(Icons.Filled.MoreVert, contentDescription = null)

        opensDetails -> ChevronIcon()

        else -> Spacer(Modifier.width(24.dp))
    }
}

@Composable
private fun KeyguardDeviceTitle(
    label: String,
    showThisDeviceBadge: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            modifier = Modifier
                .weight(1f, fill = false),
            text = label,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        if (showThisDeviceBadge) {
            KeyguardDeviceBadge(
                text = stringResource(Res.string.app_link_this_device),
            )
        }
    }
}

/** A small chip after a title, such as "This device". */
@Composable
internal fun KeyguardDeviceBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        modifier = modifier
            .background(
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.shapes.small,
            )
            .padding(
                horizontal = 6.dp,
                vertical = 2.dp,
            ),
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        maxLines = 1,
    )
}

@Composable
private fun KeyguardDeviceText(
    device: KeyguardDevicesState.Device,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        val fingerprint = device.fingerprint
        if (fingerprint != null) {
            Text(
                text = fingerprint,
                color = secondary,
                fontFamily = monoFontFamily,
            )
        }
        val statusText = keyguardDeviceStatusText(device)
        if (statusText != null) {
            Text(
                text = statusText,
                color = secondary,
            )
        }
        val addedText = device.addedText
        if (addedText != null) {
            Text(
                text = addedText,
                color = secondary,
            )
        }
    }
}

/** Returns how this device reaches the [device], or `null` for this device. */
@Composable
internal fun keyguardDeviceStatusText(
    device: KeyguardDevicesState.Device,
): String? {
    val lastSeen = device.lastSeen ?: return device.statusText
    val time = rememberLocalizedRelativeTime(lastSeen.at)
    val transportText = lastSeen.transportText
    val seen = if (transportText != null) {
        stringResource(Res.string.app_link_device_last_seen, time, transportText)
    } else {
        stringResource(Res.string.app_link_device_last_seen_at, time)
    }
    return listOfNotNull(device.statusText, seen).joinToString("\n")
}
