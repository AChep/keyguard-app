package com.artemchep.keyguard.feature.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.service.permission.Permission
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource


// The rows of the sync status popup.

private class SyncStatusIssueText(
    val icon: ImageVector,
    val title: String,
    val text: String?,
    val action: String,
)

@Composable
private fun syncStatusIssueText(
    issue: SyncStatusState.Issue,
): SyncStatusIssueText {
    val accountTitle = issue.accountTitle.orEmpty()
    return when (issue.kind) {
        SyncStatusState.Issue.Kind.SYNC_FAILED -> if (issue.recovery == SyncRecovery.SIGN_IN) {
            SyncStatusIssueText(
                icon = Icons.Outlined.Key,
                title = stringResource(Res.string.syncstatus_issue_sign_in_title, accountTitle),
                text = stringResource(Res.string.syncstatus_issue_sign_in_required_text),
                action = stringResource(issue.recovery.statusActionTitle),
            )
        } else {
            SyncStatusIssueText(
                icon = Icons.Outlined.ErrorOutline,
                title = stringResource(Res.string.syncstatus_issue_sync_failed_title, accountTitle),
                text = issue.recovery.messageResource(issue.cause)?.let { stringResource(it) }
                    ?: issue.reason ?: stringResource(Res.string.syncstatus_issue_retry_text),
                action = stringResource(issue.recovery.statusActionTitle),
            )
        }

        SyncStatusState.Issue.Kind.FAILED_ITEMS -> SyncStatusIssueText(
            icon = Icons.Outlined.KeyguardCipher,
            title = pluralStringResource(
                Res.plurals.syncstatus_issue_failed_items_plural,
                issue.count,
                issue.count,
            ),
            text = accountTitle,
            action = stringResource(Res.string.syncstatus_action_review),
        )

        SyncStatusState.Issue.Kind.FAILED_FOLDERS -> SyncStatusIssueText(
            icon = Icons.Outlined.Folder,
            title = pluralStringResource(
                Res.plurals.syncstatus_issue_failed_folders_plural,
                issue.count,
                issue.count,
            ),
            text = accountTitle,
            action = stringResource(Res.string.syncstatus_action_review),
        )

        SyncStatusState.Issue.Kind.FAILED_SENDS -> SyncStatusIssueText(
            icon = Icons.AutoMirrored.Outlined.Send,
            title = pluralStringResource(
                Res.plurals.syncstatus_issue_failed_sends_plural,
                issue.count,
                issue.count,
            ),
            text = accountTitle,
            action = stringResource(Res.string.syncstatus_action_review),
        )

        SyncStatusState.Issue.Kind.PERMISSION -> syncStatusPermissionText(issue.permission)

        SyncStatusState.Issue.Kind.APP_UPDATE -> SyncStatusIssueText(
            icon = Icons.Outlined.NewReleases,
            title = stringResource(Res.string.update_available_title),
            text = stringResource(Res.string.update_available_version_text, issue.version.orEmpty()),
            action = stringResource(Res.string.syncstatus_action_update),
        )
    }
}

@Composable
private fun syncStatusPermissionText(
    permission: Permission?,
): SyncStatusIssueText {
    val action = stringResource(Res.string.syncstatus_action_allow)
    return if (permission == Permission.POST_NOTIFICATIONS) {
        SyncStatusIssueText(
            icon = Icons.Outlined.NotificationsOff,
            title = stringResource(Res.string.post_notifications_permission_banner_title),
            text = stringResource(Res.string.post_notifications_permission_banner_text),
            action = action,
        )
    } else if (permission == Permission.LOCAL_NETWORK) {
        SyncStatusIssueText(
            icon = Icons.Outlined.Lan,
            title = stringResource(Res.string.local_network_permission_banner_title),
            text = stringResource(Res.string.local_network_permission_banner_text),
            action = action,
        )
    } else {
        SyncStatusIssueText(
            icon = Icons.Outlined.Storage,
            title = stringResource(Res.string.pref_item_permission_write_external_storage_grant),
            text = stringResource(Res.string.pref_item_permission_write_external_storage_text),
            action = action,
        )
    }
}

