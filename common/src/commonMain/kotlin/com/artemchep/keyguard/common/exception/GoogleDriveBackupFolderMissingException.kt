package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_google_drive_backup_folder_missing

/** The backup folder was deleted from Google Drive, or is in its trash. */
class GoogleDriveBackupFolderMissingException :
    IllegalStateException("The Google Drive backup folder is missing."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_google_drive_backup_folder_missing)
}
