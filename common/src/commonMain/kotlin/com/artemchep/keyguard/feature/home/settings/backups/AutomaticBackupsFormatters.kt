package com.artemchep.keyguard.feature.home.settings.backups

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddToDrive
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.service.backup.BackupRetention
import com.artemchep.keyguard.common.service.backup.BackupStep
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.common.service.backup.BackupStoreKind
import com.artemchep.keyguard.feature.s3.locationUriOrNull
import com.artemchep.keyguard.feature.s3.s3EndpointHostOrNull
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun retentionText(
    snapshots: Int,
): String = if (snapshots == BackupRetention.NEVER_CLEAR_MAX_SNAPSHOTS) {
    stringResource(Res.string.pref_item_automatic_backups_retention_never_clear_value)
} else {
    stringResource(
        Res.string.pref_item_automatic_backups_retention_value,
        snapshots,
    )
}

internal fun BackupStep.titleRes(): StringResource = when (this) {
    BackupStep.Preparing -> Res.string.backup_step_preparing
    BackupStep.OpeningRepository -> Res.string.backup_step_opening_repository
    BackupStep.UpgradingEncryption -> Res.string.backup_step_upgrading_encryption
    BackupStep.ExportingVault -> Res.string.backup_step_exporting_vault
    BackupStep.ScanningAttachments -> Res.string.backup_step_scanning_attachments
    BackupStep.BackingUpAttachments -> Res.string.backup_step_backing_up_attachments
    BackupStep.WritingIndex -> Res.string.backup_step_writing_index
    BackupStep.WritingSnapshot -> Res.string.backup_step_writing_snapshot
    BackupStep.ApplyingRetention -> Res.string.backup_step_applying_retention
}

@Composable
internal fun backupLocationText(
    store: BackupStoreConfig,
): String? = when (store) {
    is BackupStoreConfig.Local -> store.path
        ?.takeIf { it.isNotBlank() }

    is BackupStoreConfig.WebDav -> store.url
        ?.takeIf { it.isNotBlank() }

    is BackupStoreConfig.S3 -> store.locationUriOrNull()
        ?.let { uri ->
            val host = s3EndpointHostOrNull(store.endpoint)
                ?: return@let uri
            stringResource(Res.string.s3_location_summary, "\u2066$uri\u2069", "\u2066$host\u2069")
        }

    is BackupStoreConfig.GoogleDrive -> store.folderName
        ?.takeIf { store.isConfigured }
        ?.let { folder ->
            val account = store.account?.email
                ?: return@let folder
            stringResource(Res.string.google_drive_location_summary, folder, "\u2066$account\u2069")
        }
}

internal val BackupStoreConfig.icon: ImageVector
    get() = kind.icon

internal val BackupStoreKind.icon: ImageVector
    get() = when (this) {
        BackupStoreKind.Local -> Icons.Outlined.Folder
        BackupStoreKind.WebDav -> Icons.Outlined.Cloud
        BackupStoreKind.S3 -> Icons.Outlined.Inventory2
        BackupStoreKind.GoogleDrive -> Icons.Outlined.AddToDrive
    }

internal val BackupStoreKind.titleRes: StringResource
    get() = when (this) {
        BackupStoreKind.Local -> Res.string.pref_item_automatic_backups_local_folder_title
        BackupStoreKind.WebDav -> Res.string.pref_item_automatic_backups_webdav_server_title
        BackupStoreKind.S3 -> Res.string.pref_item_automatic_backups_s3_title
        BackupStoreKind.GoogleDrive -> Res.string.pref_item_automatic_backups_google_drive_title
    }
