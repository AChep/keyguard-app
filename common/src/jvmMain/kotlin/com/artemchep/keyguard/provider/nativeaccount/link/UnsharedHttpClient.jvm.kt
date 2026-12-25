package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.service.http.KeyguardHttpUserAgent
import com.artemchep.keyguard.common.service.http.configureKeyguardHttpClient
import com.artemchep.keyguard.crypto.ssl.installPlatformTrustManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import java.util.concurrent.TimeUnit

/** The timeouts of the app's own OkHttp client. */
private const val TIMEOUT_SECONDS = 30L

/**
 * A client whose engine builds an OkHttp client of its own: a new connection pool and
 * dispatcher, and the platform's trust manager and timeouts, as the app's own client has.
 * Closing the client shuts them down.
 *
 * Ktor's engine builds each OkHttp client from one shared prototype, whose connection pool
 * every such client would share: the pool is set here, one for this client alone. The
 * prototype keeps no cookies and no cache; the dispatcher the engine makes new.
 */
internal actual fun unsharedHttpClient(json: Json): HttpClient = HttpClient(OkHttp) {
    val pool = ConnectionPool()
    engine {
        config {
            connectionPool(pool)
            installPlatformTrustManager()
            connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
    }
    configureKeyguardHttpClient(
        json = json,
        userAgent = KeyguardHttpUserAgent.Curl,
    )
}
