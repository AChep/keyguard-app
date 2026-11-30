package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*

/** This build has no Google OAuth client for the platform, or Google rejected it. */
class GoogleDriveUnavailableException(
    cause: Throwable? = null,
) : IllegalStateException("Google Drive is not available in this build.", cause),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_google_drive_unavailable)
}