@Composable
internal fun SyncStatusIssueItem(
    issue: SyncStatusState.Issue,
    shapeState: Int,
    modifier: Modifier = Modifier,
) {
    val text = syncStatusIssueText(issue)
    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = shapeState,
        // Only the action is clickable. Keep the message at full emphasis.
        enabled = true,
        leading = {
            Icon(
                modifier = Modifier.align(Alignment.Top),
                imageVector = text.icon,
                contentDescription = null,
                // Only the problems are colored, the suggestions
                // stay neutral.
                tint = if (issue.problem) {
                    MaterialTheme.colorScheme.error
                } else {
                    LocalContentColor.current
                        .combineAlpha(MediumEmphasisAlpha)
                },
            )
        },
        content = {
            SyncStatusIssueContent(text, issue.onClick)
        },
    )
}

@Composable
private fun SyncStatusIssueContent(
    text: SyncStatusIssueText,
    onClick: (() -> Unit)?,
) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Column {
                FlatItemTextContent(
                    title = { Text(text.title) },
                    text = text.text?.let { message -> { Text(message) } },
                )
            }
            if (onClick != null) {
                TextButton(onClick = onClick) {
                    Text(text.action)
                }
            }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val message = measurables.first()
        val action = measurables.getOrNull(1)?.measure(loose)
        val gap = 16.dp.roundToPx()
        val inlineWidth = constraints.maxWidth - (action?.width ?: 0) - gap
        // Keep the action beside the message only if the text gets at least
        // half the space and wrapping costs less height than a separate button.
        val inline = action != null && inlineWidth >= constraints.maxWidth / 2 &&
            message.minIntrinsicHeight(inlineWidth) < message.minIntrinsicHeight(constraints.maxWidth) + action.height
        val body = message.measure(if (inline) loose.copy(maxWidth = inlineWidth) else loose)
        if (inline) {
            val width = constraints.constrainWidth(body.width + gap + action.width)
            val height = constraints.constrainHeight(maxOf(body.height, action.height))
            layout(width, height) {
                body.placeRelative(0, (height - body.height) / 2)
                action.placeRelative(width - action.width, (height - action.height) / 2)
            }
        } else {
            val width = constraints.constrainWidth(maxOf(body.width, action?.width ?: 0))
            val height = constraints.constrainHeight(body.height + (action?.height ?: 0))
            layout(width, height) {
                body.placeRelative(0, 0)
                action?.placeRelative(0, body.height)
            }
        }
    }
}

@Composable
internal fun SyncStatusAccountItem(
    account: SyncStatusState.Account,
    shapeState: Int,
    modifier: Modifier = Modifier,
) {
    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = shapeState,
        leading = {
            Icon(
                imageVector = account.type.iconImageVector,
                contentDescription = null,
                tint = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
            )
        },
        content = {
            FlatItemTextContent(
                title = {
                    Text(
                        text = account.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                text = {
                    Text(
                        text = account.host,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        },
        trailing = {
            SyncStatusAccountStatus(
                account = account,
            )
        },
        onClick = account.onClick,
    )
}

@Composable
private fun SyncStatusAccountStatus(
    account: SyncStatusState.Account,
) {
    val text = when (account.status) {
        DSyncStatus.Account.Status.UP_TO_DATE -> account.lastSyncTimestamp
            ?.let { rememberLocalizedRelativeTime(it) }

        DSyncStatus.Account.Status.SYNCING -> stringResource(Res.string.syncstatus_status_syncing)
        DSyncStatus.Account.Status.SIGNED_OUT -> stringResource(Res.string.syncstatus_status_signed_out)
        DSyncStatus.Account.Status.FAILED -> stringResource(Res.string.syncstatus_status_failed)
    } ?: return
    val problem = account.status == DSyncStatus.Account.Status.SIGNED_OUT ||
            account.status == DSyncStatus.Account.Status.FAILED
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (problem) {
                MaterialTheme.colorScheme.error
            } else {
                LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha)
            },
        )
    }
}
