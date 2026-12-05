package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_google_drive_file_trashed

/** The file is in the trash of Google Drive, so Keyguard does not use it. */
class GoogleDriveFileTrashedException : IllegalStateException("The Google Drive file is in the trash."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_google_drive_file_trashed)
}
