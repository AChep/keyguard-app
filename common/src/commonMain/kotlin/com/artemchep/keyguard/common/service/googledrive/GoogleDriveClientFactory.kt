package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.service.http.StorageHttpClient
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveClientConfig
import com.artemchep.keyguard.util.googledrive.GoogleDriveUser
import com.artemchep.keyguard.util.googledrive.KtorGoogleDriveClient
import io.ktor.client.HttpClient

fun interface GoogleDriveClientFactory {
    /** Creates a client that gets its access tokens for the [account]. */
    suspend fun create(
        account: OAuthAccount,
    ): GoogleDriveClient
}

class KtorGoogleDriveClientFactory(
    private val httpClient: StorageHttpClient,
    private val authService: GoogleDriveAuthService,
) : GoogleDriveClientFactory {
    override suspend fun create(
        account: OAuthAccount,
    ): GoogleDriveClient = KtorGoogleDriveClient(
        httpClient = httpClient.client,
        config = GoogleDriveClientConfig(
            accessTokenProvider = { forceRefresh ->
                authService.accessToken(account, forceRefresh)
            },
        ),
    )
}

/** Identifies the user of a fresh access token, before an account exists. */
internal suspend fun identifyGoogleDriveUser(
    httpClient: HttpClient,
    accessToken: String,
): GoogleDriveUser = KtorGoogleDriveClient(
    httpClient = httpClient,
    config = GoogleDriveClientConfig(
        accessTokenProvider = { accessToken },
    ),
).about()
