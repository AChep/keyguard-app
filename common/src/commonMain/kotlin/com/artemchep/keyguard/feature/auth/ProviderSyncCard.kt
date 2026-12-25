package com.artemchep.keyguard.feature.auth

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.feature.auth.AccountSyncState.Status
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.component.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.meshLook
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
import com.artemchep.keyguard.ui.theme.Dimens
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
    val look = when (status) {
        Status.SignIn, Status.Failed -> KeyguardDevicesState.Health.ERROR.meshLook()
        Status.Synced -> KeyguardDevicesState.Health.OK.meshLook()
        else -> null
    }
    val lastSync = state.lastSyncText()
    var expanded by rememberSaveable(account.id.id, failed) { mutableStateOf(status == Status.Failed) }
    val onDetails: (() -> Unit)? = if (details.isEmpty()) null else ({ expanded = !expanded })
    // "Sign in" fits beside the headline. The names of the other repairs are too long for it.
    val below = state.repair != null && status != Status.SignIn
    Column(Modifier.padding(bottom = 8.dp)) {
        AccountSyncCard(
            tone = look?.container ?: MaterialTheme.colorScheme.primaryContainer,
            title = status.title() ?: lastSync,
            subtitle = if (failed) lastSync else state.subtitle,
            onDetails = onDetails,
            expanded = expanded.takeIf { onDetails != null },
            path = {
                ProviderSyncPath(
                    type = account.type,
                    status = status,
                    accent = look?.content ?: MaterialTheme.colorScheme.primary,
                )
            },
            action = { if (!below) ProviderSyncAction(state) },
            footer = if (below) ({ ProviderSyncAction(state) }) else null,
        )
        AnimatedVisibility(visible = expanded && details.isNotEmpty()) {
            SyncDetails(account, state, details)
        }
    }
}

/** `null` where the time of the last sync says it. */
@Composable
private fun Status.title(): String? = when (this) {
    Status.Syncing -> stringResource(Res.string.syncstatus_status_syncing)
    Status.SignIn -> stringResource(Res.string.account_sync_sign_in_required)
    Status.Failed -> stringResource(Res.string.syncstatus_status_failed)
    Status.New, Status.Synced -> null
}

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

@Composable
private fun ProviderSyncAction(state: AccountSyncState) {
    val repair = state.repair
    val onClick = (if (repair != null) repair.onClick else state.onSync)
        ?: return
    if (!state.status.isFailure) {
        AccountSyncButton(Icons.Outlined.Sync, stringResource(Res.string.syncstatus_sync_now), onClick)
        return
    }
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
        ),
    ) { Text(repair?.text ?: stringResource(Res.string.retry)) }
}

@Composable
private fun SyncDetails(
    account: DAccount,
    state: AccountSyncState,
    details: List<VaultViewItem>,
) {
    Column(
        modifier = Modifier.padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val style = MaterialTheme.typography.bodyMedium
            val error = details.filterIsInstance<VaultViewItem.Error>().firstOrNull()
            if (error != null) {
                Text(stringResource(Res.string.account_sync_failed_at, error.timestamp), style = style)
                error.message?.let { Text(it, style = style, color = MaterialTheme.colorScheme.error) }
            }
            val lastSync = details.filterIsInstance<VaultViewItem.Label>().firstOrNull()
            if (lastSync != null) Text(lastSync.text, style = style)
            if (error != null && account.type == AccountType.KEEPASS) {
                state.subtitle?.let { Text(it, style = style) }
            }
        }
        details.filterIsInstance<VaultViewItem.Value>().forEach { VaultViewItem(item = it) }
    }
}
