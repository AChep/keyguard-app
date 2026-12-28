package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.service.text.Base64Service
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType

internal fun HttpRequestBuilder.relayBasicAuth(
    base64: Base64Service,
    username: String,
    password: String,
) {
    val token = base64.encodeToString("$username:$password")
    header(HttpHeaders.Authorization, "Basic $token")
}

internal inline fun <reified T> HttpRequestBuilder.setRelayJsonBody(value: T) {
    contentType(ContentType.Application.Json)
    setBody(value)
}

// Let self-hosted relays handle redirects as failures without forwarding credentials.
internal fun HttpClient.relayClientWithoutRedirects(): HttpClient = config {
    followRedirects = false
    expectSuccess = false
}
