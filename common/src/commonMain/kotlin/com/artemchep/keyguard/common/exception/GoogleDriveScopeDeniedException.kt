package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*

/** The user signed in but did not allow access to Google Drive. */
class GoogleDriveScopeDeniedException :
    IllegalStateException("The user did not grant access to Google Drive."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_google_drive_scope_denied)
}
