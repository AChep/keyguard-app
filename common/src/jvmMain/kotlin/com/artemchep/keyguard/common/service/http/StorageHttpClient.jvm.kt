package com.artemchep.keyguard.common.service.http

import io.ktor.client.HttpClient

internal actual fun createStorageHttpClient(
    appHttpClient: HttpClient,
): HttpClient = HttpClient(appHttpClient.engine) {
    followRedirects = false
}
