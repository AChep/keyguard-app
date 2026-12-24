package com.artemchep.keyguard.feature.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSyncStatus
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
        SyncStatusState.Issue.Kind.SIGN_IN -> SyncStatusIssueText(
            icon = Icons.Outlined.Key,
            title = stringResource(Res.string.syncstatus_issue_sign_in_title, accountTitle),
            text = stringResource(Res.string.syncstatus_issue_sign_in_text),
            action = stringResource(Res.string.account_action_sign_in_title),
        )

        SyncStatusState.Issue.Kind.SYNC_FAILED -> SyncStatusIssueText(
            icon = Icons.Outlined.ErrorOutline,
            title = stringResource(Res.string.syncstatus_issue_sync_failed_title, accountTitle),
            text = issue.reason
                ?: stringResource(Res.string.syncstatus_issue_sync_failed_text),
            action = stringResource(Res.string.retry),
        )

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
    val onClick = issue.onClick
    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = shapeState,
        // The fix is the trailing button, so the row has no click of its
        // own; without this it would be drawn as disabled.
        enabled = true,
        leading = {
            Icon(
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
            FlatItemTextContent(
                title = {
                    Text(
                        text = text.title,
                    )
                },
                text = text.text?.let {
                    // composable
                    {
                        Text(
                            text = it,
                        )
                    }
                },
            )
        },
        trailing = if (onClick != null) {
            // composable
            {
                TextButton(
                    onClick = onClick,
                ) {
                    Text(
                        text = text.action,
                    )
                }
            }
        } else {
            null
        },
    )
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
