package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.exception.GoogleDrivePickerException
import com.artemchep.keyguard.common.exception.GoogleDriveUnavailableException
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.seedHex
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.feature.auth.oauth.serveLoopback
import kotlinx.coroutines.CompletableDeferred

/**
 * Google's file picker, which grants this app access to the file that the
 * user picks. The grant holds for every app client of the Google Cloud
 * project, so other devices can open the file without picking it.
 */
interface GoogleDrivePicker {
    /** Whether this build can show the picker. */
    val isAvailable: Boolean

    /**
     * Lets the user pick a file of the [account], and marks it as a KeePass
     * database of Keyguard, so that the lists of other devices show it.
     * Returns null when the user cancels. [launch] receives the page to
     * open, and a function that cancels the pick. [onOutcome] runs once the
     * page has reported how it ended, or the pick is cancelled; from then on
     * the pick needs no page, and can not be cancelled.
     */
    suspend fun pick(
        account: OAuthAccount,
        texts: GoogleDrivePickerTexts,
        onOutcome: () -> Unit,
        launch: suspend (url: String, cancel: () -> Unit) -> Unit,
    ): GoogleDriveLocation.File?
}

/** The Google Picker API key and Cloud project of a build. */
class GoogleDrivePickerConfig(
    /** A browser key of the Google Picker API. */
    val apiKey: String,
    /** The number of the Google Cloud project of the OAuth clients. */
    val appId: String,
) {
    companion object {
        /** Null when the build has no picker key or project. */
        fun of(apiKey: String, appId: String): GoogleDrivePickerConfig? =
            GoogleDrivePickerConfig(apiKey = apiKey, appId = appId)
                .takeIf { apiKey.isNotBlank() && appId.isNotBlank() }
    }
}

class GoogleDrivePickerImpl(
    private val authService: GoogleDriveAuthService,
    private val clientFactory: GoogleDriveClientFactory,
    private val cryptoGenerator: CryptoGenerator,
    private val config: GoogleDrivePickerConfig?,
) : GoogleDrivePicker {
    override val isAvailable: Boolean
        get() = config != null && authService.isAvailable

    override suspend fun pick(
        account: OAuthAccount,
        texts: GoogleDrivePickerTexts,
        onOutcome: () -> Unit,
        launch: suspend (url: String, cancel: () -> Unit) -> Unit,
    ): GoogleDriveLocation.File? {
        val config = config
            ?: throw GoogleDriveUnavailableException()
        val page = GoogleDrivePickerPage(
            accessToken = authService.accessToken(account),
            apiKey = config.apiKey,
            appId = config.appId,
            texts = texts,
        )
        // The page hands out an access token, once, so only the browser that
        // opens it may know its address.
        val secret = cryptoGenerator.seedHex(SECRET_BYTES)
        val outcome = CompletableDeferred<GoogleDrivePickerOutcome>()
        serveLoopback(
            isDone = { outcome.isCompleted },
            handler = googleDrivePickerHandler(secret, page),
            finish = { outcome.complete(it) },
            launch = { origin ->
                launch("$origin/$secret") { outcome.complete(GoogleDrivePickerOutcome.Cancelled) }
            },
        )
        val result = outcome.await()
        // The page is done; marking the file can not be cancelled.
        onOutcome()
        return when (result) {
            is GoogleDrivePickerOutcome.Picked -> markAsDatabase(account, result.fileId)
            GoogleDrivePickerOutcome.Cancelled -> null
            GoogleDrivePickerOutcome.Failed -> throw GoogleDrivePickerException()
        }
    }

    private suspend fun markAsDatabase(
        account: OAuthAccount,
        fileId: String,
    ): GoogleDriveLocation.File {
        val client = clientFactory.create(account)
        try {
            val file = client.updateFileProperties(
                fileId = fileId,
                appProperties = mapOf(
                    GoogleDriveKeyguardFiles.APP_PROPERTY to GoogleDriveKeyguardFiles.APP_PROPERTY_KEEPASS,
                ),
            )
            // Keyguard can not see the folder of a picked file.
            return GoogleDriveLocation.File(
                account = account,
                fileId = file.id,
                fileName = file.name,
                pathHint = file.name,
            )
        } finally {
            client.close()
        }
    }

    private companion object {
        const val SECRET_BYTES = 32
    }
}
