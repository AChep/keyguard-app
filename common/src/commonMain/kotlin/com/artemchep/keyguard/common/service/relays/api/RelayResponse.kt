package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import io.ktor.client.call.body
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

internal suspend fun HttpResponse.requireRelaySuccess(vararg errorFields: String) {
    require(status.isSuccess()) {
        runCatchingNonFatal {
            val result = body<JsonObject>()
            errorFields.firstNotNullOfOrNull { result[it]?.jsonPrimitive?.content }
        }.getOrNull() ?: HttpStatusCode.fromValue(status.value).description
    }
}
