package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.feature.entryicon.EntryImageView
import com.artemchep.keyguard.feature.entryicon.rememberEntryImageBitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MarkEmailUnread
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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.service.permission.Permission
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeSyncPeersText
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.EndOrBelowLayout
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
        SyncStatusState.Issue.Kind.SYNC_FAILED -> syncStatusFailureText(issue, accountTitle)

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

        SyncStatusState.Issue.Kind.VAULT_INVITATIONS -> SyncStatusIssueText(
            icon = Icons.Outlined.MarkEmailUnread,
            title = stringResource(Res.string.linked_vault_title),
            text = null,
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
private fun syncStatusFailureText(
    issue: SyncStatusState.Issue,
    accountTitle: String,
): SyncStatusIssueText =
    if (issue.recovery == SyncRecovery.SIGN_IN) {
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
    modifier: Modifier = Modifier,
) {
    val text = syncStatusIssueText(issue)
    FlatItemLayoutExpressive(
        modifier = modifier,
        // Only the action is clickable. Keep the message at full emphasis.
        enabled = true,
        leading = {
            Icon(
                modifier = Modifier.align(if (text.text == null) Alignment.CenterVertically else Alignment.Top),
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
    EndOrBelowLayout(
        end = {
            if (onClick != null) {
                TextButton(onClick = onClick) {
                    Text(text.action)
                }
            }
        },
    ) {
        FlatItemTextContent(
            title = { Text(text.title) },
            text = text.text?.let { message -> { Text(message) } },
        )
    }
}

/**
 * @param expanded whether the list of the account's devices, if it has one, is open.
 * @param onMove called as the list starts and ends to open or close, which moves what is under it.
 */
@Composable
internal fun SyncStatusAccountItem(
    account: SyncStatusState.Account,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    onToggle: () -> Unit = {},
    onMove: (moving: Boolean) -> Unit = {},
) {
    val native = account.native
    if (native != null && native.devices.isNotEmpty()) {
        SyncStatusExpandableAccountItem(
            modifier = modifier,
            account = account,
            native = native,
            expanded = expanded,
            onToggle = onToggle,
            onMove = onMove,
        )
        return
    }
    FlatItemLayoutExpressive(
        modifier = modifier,
        leading = {
            SyncStatusAccountIcon(account)
        },
        content = {
            SyncStatusAccountText(account)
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
internal fun SyncStatusAccountIcon(
    account: SyncStatusState.Account,
) {
    val bitmap = account.accountIcons.effective?.let { rememberEntryImageBitmap(it) }
    if (bitmap != null) {
        EntryImageView(bitmap, Modifier.size(24.dp).clip(CircleShape))
        return
    }
    Icon(
        imageVector = account.type.iconImageVector,
        contentDescription = null,
        tint = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha),
    )
}

@Composable
internal fun ColumnScope.SyncStatusAccountText(
    account: SyncStatusState.Account,
    extraLines: Int = 0,
) {
    FlatItemTextContent(
        title = {
            Text(
                text = account.title,
                maxLines = 1 + extraLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            val native = account.native
            Text(
                text = native?.let { nativeSyncPeersText(it.text, it.lastExchangeAt) } ?: account.host,
                style = LocalTextStyle.current.withContentDirection(),
                // A sentence, with the time or the device at its end.
                maxLines = (if (native != null) 3 else 1) + extraLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
internal fun SyncStatusAccountStatus(
    account: SyncStatusState.Account,
) {
    val text = when (account.status) {
        DSyncStatus.Account.Status.UP_TO_DATE -> account.native?.title
            ?: account.lastSyncTimestamp?.let { rememberLocalizedRelativeTime(it) }

        // The local waiting state is the account's second line, including the item count.
        DSyncStatus.Account.Status.WAITING,
        DSyncStatus.Account.Status.DEVICE_ATTENTION,
        DSyncStatus.Account.Status.CHECKING,
        DSyncStatus.Account.Status.UNAVAILABLE,
        -> null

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
