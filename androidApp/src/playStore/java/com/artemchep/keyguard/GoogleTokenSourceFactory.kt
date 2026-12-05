package com.artemchep.keyguard

import android.accounts.Account
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.IntentSender
import androidx.activity.result.ActivityResult
import com.artemchep.keyguard.android.util.await
import com.artemchep.keyguard.common.exception.GoogleDriveAuthorizationRequiredException
import com.artemchep.keyguard.common.exception.GoogleDriveSignInException
import com.artemchep.keyguard.common.exception.GoogleDriveUnavailableException
import com.artemchep.keyguard.common.service.googledrive.AndroidGoogleTokenSource
import com.artemchep.keyguard.common.service.googledrive.GoogleTokenSource
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import java.io.IOException

/** Signs in to Google Drive with Google Play services. */
internal fun createGoogleTokenSource(
    context: Context,
): GoogleTokenSource = PlayServicesTokenSource(context)

/**
 * Google Play services keeps the grant of the account, and issues access
 * tokens for its email. It matches the app to its OAuth client by the
 * package name and the signing certificate.
 */
private class PlayServicesTokenSource(
    context: Context,
) : AndroidGoogleTokenSource {
    private val client = Identity.getAuthorizationClient(context)

    override suspend fun authorize(
        loginHint: String?,
        selectAccount: Boolean,
        launch: suspend (IntentSender) -> ActivityResult,
    ): GoogleOAuthTokens? {
        val request = authorizationRequest(
            email = loginHint.takeUnless { selectAccount },
            selectAccount = selectAccount,
        )
        val result = client.authorize(request).awaitOrThrow()
        val pendingIntent = result.pendingIntent
            ?.takeIf { result.hasResolution() }
        val granted = if (pendingIntent != null) {
            askUser(pendingIntent, launch)
        } else {
            result
        }
        return granted?.toTokens()
    }

    /** Shows the consent screen. Returns null when the user closes it. */
    private suspend fun askUser(
        pendingIntent: PendingIntent,
        launch: suspend (IntentSender) -> ActivityResult,
    ): AuthorizationResult? {
        val activityResult = launch(pendingIntent.intentSender)
        if (activityResult.resultCode != Activity.RESULT_OK) {
            return null
        }
        return try {
            client.getAuthorizationResultFromIntent(activityResult.data)
        } catch (e: ApiException) {
            if (e.statusCode != CommonStatusCodes.CANCELED) {
                throw e.toGoogleDriveException()
            }
            null
        }
    }

    override suspend fun accessToken(
        email: String,
        rejectedToken: String?,
    ): GoogleOAuthTokens {
        if (rejectedToken != null) {
            // Otherwise Google Play services returns the same token again.
            val request = ClearTokenRequest.builder()
                .setToken(rejectedToken)
                .build()
            client.clearToken(request).awaitOrThrow()
        }
        val request = authorizationRequest(
            email = email,
            selectAccount = false,
        )
        val result = client.authorize(request).awaitOrThrow()
        // Only the user can allow the access again.
        if (result.hasResolution()) {
            throw GoogleDriveAuthorizationRequiredException()
        }
        return result.toTokens()
    }

    private fun authorizationRequest(
        email: String?,
        selectAccount: Boolean,
    ) = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(GoogleDrive.SCOPE_FILE)))
        .apply {
            if (email != null) {
                setAccount(Account(email, GOOGLE_ACCOUNT_TYPE))
            }
            if (selectAccount) {
                setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            }
        }
        .build()

    private companion object {
        private const val GOOGLE_ACCOUNT_TYPE = "com.google"
    }
}

private fun AuthorizationResult.toTokens(): GoogleOAuthTokens {
    val accessToken = accessToken
        ?: throw GoogleDriveSignInException()
    return GoogleOAuthTokens(
        accessToken = accessToken,
        // Google Play services does not say; the token cache guesses.
        expiresIn = null,
        refreshToken = null,
        scopes = grantedScopes.toSet(),
    )
}

private suspend fun <T> Task<T>.awaitOrThrow(): T = try {
    await()
} catch (e: ApiException) {
    throw e.toGoogleDriveException()
}

private fun ApiException.toGoogleDriveException(): Exception = when (statusCode) {
    // The OAuth client does not match the package name and the signing
    // certificate of this build.
    CommonStatusCodes.DEVELOPER_ERROR -> GoogleDriveUnavailableException(this)

    CommonStatusCodes.SIGN_IN_REQUIRED -> GoogleDriveAuthorizationRequiredException(this)

    CommonStatusCodes.NETWORK_ERROR,
    CommonStatusCodes.TIMEOUT,
    CommonStatusCodes.INTERNAL_ERROR,
    CommonStatusCodes.API_NOT_CONNECTED,
    -> IOException(this)

    else -> GoogleDriveSignInException(this)
}
