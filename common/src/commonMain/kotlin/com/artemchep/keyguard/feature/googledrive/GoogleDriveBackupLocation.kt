package com.artemchep.keyguard.feature.googledrive

import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig

/** The Google Drive settings that pick the folder of the backups. */
fun BackupStoreConfig.GoogleDrive.toSettingsRoute() = GoogleDriveSettingsRoute(
    args = GoogleDriveSettingsRoute.Args(
        account = account,
        folderName = folderName.orEmpty(),
        purpose = GoogleDriveSettingsRoute.Purpose.Folder,
    ),
)

fun GoogleDriveLocation.Folder.toBackupStoreConfig() = BackupStoreConfig.GoogleDrive(
    account = account,
    folderId = folderId,
    folderName = folderName,
)
