package com.artemchep.keyguard.util.s3

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import kotlin.time.Clock
import kotlin.time.Instant

internal val testS3Time = Instant.parse("2024-02-29T23:59:58Z")

internal fun testS3Config(
    endpoint: String = "https://example.com",
) = S3ClientConfig(
    endpoint = endpoint,
    bucket = "bucket",
    credentials = S3Credentials("test-access", "test-secret"),
)

/** Runs the [block] with a client; [maxListResponseChars] replaces its limit on a listing. */
internal suspend fun <T> withS3Client(
    config: S3ClientConfig = testS3Config(),
    configure: HttpClientConfig<*>.() -> Unit = {},
    maxListResponseChars: Int? = null,
    handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    block: suspend (KtorS3Client) -> T,
): T {
    val http = HttpClient(MockEngine(handler)) {
        followRedirects = false
        configure()
    }
    val clock = object : Clock {
        override fun now(): Instant = testS3Time
    }
    val client = when (maxListResponseChars) {
        null -> KtorS3Client(http, config, clock = clock)
        else -> KtorS3Client(http, config, closeHttpClient = false, clock, maxListResponseChars)
    }
    return try {
        block(client)
    } finally {
        client.close()
        http.close()
    }
}
