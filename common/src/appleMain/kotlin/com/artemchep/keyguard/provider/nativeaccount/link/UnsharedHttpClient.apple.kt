package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.service.http.KeyguardHttpUserAgent
import com.artemchep.keyguard.common.service.http.configureKeyguardHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlinx.serialization.json.Json

/**
 * A client on a URL session of its own, so on connections of its own, with neither the
 * shared cookie store nor the shared cache.
 */
internal actual fun unsharedHttpClient(json: Json): HttpClient = HttpClient(Darwin) {
    engine {
        configureSession {
            setHTTPCookieStorage(null)
            setHTTPShouldSetCookies(false)
            setURLCache(null)
        }
    }
    configureKeyguardHttpClient(
        json = json,
        userAgent = KeyguardHttpUserAgent.Curl,
    )
}
