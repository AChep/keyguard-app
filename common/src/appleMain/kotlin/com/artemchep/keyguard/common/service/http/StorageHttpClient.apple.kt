package com.artemchep.keyguard.common.service.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin

// The session of the app's engine stores responses in the shared URLCache on
// disk, even though requests ignore cached data. Storage responses carry
// vault data, so they get a session without a cache.
@Suppress("UnusedParameter")
internal actual fun createStorageHttpClient(
    appHttpClient: HttpClient,
): HttpClient = HttpClient(Darwin) {
    followRedirects = false
    engine {
        configureSession {
            setURLCache(null)
        }
    }
}
