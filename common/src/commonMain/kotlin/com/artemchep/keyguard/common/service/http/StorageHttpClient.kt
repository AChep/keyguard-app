package com.artemchep.keyguard.common.service.http

import io.ktor.client.HttpClient

/**
 * The HTTP client of remote storage requests, such as S3 and Google Drive.
 * It runs on the engine of the app's client, where that engine does not
 * cache responses, but without the app client's plugins: they cache
 * responses, follow redirects, retry requests and send the Bitwarden user
 * agent.
 */
class StorageHttpClient(
    appHttpClient: HttpClient,
) {
    val client: HttpClient by lazy {
        createStorageHttpClient(appHttpClient)
    }
}

internal expect fun createStorageHttpClient(
    appHttpClient: HttpClient,
): HttpClient
