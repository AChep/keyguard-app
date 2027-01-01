package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_alert_removed_this_by_former_text
import com.artemchep.keyguard.res.app_link_connection_title
import com.artemchep.keyguard.res.app_link_removed_relink_text
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.icons.ChevronIcon
import org.jetbrains.compose.resources.stringResource

/** Warns that this device was removed from the group, if it was. */
@Composable
internal fun KeyguardDevicesRemovedNote(
    state: KeyguardDevicesState,
) {
    if (!state.removed) {
        return
    }
    val text = if (state.removedByRemoved) {
        Res.string.app_link_alert_removed_this_by_former_text
    } else {
        Res.string.app_link_removed_relink_text
    }
    FlatSimpleNote(
        type = SimpleNote.Type.ERROR,
        text = stringResource(text),
    )
    Spacer(Modifier.height(8.dp))
}

/**
 * The [devices] of the group, and what adds one: [onAddDevice] if there is one, else a
 * popup that asks which of the two devices shows the code, see [addDeviceActions]. A null
 * [addDeviceTitle] hides the row. With a title and no actions the row stays disabled.
 * A [leading] item, such as the person the devices are of,
 * goes first; it, the devices and the add item read as one group.
 */
@Composable
internal fun KeyguardDevicesList(
    devices: List<KeyguardDevicesState.Device>,
    addDeviceTitle: String? = null,
    addDeviceActions: List<ContextItem> = emptyList(),
    onAddDevice: (() -> Unit)? = null,
    busy: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    ItemGroup {
        if (leading != null) {
            item("leading", leading)
        }
        if (addDeviceTitle != null) {
            item("add") {
                KeyguardDevicesAddItem(
                    title = addDeviceTitle,
                    actions = addDeviceActions,
                    onClick = onAddDevice,
                )
            }
        }
        devices.forEach { device ->
            item(device.id) {
                KeyguardDeviceItem(
                    device = device,
                    reserveMenuSpace = busy,
                )
            }
        }
    }
}

/** Adds a device: a click runs [onClick] if there is one, else opens the popup of [actions]. */
@Composable
private fun KeyguardDevicesAddItem(
    title: String,
    actions: List<ContextItem>,
    onClick: (() -> Unit)?,
) {
    FlatDropdownSimpleExpressive(
        elevation = 1.dp,
        leading = {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = null,
            )
        },
        title = {
            Text(
                text = title,
            )
        },
        dropdown = actions,
        onClick = onClick,
    )
}

@Composable
internal fun KeyguardDevicesLeaveItem(
    title: String,
    text: String,
    onClick: (() -> Unit)?,
) {
    // The row dims its own content color while there is no action.
    val colors = MaterialTheme.colorScheme.takeIf { onClick != null }
    FlatItemSimpleExpressive(
        leading = {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Logout,
                contentDescription = null,
                tint = colors?.error ?: LocalContentColor.current,
            )
        },
        title = {
            Text(
                text = title,
                color = colors?.error ?: LocalContentColor.current,
            )
        },
        text = {
            Text(
                text = text,
                color = colors?.onSurfaceVariant ?: LocalContentColor.current,
            )
        },
        onClick = onClick,
    )
}

/** The relay settings row shared by Linked devices and native vault sync. */
@Composable
internal fun KeyguardRelayItem(
    name: String,
    onClick: (() -> Unit)?,
    status: String? = null,
    error: String? = null,
    health: KeyguardDevicesState.Health? = null,
    iconDescription: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    FlatItemSimpleExpressive(
        elevation = 1.dp,
        leading = {
            Icon(
                imageVector = when (health) {
                    KeyguardDevicesState.Health.ERROR -> Icons.Outlined.CloudOff
                    KeyguardDevicesState.Health.WARNING -> Icons.Outlined.CloudSync
                    else -> Icons.Outlined.Cloud
                },
                contentDescription = iconDescription,
                tint = when (health) {
                    null -> LocalContentColor.current
                    KeyguardDevicesState.Health.ERROR -> colors.error
                    else -> colors.onSurfaceVariant
                },
            )
        },
        title = { Text(stringResource(Res.string.app_link_connection_title)) },
        text = {
            Column {
                Text(name, color = colors.onSurfaceVariant)
                if (status != null) Text(status, color = colors.onSurfaceVariant)
                if (error != null) Text(error, color = colors.error)
            }
        },
        trailing = { ChevronIcon() },
        onClick = onClick,
    )
}
