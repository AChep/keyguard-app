package com.artemchep.keyguard.feature.home.settings.backups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.backup.BackupRetention
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.backup.BackupStoreKind
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardChoice
import com.artemchep.keyguard.ui.wizard.WizardError
import com.artemchep.keyguard.ui.wizard.WizardInfo
import com.artemchep.keyguard.ui.wizard.WizardNote
import com.artemchep.keyguard.ui.wizard.WizardPasswordFields
import com.artemchep.keyguard.ui.wizard.WizardSummaryRow
import com.artemchep.keyguard.ui.wizard.WizardWarning
import com.artemchep.keyguard.ui.wizard.revealWizardMessage
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun BackupSetupDestination(state: AutomaticBackupsSetupState) {
    val store = state.data.config.store
    BackupDestinationChoices(
        selected = store.kind,
        kinds = state.data.storeKinds,
        onStoreKindChange = state.onStoreKindChange,
    )
    BackupDestinationLocation(store, state.onLocationClick)
    if (store is BackupStoreConfig.WebDav && !store.url.isNullOrEmpty() && !state.data.destinationValid) {
        WizardError(stringResource(Res.string.pref_item_automatic_backups_wizard_invalid_url_error))
    }
    if (store is BackupStoreConfig.S3 && !store.bucket.isNullOrEmpty() && !state.data.destinationValid) {
        WizardError(stringResource(Res.string.pref_item_automatic_backups_wizard_invalid_s3_error))
    }
}

@Composable
private fun BackupDestinationLocation(store: BackupStoreConfig, onClick: (() -> Unit)?) {
    val location = backupLocationText(store)
    val action = when (store) {
        is BackupStoreConfig.Local, is BackupStoreConfig.GoogleDrive ->
            Res.string.pref_item_automatic_backups_choose_folder_action
        is BackupStoreConfig.WebDav ->
            if (location == null) Res.string.webdav_settings_header_title else Res.string.edit
        is BackupStoreConfig.S3 ->
            if (location == null) Res.string.s3_settings_header_title else Res.string.edit
    }
    Column(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (location != null) {
            Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Text(
                    stringResource(Res.string.pref_item_automatic_backups_location_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Give long URLs a break before the host. Preserve the actual location for accessibility.
                val url = store is BackupStoreConfig.WebDav
                Text(
                    text = if (url) location.replace("://", "://\u200B").replace("@", "@\u200B") else location,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = location },
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.ContentOrLtr),
                )
            }
        }
        FilledTonalButton(enabled = onClick != null, onClick = { onClick?.invoke() }) {
            Text(stringResource(action))
        }
    }
}

@Composable
private fun BackupDestinationChoices(
    selected: BackupStoreKind,
    kinds: List<BackupStoreKind>,
    onStoreKindChange: (BackupStoreKind) -> Unit,
) {
    ItemGroup(
        modifier = Modifier
            .selectableGroup(),
    ) {
        kinds.forEach { kind ->
            item(kind) {
                WizardChoice(
                    title = stringResource(kind.titleRes),
                    icon = kind.icon,
                    selected = selected == kind,
                    onClick = { onStoreKindChange(kind) },
                )
            }
        }
    }
}

@Composable
internal fun BackupSetupProtection(state: AutomaticBackupsSetupState) {
    val hasPassword = state.password.text.isNotEmpty()
    WizardPasswordFields(
        password = state.password,
        passwordLabel = stringResource(Res.string.pref_item_automatic_backups_password_optional_label),
        confirmation = state.confirmationPassword.takeIf { hasPassword },
        confirmationLabel = stringResource(Res.string.pref_item_automatic_backups_wizard_confirm_password_label),
        onContinue = state.onContinue,
        clearButton = false,
    )
    if (hasPassword) {
        WizardNote(stringResource(Res.string.pref_item_automatic_backups_password_message))
    }
}

