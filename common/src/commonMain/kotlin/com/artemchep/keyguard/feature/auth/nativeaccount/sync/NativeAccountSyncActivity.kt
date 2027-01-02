package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.color
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_sync_activity_title
import com.artemchep.keyguard.res.native_sync_changes_plural
import com.artemchep.keyguard.res.native_sync_mailbox_section_title
import com.artemchep.keyguard.res.native_sync_nothing_waiting
import com.artemchep.keyguard.res.native_sync_oldest_received_ago
import com.artemchep.keyguard.res.native_sync_oldest_received_now
import com.artemchep.keyguard.res.native_sync_over_limit
import com.artemchep.keyguard.res.native_sync_over_limit_reset_text
import com.artemchep.keyguard.res.native_sync_received_ago
import com.artemchep.keyguard.res.native_sync_received_now
import com.artemchep.keyguard.res.native_sync_waiting_earlier_changes_text
import com.artemchep.keyguard.res.native_sync_waiting_earlier_changes_title
import com.artemchep.keyguard.res.native_sync_waiting_section_title
import com.artemchep.keyguard.res.native_transfer_limits
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ProvideScaffoldLocalValues
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.time.rememberLocalizedPastTime
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The last mailbox check, and what waits on this device or that nothing waits at all. What waits to
 * be sent is in the rows of the devices: where that is all there is, the whole section is absent.
 * Each incoming reason shows its count and what still needs to arrive.
 */
@Composable
internal fun NativeAccountSyncActivity(state: NativeAccountSyncState) {
    val mailbox = state.mailbox
    val waiting = state.waiting
    val idle = state.isIdle
    if (mailbox == null && waiting.isEmpty() && !idle) {
        return
    }
    Section(
        text = stringResource(Res.string.native_sync_activity_title),
    )
    if (mailbox != null) {
        NativeAccountSyncMailbox(
            mailbox = mailbox,
        )
    }
    if (idle) {
        NativeAccountSyncStatus(
            icon = Icons.Outlined.TaskAlt,
            tint = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
            title = stringResource(Res.string.native_sync_nothing_waiting),
        )
    }
    if (waiting.isNotEmpty()) {
        WaitingQueue(waiting)
    }
}

// An empty queue is reassuring only if the device can sync and the last check succeeded.
private val NativeAccountSyncState.isIdle: Boolean
    get() = onSyncNow != null &&
        (devices.isNotEmpty() || mailbox != null) &&
        health != KeyguardDevicesState.Health.ERROR &&
        (mailbox == null || mailbox.health == KeyguardDevicesState.Health.OK) &&
        !route.peersNeedAttention &&
        itemWaits == DItemWaits.None &&
        waiting.isEmpty() &&
        devices.all { it.changes == null }

@Composable
private fun WaitingQueue(rows: ImmutableList<NativeAccountSyncState.Waiting>) {
    NativeAccountSyncQueueLabel(
        icon = Icons.Outlined.ArrowDownward,
        text = stringResource(Res.string.native_sync_waiting_section_title),
    )
    rows.forEach { waiting ->
        key(waiting.key) { NativeWaitingReasonRow(waiting) }
    }
}

@Composable
private fun NativeAccountSyncState.Waiting.receivedCount(): String? {
    val changes = count ?: return null
    val age = receipt?.localizedAge()
    return if (age == null) changes else stringResource(Res.string.generic_detail_pair, changes, age)
}

@Composable
private fun NativeAccountSyncState.Receipt.localizedAge(): String? = if (multiple) {
    rememberLocalizedPastTime(
        at,
        Res.string.native_sync_oldest_received_ago,
        Res.string.native_sync_oldest_received_now,
    )
} else {
    rememberLocalizedPastTime(at, Res.string.native_sync_received_ago, Res.string.native_sync_received_now)
}

