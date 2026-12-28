package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceBadge
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.color
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_sync_activity_title
import com.artemchep.keyguard.res.native_sync_mailbox_section_title
import com.artemchep.keyguard.res.native_sync_nothing_waiting
import com.artemchep.keyguard.res.native_sync_waiting_section_title
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.stringResource

/** The narrowest queue whose counts are at the end of its rows, at the default font size. */
private val queueMinWidth = 400.dp

/**
 * The last mailbox check, and what waits on this device or that nothing waits at all. What waits to
 * be sent is in the rows of the devices: where that is all there is, the whole section is absent.
 * Everything sits under one heading as bare rows; the queue adds only a quiet label of its own.
 */
@Composable
internal fun NativeAccountSyncActivity(state: NativeAccountSyncState) {
    val mailbox = state.mailbox
    val waiting = state.waiting
    // An empty queue is reassuring only if the device can sync and the last check succeeded.
    val idle = state.onSyncNow != null &&
        (state.devices.isNotEmpty() || mailbox != null) &&
        state.health != KeyguardDevicesState.Health.ERROR &&
        (mailbox == null || mailbox.health == KeyguardDevicesState.Health.OK) &&
        waiting.isEmpty() &&
        state.devices.all { it.changes == null }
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
        NativeAccountActivityRows { inlineCount ->
            WaitingQueue(waiting, inlineCount)
        }
    }
}

/** The sync screen and device details use the same layout for their read-only activity. */
@Composable
internal fun NativeAccountActivityRows(content: @Composable (inlineCount: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // A trailing badge can leave just a few letters per line at large text sizes.
        val inlineCount = maxWidth < queueMinWidth * LocalDensity.current.fontScale
        Column { content(inlineCount) }
    }
}

@Composable
private fun WaitingQueue(
    rows: ImmutableList<NativeAccountSyncState.Waiting>,
    inlineCount: Boolean,
) {
    NativeAccountSyncQueueLabel(
        icon = Icons.Outlined.ArrowDownward,
        text = stringResource(Res.string.native_sync_waiting_section_title),
    )
    rows.forEach { waiting ->
        key(waiting.key) {
            NativeAccountSyncStatus(
                icon = waiting.icon,
                tint = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
                title = waiting.title,
                detail = waiting.text,
                count = waiting.count,
                inlineCount = inlineCount,
            )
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

/**
 * Keep read-only activity out of the grouped controls and announce each status as a unit:
 * an icon, a title, a detail, and an optional [count].
 */
@Composable
internal fun NativeAccountSyncStatus(
    icon: ImageVector,
    tint: Color,
    title: String,
    detail: String? = null,
    detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    count: String? = null,
    inlineCount: Boolean = false,
) {
    val description = when {
        !inlineCount || count == null -> detail
        detail == null -> count
        else -> stringResource(Res.string.generic_detail_pair, count, detail)
    }
    Row(
        modifier = Modifier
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
                style = MaterialTheme.typography.bodyLarge,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                    color = detailColor,
                )
            }
        }
        if (count != null && !inlineCount) {
            Spacer(Modifier.width(12.dp))
            KeyguardDeviceBadge(
                // Centers the badge on the first line of the title.
                modifier = Modifier
                    .padding(top = 2.dp),
                text = count,
            )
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