@Composable
internal fun BackupSetupContents(state: AutomaticBackupsSetupState) {
    val components = LocalSettingPaneComponents.current
    ItemGroup {
        item {
            components.KgSwitch(
                icon = Icons.Outlined.KeyguardAttachment,
                title = stringResource(Res.string.pref_item_automatic_backups_include_attachments_title),
                checked = state.data.config.includeAttachments,
                onCheckedChange = state.onIncludeAttachmentsChange,
            )
        }
        item {
            AutomaticBackupsRetentionRow(
                maxSnapshots = state.data.config.retention.maxSnapshots,
                onRetentionChange = state.onRetentionChange,
                components = components,
            )
        }
    }
    WizardNote(stringResource(Res.string.pref_item_automatic_backups_wizard_shared_retention))
}

@Composable
internal fun BackupSetupReview(state: AutomaticBackupsSetupState) {
    val config = state.data.config
    state.data.error?.let { WizardError(it) }
    BackupSetupRepositoryNotice(state)
    ItemGroup {
        item {
            WizardSummaryRow(
                icon = config.store.icon,
                title = stringResource(Res.string.pref_item_automatic_backups_location_title),
                value = backupLocationText(config.store),
            )
        }
        item {
            WizardSummaryRow(
                icon = Icons.Outlined.Password,
                warning = config.password == null,
                title = stringResource(Res.string.pref_item_automatic_backups_password_title),
                value = stringResource(
                    if (config.password != null) {
                        Res.string.pref_item_automatic_backups_password_set
                    } else {
                        Res.string.pref_item_automatic_backups_password_not_set
                    },
                ),
            )
        }
        item {
            WizardSummaryRow(
                icon = Icons.Outlined.KeyguardAttachment,
                title = stringResource(Res.string.pref_item_automatic_backups_include_attachments_title),
                value = stringResource(
                    if (config.includeAttachments) {
                        Res.string.pref_item_automatic_backups_include_attachments_enabled_summary
                    } else {
                        Res.string.pref_item_automatic_backups_include_attachments_disabled_summary
                    },
                ),
            )
        }
        item {
            WizardSummaryRow(
                icon = Icons.Outlined.History,
                title = stringResource(Res.string.pref_item_automatic_backups_retention_label),
                value = retentionSummary(config.retention.maxSnapshots),
            )
        }
    }
    WizardNote(stringResource(Res.string.pref_item_automatic_backups_wizard_exclusions))
}

@Composable
private fun retentionSummary(limit: Int) = if (limit == BackupRetention.NEVER_CLEAR_MAX_SNAPSHOTS) {
    stringResource(Res.string.pref_item_automatic_backups_retention_keep_all)
} else {
    pluralStringResource(Res.plurals.pref_item_automatic_backups_retention_keep_snapshot_count, limit, limit)
}

@Composable
private fun BackupSetupRepositoryNotice(state: AutomaticBackupsSetupState) {
    val review = state.data.review ?: return
    val text = when {
        review.repoId == null -> stringResource(Res.string.pref_item_automatic_backups_create_repository)
        review.latestSnapshot == null -> stringResource(Res.string.pref_item_automatic_backups_adopt_empty)
        else -> stringResource(
            Res.string.pref_item_automatic_backups_repository_summary,
            pluralStringResource(
                Res.plurals.pref_item_automatic_backups_repository_snapshots_plural,
                review.snapshotCount,
                review.snapshotCount,
            ),
            state.dateFormatter.formatDateTime(review.latestSnapshot),
        )
    }
    val modifier = Modifier.revealWizardMessage(text)
    val limit = state.data.config.retention.maxSnapshots
    if (review.snapshotCount > 0 && limit > BackupRetention.NEVER_CLEAR_MAX_SNAPSHOTS) {
        WizardWarning(
            message = stringResource(Res.string.pref_item_automatic_backups_adopt_retention_warning),
            detail = text,
            modifier = modifier,
        )
    } else {
        WizardInfo(text, modifier = modifier)
    }
}
