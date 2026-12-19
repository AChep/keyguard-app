package com.artemchep.keyguard.provider.bitwarden.api.builder

import com.artemchep.keyguard.common.exception.HttpException
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.platform.recordException
import com.artemchep.keyguard.platform.recordLog
import com.artemchep.keyguard.provider.bitwarden.entity.ErrorEntity
import com.artemchep.keyguard.provider.bitwarden.entity.toException
import io.ktor.client.call.body
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.firstOrNull
import kotlin.collections.forEach
import kotlin.collections.mutableListOf
import kotlin.collections.mutableMapOf
import kotlin.collections.plusAssign
import kotlin.collections.set

suspend inline fun <reified T : Any> HttpResponse.bodyOrApiException(): T = kotlin.run {
    logCrashlyticsRoute()

    val response = this
    val b = this.body<HttpResponse>()
    val newStatus = HttpStatusCode.fromValue(status.value)
    if (!newStatus.isSuccess()) {
        val statusException =
            HttpException(
                statusCode = newStatus,
                m = newStatus.description,
                e = null,
                route = response.call.attributes.getOrNull(routeAttribute),
            )
        throw response.buildApiException(
            body = b,
            status = newStatus,
            exception = statusException,
        )
    }
    // No need to parse a response if we want
    // unit type back.
    if (Unit is T) {
        return@run Unit
    }
    try {
        b.body<T>()
    } catch (e: Exception) {
        e.throwIfFatalOrCancellation()
        throw response.buildApiException(
            body = b,
            status = newStatus,
            exception = e,
        )
    }
}

@PublishedApi
internal suspend fun HttpResponse.buildApiException(
    body: HttpResponse,
    status: HttpStatusCode,
    exception: Exception,
): Exception =
    try {
        body.body<ErrorEntity>()
            .toException(
                exception = exception,
                code = status,
                route = call.attributes.getOrNull(routeAttribute),
            )
    } catch (f: Exception) {
        f.throwIfFatalOrCancellation()
        if (f !== exception) {
            exception.addSuppressed(f)
        }

        // Try to parse an unknown exception, it might still contain
        // the message content.
        val json = runCatchingNonFatal {
            body.body<JsonObject>()
        }.getOrNull()
            ?: run {
                // This might happen if a user miss-types a server URL, so we
                // instead get default HTML template saying that this page
                // can not be found.
                if (status != HttpStatusCode.NotFound) {
                    val loggedException =
                        RuntimeException("Failed request: body is not a JSON!")
                    recordException(loggedException)
                }
                // Generic exception
                throw HttpException(
                    statusCode = status,
                    m = status.description,
                    e = exception,
                    route = call.attributes.getOrNull(routeAttribute),
                )
            }

        val responseBodySanitizedJson = Json.encodeToString(json.sanitize())
        println("Sanitized response JSON:")
        println(responseBodySanitizedJson)

        val message = json.tryGetErrorMessageBitwardenApi()
            ?: json.tryGetErrorMessageCloudflareApi()
        if (
            message == null ||
            // This response is expected when we have to
            // refresh the access token, no need to log it.
            status != HttpStatusCode.Unauthorized
        ) {
            // Submit the exception as is, it doesn't contain any sensitive info in it:
            //
            // kotlinx.serialization.MissingFieldException: Field 'HaHa' is required for type
            // with serial name 'com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity',
            // but it was missing at path: $.Ciphers[0]
            if (exception is SerializationException) {
                recordException(exception)
            } else {
                // hostname and query might be sensitive, ignore that
                val path = request.url.encodedPath
                val method = request.method.value
                val loggedException =
                    RuntimeException("Failed ${method}:${path} request! Body: $responseBodySanitizedJson")
                recordException(loggedException)
            }
        }
        HttpException(
            statusCode = status,
            m = message
                ?: status.takeUnless { it.isSuccess() }?.description
                ?: exception.message,
            e = exception,
            route = call.attributes.getOrNull(routeAttribute),
        )
    }

fun HttpResponse.logCrashlyticsRoute() {
    val route = this.call.attributes.getOrNull(routeAttribute)
        ?: "route-unknown"
    recordLog("${status.value} @ $route")
}

fun JsonObject.tryGetErrorMessageBitwardenApi(): String? {
    val error = getIgnoreCase("error") as? JsonObject
    val nestedDescription =
        (error?.getIgnoreCase("description") as? JsonPrimitive)
            ?.contentOrNull
    val topLevelMessage =
        (getIgnoreCase("message") as? JsonPrimitive)
            ?.contentOrNull
    val errorModel = getIgnoreCase("errorModel") as? JsonObject
    val errorModelMessage =
        (errorModel?.getIgnoreCase("message") as? JsonPrimitive)
            ?.contentOrNull
    return nestedDescription
        ?: topLevelMessage
        ?: errorModelMessage
}

fun JsonObject.tryGetErrorMessageCloudflareApi(): String? {
    val message = getIgnoreCase("message") as? JsonPrimitive
        ?: return null
    return message.contentOrNull
}

private fun JsonObject.getIgnoreCase(key: String) = keys
    .firstOrNull { k ->
        k.equals(key, ignoreCase = true)
    }
    ?.let { this[it] }

/**
 * Sanitize all the primitives from the json object,
 * making the response safe to be send to the crashlytics.
 */
fun JsonElement.sanitize(): JsonElement = when (this) {
    is JsonObject -> {
        val map = mutableMapOf<String, JsonElement>()
        entries.forEach { (key, child) ->
            val sanitizedChild = child.sanitize()
            map[key] = sanitizedChild
        }
        JsonObject(map)
    }

    is JsonArray -> {
        val list = mutableListOf<JsonElement>()
        forEach { child ->
            val sanitizedChild = child.sanitize()
            list += sanitizedChild
        }
        JsonArray(list)
    }

    is JsonNull -> this

    is JsonPrimitive -> {
        val value = when {
            isString -> "string"
            booleanOrNull != null -> "bool"
            doubleOrNull != null -> "number"
            else -> "other"
        }
        JsonPrimitive(value)
    }
}
