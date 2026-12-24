package com.artemchep.keyguard.common.service.browser

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink

/** A lost response can mean the address already exists. Keep the app's proxy and TLS settings,
 * but neither the shared Ktor retry plugin nor OkHttp's connection retries. */
internal fun browserAliasClient(client: OkHttpClient, serializer: Json): HttpClient = HttpClient(OkHttp) {
    engine {
        preconfigured = client
        config {
            retryOnConnectionFailure(false)
            addInterceptor { chain ->
                val request = chain.request()
                val body = request.body
                // Even with connection retries off, OkHttp may repeat a POST on 503 Retry-After 0.
                val once = if (body == null) request else request.newBuilder().method(
                    request.method,
                    OneShotBody(body),
                ).build()
                chain.proceed(once)
            }
        }
    }
    followRedirects = false
    install(ContentNegotiation) { register(ContentType.Application.Json, KotlinxSerializationConverter(serializer)) }
}

private class OneShotBody(private val body: RequestBody) : RequestBody() {
    override fun contentType() = body.contentType()
    override fun contentLength() = body.contentLength()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
}
