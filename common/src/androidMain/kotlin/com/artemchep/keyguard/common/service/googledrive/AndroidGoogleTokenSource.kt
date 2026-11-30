package com.artemchep.keyguard.common.service.googledrive

import android.content.IntentSender
import androidx.activity.result.ActivityResult
import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens

/**
 * A [GoogleTokenSource.Platform] that asks the user in an activity of the
 * platform, such as the consent screen of Google Play services.
 */
interface AndroidGoogleTokenSource : GoogleTokenSource.Platform {
    /**
     * Asks for access to Google Drive. [launch] shows an activity that asks
     * the user, and returns its result. Returns null when the user closes
     * it. [loginHint] preselects an account; [selectAccount] shows the
     * account chooser.
     */
    suspend fun authorize(
        loginHint: String?,
        selectAccount: Boolean,
        launch: suspend (IntentSender) -> ActivityResult,
    ): GoogleOAuthTokens?
}
