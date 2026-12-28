package com.artemchep.keyguard.feature.home.settings.backups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Attachment
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.backup.BackupStoreKind
import com.artemchep.keyguard.feature.home.settings.KgSwitch
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.PasswordFlatTextField
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.verticalPaddingHalf
import com.artemchep.keyguard.ui.util.HorizontalDivider
import com.artemchep.keyguard.ui.wizard.WizardChoice
import com.artemchep.keyguard.ui.wizard.WizardSummaryRow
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
    HorizontalDivider(
        modifier = Modifier
            .padding(vertical = Dimens.verticalPadding),
    )
    val updatedOnLocationClick by rememberUpdatedState(state.onLocationClick)
    FilledTonalButton(
        modifier = Modifier
            .padding(horizontal = Dimens.horizontalPadding),
        onClick = {
            updatedOnLocationClick?.invoke()
        },
    ) {
        val text = stringResource(
            if (store is BackupStoreConfig.Local) {
                Res.string.pref_item_automatic_backups_choose_folder_action
            } else {
                store.kind.titleRes
            },
        )
        Text(text)
    }
    val location = backupLocationText(store)
    if (location != null) {
        Text(
            modifier = Modifier
                .padding(horizontal = Dimens.textHorizontalPadding),
            text = location,
        )
    }
    if (store is BackupStoreConfig.WebDav && !store.url.isNullOrEmpty() && !state.data.destinationValid) {
        FlatSimpleNote(
            modifier = Modifier
                .padding(top = Dimens.verticalPadding),
            type = SimpleNote.Type.WARNING,
            text = stringResource(Res.string.pref_item_automatic_backups_wizard_invalid_url_error),
        )
    }
    if (store is BackupStoreConfig.S3 && !store.bucket.isNullOrEmpty() && !state.data.destinationValid) {
        FlatSimpleNote(
            modifier = Modifier
                .padding(top = Dimens.verticalPadding),
            type = SimpleNote.Type.WARNING,
            text = stringResource(Res.string.pref_item_automatic_backups_wizard_invalid_s3_error),
        )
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
    val focusManager = LocalFocusManager.current
    val hasPassword = state.password.text.isNotEmpty()
    val confirmationFocus = remember { FocusRequester() }
    val updatedOnContinue by rememberUpdatedState(state.onContinue)
    Column(
        verticalArrangement = Arrangement.spacedBy(Dimens.verticalPaddingHalf),
    ) {
        PasswordFlatTextField(
            modifier = Modifier
                .padding(horizontal = Dimens.fieldHorizontalPadding),
            value = state.password,
            label = stringResource(Res.string.pref_item_automatic_backups_password_optional_label),
            shapeState = if (hasPassword) ShapeState.START else ShapeState.ALL,
            clearButton = false,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = {
                    // Skips the visibility toggle of the password.
                    val moved = hasPassword && confirmationFocus.requestFocus()
                    if (!moved) focusManager.moveFocus(FocusDirection.Next)
                },
            ),
        )
        if (hasPassword) {
            PasswordFlatTextField(
                modifier = Modifier
                    .padding(horizontal = Dimens.fieldHorizontalPadding),
                fieldModifier = Modifier
                    .focusRequester(confirmationFocus),
                value = state.confirmationPassword,
                label = stringResource(Res.string.pref_item_automatic_backups_wizard_confirm_password_label),
                shapeState = ShapeState.END,
                clearButton = false,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        focusManager.clearFocus()
                        updatedOnContinue?.invoke()
                    },
                ),
            )
        }
    }
    if (hasPassword) {
        BackupSetupNote(stringResource(Res.string.pref_item_automatic_backups_password_message))
    }
}

@Composable
private fun BackupSetupNote(text: String) {
    Text(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun BackupSetupContents(state: AutomaticBackupsSetupState) {
    val components = LocalSettingPaneComponents.current
    ItemGroup {
        item {
            components.KgSwitch(
                icon = Icons.Outlined.Attachment,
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
    BackupSetupNote(stringResource(Res.string.pref_item_automatic_backups_wizard_shared_retention))
}

@Composable
internal fun BackupSetupReview(state: AutomaticBackupsSetupState) {
    val config = state.data.config
    Column(
        modifier = Modifier
            .padding(horizontal = Dimens.textHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WizardSummaryRow(
            icon = config.store.icon,
            title = stringResource(Res.string.pref_item_automatic_backups_location_title),
            value = backupLocationText(config.store),
        )
        WizardSummaryRow(
            icon = Icons.Outlined.Password,
            title = stringResource(Res.string.pref_item_automatic_backups_password_title),
            value = stringResource(
                if (config.password != null) {
                    Res.string.pref_item_automatic_backups_password_set
                } else {
                    Res.string.pref_item_automatic_backups_password_not_set
                },
            ),
        )
        WizardSummaryRow(
            icon = Icons.Outlined.AttachFile,
            title = stringResource(Res.string.pref_item_automatic_backups_include_attachments_title),
            value = stringResource(
                if (config.includeAttachments) {
                    Res.string.pref_item_automatic_backups_include_attachments_enabled_summary
                } else {
                    Res.string.pref_item_automatic_backups_include_attachments_disabled_summary
                },
            ),
        )
        WizardSummaryRow(
            icon = Icons.Outlined.History,
            title = stringResource(Res.string.pref_item_automatic_backups_retention_title),
            value = retentionText(config.retention.maxSnapshots),
        )
    }
    BackupSetupNote(stringResource(Res.string.pref_item_automatic_backups_wizard_exclusions))
    state.data.review?.let { review ->
        val text = when {
            review.repoId == null -> stringResource(Res.string.pref_item_automatic_backups_create_repository)
            review.latestSnapshot == null -> stringResource(Res.string.pref_item_automatic_backups_adopt_empty)
            else -> pluralStringResource(
                Res.plurals.pref_item_automatic_backups_adopt_repository,
                review.snapshotCount,
                review.snapshotCount,
                state.dateFormatter.formatDateTime(review.latestSnapshot),
            )
        }
        FlatSimpleNote(type = SimpleNote.Type.WARNING, text = text)
    }
    state.data.error?.let { error ->
        FlatSimpleNote(type = SimpleNote.Type.ERROR, text = error)
    }
}
