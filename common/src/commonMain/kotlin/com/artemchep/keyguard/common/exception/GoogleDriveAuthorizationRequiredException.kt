package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*

/**
 * Keyguard can not get an access token for a Google Drive account without
 * the user: the grant was revoked or expired, or it was issued to an OAuth
 * client of another platform.
 */
class GoogleDriveAuthorizationRequiredException(
    cause: Throwable? = null,
) : IllegalStateException("Google Drive needs the user to sign in again.", cause),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_google_drive_reauthorize)
}
