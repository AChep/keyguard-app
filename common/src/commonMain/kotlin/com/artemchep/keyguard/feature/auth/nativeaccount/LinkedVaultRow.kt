package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultState.Signal
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_fingerprint
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.linked_vault_receive_decline_action
import com.artemchep.keyguard.res.linked_vault_status_expired
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.theme.ok
import com.artemchep.keyguard.ui.theme.onWarningContainer
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun LinkedVaultRow(
    row: LinkedVaultState.Row,
    busy: Boolean,
) {
    FlatItemSimpleExpressive(
        elevation = 1.dp,
        enabled = true,
        leading = { Icon(keyguardPlatformIcon(row.platform), null) },
        title = { Text(row.title, style = MaterialTheme.typography.titleMedium) },
        text = row.subtitle?.let { { Text(it) } },
        footer = {
            Column(
                modifier = Modifier.padding(horizontal = Dimens.contentPadding).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val expiry = row.expiry?.collectAsState(initial = null)?.value
                val expired = expiry?.expired == true
                // A disconnected sender can keep a sent grant until the relay reconciles it.
                if (expired) {
                    InvitationStatus(LinkedVaultState.Status(Res.string.linked_vault_status_expired, Signal.Expired))
                } else {
                    row.status?.let { InvitationStatus(it) }
                    expiry?.let { Text(it.label, style = MaterialTheme.typography.labelLarge) }
                }
                DeviceIdentity(row)
                if (!expired) DeviceActions(row, busy)
            }
        },
    )
}

@Composable
private fun DeviceIdentity(row: LinkedVaultState.Row) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val fingerprint = stringResource(
        Res.string.generic_detail_pair,
        stringResource(Res.string.app_link_device_fingerprint),
        row.fingerprint,
    )
    val mono = SpanStyle(fontFamily = monoFontFamily)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = buildAnnotatedString {
                append(fingerprint)
                val start = fingerprint.indexOf(row.fingerprint)
                if (start >= 0) addStyle(mono, start, start + row.fingerprint.length)
            },
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
        row.lastSeen?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = color) }
    }
}

@Composable
internal fun InvitationStatus(status: LinkedVaultState.Status) {
    val colors = MaterialTheme.colorScheme
    val (icon, tint) = when (status.signal) {
        Signal.Ready -> Icons.Outlined.CheckCircle to colors.ok
        Signal.Sent -> Icons.AutoMirrored.Outlined.Send to colors.ok
        Signal.Waiting -> Icons.Outlined.Schedule to colors.onWarningContainer
        Signal.Expired -> Icons.Outlined.TimerOff to colors.onWarningContainer
        Signal.Attention -> Icons.Outlined.WarningAmber to colors.onWarningContainer
        Signal.Offline -> Icons.Outlined.CloudOff to colors.onWarningContainer
        Signal.Info -> Icons.Outlined.Info to colors.primary
    }
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, modifier = Modifier.size(20.dp), tint = tint)
            Text(textResource(status.text), style = MaterialTheme.typography.labelLarge)
        }
        status.hint?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun DeviceActions(
    row: LinkedVaultState.Row,
    busy: Boolean,
) {
    if (row.action == null && row.onDecline == null) return
    val target = if (row.onDecline == null) {
        row.device
    } else {
        stringResource(Res.string.generic_detail_pair, row.title, row.device)
    }
    FlowRow(
        modifier = Modifier.padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row.action?.let { action ->
            val text = stringResource(action.label)
            val modifier = actionTarget(text, target)
            if (action.secondary) {
                TextButton(onClick = action.onClick, enabled = !busy, modifier = modifier) { Text(text) }
            } else {
                Button(onClick = action.onClick, enabled = !busy, modifier = modifier) { Text(text) }
            }
        }
        row.onDecline?.let {
            val text = stringResource(Res.string.linked_vault_receive_decline_action)
            TextButton(onClick = it, enabled = !busy, modifier = actionTarget(text, target)) { Text(text) }
        }
    }
}

@Composable
private fun actionTarget(
    action: String,
    device: String,
): Modifier {
    val label = stringResource(Res.string.generic_detail_pair, action, device)
    return Modifier.semantics { contentDescription = label }
}
