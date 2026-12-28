package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.FilePresent
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SyncAlt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.feature.auth.AccountSyncState.Status
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_sync_failed_at
import com.artemchep.keyguard.res.account_sync_sign_in_required
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.res.syncstatus_last_synced
import com.artemchep.keyguard.res.syncstatus_last_synced_just_now
import com.artemchep.keyguard.res.syncstatus_never_synced
import com.artemchep.keyguard.res.syncstatus_status_failed
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.ui.icons.SyncIcon
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.stringResource

private val Status.isFailure: Boolean
    get() = this == Status.SignIn || this == Status.Failed

@Composable
internal fun ProviderSyncCard(
    account: DAccount,
    state: AccountSyncState,
    details: List<VaultViewItem>,
) {
    val status = state.status
    val failed = status.isFailure
    val health = when (status) {
        Status.SignIn, Status.Failed -> KeyguardDevicesState.Health.ERROR
        Status.Synced -> KeyguardDevicesState.Health.OK
        Status.New, Status.Syncing -> KeyguardDevicesState.Health.NEUTRAL
    }
    var expanded by rememberSaveable(account.id.id, failed) { mutableStateOf(failed) }
    val expandable = details.isNotEmpty()
    val error = details.firstNotNullOfOrNull { it as? VaultViewItem.Error }
    val syncedAt = details.firstNotNullOfOrNull { it as? VaultViewItem.Label }?.text
    val lastSync = state.lastSyncText()
    val showDetails = expanded && expandable
    val onRecover = state.onRecover
    AccountSyncCard(
        modifier = Modifier.padding(bottom = 8.dp),
        health = health,
        title = status.title(error, lastSync),
        announceTitle = status != Status.Synced,
        subtitle = state.subtitleText(syncedAt, lastSync),
        onDetails = if (expandable) ({ expanded = !expanded }) else null,
        expanded = expanded.takeIf { expandable },
        path = { accent -> ProviderSyncPath(account.type, status, accent) },
        action = {
            if (!failed) {
                AccountSyncButton(Icons.Outlined.Sync, stringResource(Res.string.syncstatus_sync_now), state.onSync)
            }
        },
        footer = if (onRecover != null || showDetails) {
            {
                if (showDetails) SyncDetails(account.type, state, error, syncedAt)
                if (onRecover != null) RecoveryButton(state.repair?.text, onRecover)
            }
        } else {
            null
        },
    )
}

/** Keep the failure time visible when details are collapsed. */
@Composable
private fun Status.title(
    error: VaultViewItem.Error?,
    lastSync: String,
): String = when (this) {
    Status.Syncing -> stringResource(Res.string.syncstatus_status_syncing)

    Status.SignIn -> stringResource(Res.string.account_sync_sign_in_required)

    Status.Failed -> if (error != null) {
        stringResource(Res.string.account_sync_failed_at, error.timestamp)
    } else {
        stringResource(Res.string.syncstatus_status_failed)
    }

    Status.New, Status.Synced -> lastSync
}

private fun AccountSyncState.subtitleText(
    syncedAt: AnnotatedString?,
    lastSync: String,
): String? = if (status.isFailure) syncedAt?.text ?: lastSync else subtitle

@Composable
private fun AccountSyncState.lastSyncText(): String = lastSyncedAt?.let { at ->
    rememberLocalizedRelativeTime(
        instant = at,
        format = Res.string.syncstatus_last_synced,
        justNow = Res.string.syncstatus_last_synced_just_now,
    )
} ?: stringResource(Res.string.syncstatus_never_synced)

@Composable
private fun ProviderSyncPath(
    type: AccountType,
    status: Status,
    accent: Color,
) {
    val failed = status.isFailure
    Row(
        modifier = Modifier.clearAndSetSemantics { },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        AccountSyncDevice(CurrentPlatform.keyguardPlatformName())
        if (status == Status.Syncing) {
            SyncIcon(rotating = rememberMotionEnabled())
        } else {
            Icon(
                imageVector = if (failed) Icons.Outlined.LinkOff else Icons.Outlined.SyncAlt,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = accent,
            )
        }
        val endpoint = when {
            type == AccountType.KEEPASS -> Icons.Outlined.FilePresent
            failed -> Icons.Outlined.CloudOff
            status == Status.Synced -> Icons.Outlined.CloudDone
            else -> Icons.Outlined.Cloud
        }
        Icon(endpoint, contentDescription = null, tint = accent)
    }
}

/** What a failed sync offers: its repair, else another sync. */
private val AccountSyncState.onRecover: (() -> Unit)?
    get() = when {
        !status.isFailure -> null
        repair != null -> repair.onClick
        else -> onSync
    }

@Composable
private fun RecoveryButton(
    text: String?,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
        ),
    ) { Text(text ?: stringResource(Res.string.retry)) }
}

@Composable
private fun SyncDetails(
    type: AccountType,
    state: AccountSyncState,
    error: VaultViewItem.Error?,
    syncedAt: AnnotatedString?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val style = MaterialTheme.typography.bodyMedium
        if (error != null) {
            if (state.status != Status.Failed) {
                Text(stringResource(Res.string.account_sync_failed_at, error.timestamp), style = style)
            }
            error.message?.let { Text(it, style = style) }
        }
        if (!state.status.isFailure) {
            syncedAt?.let {
                Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = style)
            }
        } else if (type == AccountType.KEEPASS) {
            state.subtitle?.let { Text(it, style = style) }
        }
    }
}
