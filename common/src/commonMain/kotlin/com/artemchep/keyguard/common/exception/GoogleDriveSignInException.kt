package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*

/** A Google sign-in failed: Google reported an error, or rejected the code. */
class GoogleDriveSignInException(
    cause: Throwable? = null,
) : IllegalStateException("Google sign-in failed.", cause),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_google_drive_sign_in_failed)
}