@Composable
internal fun NativeWaitingReasonRow(waiting: NativeAccountSyncState.Waiting) {
    val showLimits = waiting.onShowLimits
    val limitsLabel = if (showLimits != null) stringResource(Res.string.native_transfer_limits) else null
    NativeAccountSyncStatus(
        modifier = if (showLimits != null) {
            Modifier.clickable(onClickLabel = limitsLabel, role = Role.Button, onClick = showLimits)
        } else {
            Modifier
        },
        icon = waiting.icon,
        tint = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
        title = waiting.title,
        detail = listOfNotNull(waiting.receivedCount(), waiting.text).joinToString("\n"),
    ) {
        if (limitsLabel != null) {
            val color = MaterialTheme.colorScheme.primary
            Row(
                modifier = Modifier.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = limitsLabel,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    color = color,
                )
                ChevronIcon(Modifier.size(20.dp), tint = color)
            }
        }
    }
}

/** Names the queue and its direction inside the activity, quieter than a section heading. */
@Composable
private fun NativeAccountSyncQueueLabel(
    icon: ImageVector,
    text: String,
) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { heading() }
            .padding(
                start = Dimens.textHorizontalPadding,
                end = Dimens.textHorizontalPadding,
                top = 12.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            modifier = Modifier
                .size(16.dp),
            imageVector = icon,
            contentDescription = null,
            tint = color,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            modifier = Modifier
                .weight(1f),
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = color,
        )
    }
}

/** Announce each status, including its detail and any action, as a unit. */
@Composable
internal fun NativeAccountSyncStatus(
    icon: ImageVector,
    tint: Color,
    title: String,
    detail: String? = null,
    detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(
                horizontal = Dimens.textHorizontalPadding,
                vertical = 6.dp,
            ),
    ) {
        val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
        val iconSize = 24.dp
        Icon(
            modifier = Modifier
                .padding(top = ((lineHeight - iconSize) / 2).coerceAtLeast(0.dp))
                .size(iconSize),
            imageVector = icon,
            contentDescription = null,
            tint = tint,
        )
        Spacer(Modifier.width(16.dp))
        Column(
            modifier = Modifier
                .weight(1f),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.withContentDirection(),
            )
            if (detail != null) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                    color = detailColor,
                )
            }
            footer?.invoke()
        }
    }
}

@Composable
private fun NativeAccountSyncMailbox(mailbox: NativeAccountSyncState.Mailbox) {
    val checked = mailbox.at?.let { rememberLocalizedRelativeTime(it) }
    val details = listOfNotNull(mailbox.title, mailbox.text, checked)
        .reduce { first, second -> stringResource(Res.string.generic_detail_pair, first, second) }
    NativeAccountSyncStatus(
        icon = mailbox.health.mailboxIcon,
        tint = mailbox.health.color(),
        title = stringResource(Res.string.native_sync_mailbox_section_title),
        detail = details,
        detailColor = if (mailbox.health == KeyguardDevicesState.Health.ERROR) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}

private val KeyguardDevicesState.Health.mailboxIcon: ImageVector
    get() = when (this) {
        KeyguardDevicesState.Health.OK -> Icons.Outlined.TaskAlt
        KeyguardDevicesState.Health.WARNING -> Icons.Outlined.WarningAmber
        KeyguardDevicesState.Health.ERROR -> Icons.Outlined.ErrorOutline
        KeyguardDevicesState.Health.NEUTRAL -> Icons.Outlined.Info
    }

@Preview
@Composable
private fun NativeSyncWaitingPreview() {
    WizardPreview {
        val rows = persistentListOf(
            NativeAccountSyncState.Waiting(
                key = "earlier",
                icon = Icons.Outlined.History,
                title = stringResource(Res.string.native_sync_waiting_earlier_changes_title),
                text = stringResource(Res.string.native_sync_waiting_earlier_changes_text),
                count = pluralStringResource(Res.plurals.native_sync_changes_plural, 2, 2),
            ),
            NativeAccountSyncState.Waiting(
                key = "limit",
                icon = Icons.Outlined.Speed,
                title = stringResource(Res.string.native_sync_over_limit, "Ann"),
                text = stringResource(Res.string.native_sync_over_limit_reset_text),
                count = null,
                onShowLimits = {},
            ),
        )
        ProvideScaffoldLocalValues(expressive = true) {
            Column(Modifier.widthIn(max = screenMaxWidth)) {
                WaitingQueue(rows)
            }
        }
    }
}
