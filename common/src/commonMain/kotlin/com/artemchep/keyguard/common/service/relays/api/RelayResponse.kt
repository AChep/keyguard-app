package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import io.ktor.client.call.body
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

internal const val MISSING_RELAY_ALIAS =
    "Email alias is missing from the response. Please report this to the developer."

internal fun JsonObject.requireRelayAlias(field: String): String =
    requireNotNull(this[field]?.jsonPrimitive?.content) { MISSING_RELAY_ALIAS }

internal suspend inline fun <reified T : JsonElement> HttpResponse.relayBodyOrNull(): T? =
    runCatchingNonFatal { body<T>() }.getOrNull()

internal inline fun HttpResponse.requireRelaySuccess(errorMessage: () -> String?) {
    require(status.isSuccess()) {
        errorMessage() ?: HttpStatusCode.fromValue(status.value).description
    }
}

internal suspend fun HttpResponse.relayJson(vararg errorFields: String): JsonObject {
    requireRelaySuccess {
        if (errorFields.isEmpty()) return@requireRelaySuccess null
        val result = relayBodyOrNull<JsonObject>()
        // A malformed first field falls back to the HTTP status, even if a later field is valid.
        errorFields.firstNotNullOfOrNull { result?.get(it) }.primitiveContentOrNull()
    }
    return body()
}

internal fun JsonObject?.successOrNull(): Boolean? = (this?.get("success") as? JsonPrimitive)?.booleanOrNull

internal fun JsonElement?.primitiveContentOrNull(): String? = (this as? JsonPrimitive)?.content

internal fun JsonElement?.nonBlankStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

internal fun JsonObject.firstPrimitiveContent(vararg fields: String): String? =
    fields.firstNotNullOfOrNull { this[it].primitiveContentOrNull() }

internal fun JsonObject.firstNonBlankString(vararg fields: String): String? =
    fields.firstNotNullOfOrNull { this[it].nonBlankStringOrNull() }
