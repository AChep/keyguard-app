package com.artemchep.keyguard.common.service.relays.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal const val JMAP_CORE = "urn:ietf:params:jmap:core"
internal const val JMAP_CALL_ID = "0"

/** A JMAP request with a single call that creates [address] under the [createId] key. */
internal fun jmapCreateRequest(
    capabilities: List<String>,
    method: String,
    createId: String,
    address: JsonObject,
    accountId: String? = null,
): JsonObject = buildJsonObject {
    putJsonArray("using") {
        capabilities.forEach { add(it) }
    }
    putJsonArray("methodCalls") {
        addJsonArray {
            add(method)
            addJsonObject {
                if (accountId != null) put("accountId", accountId)
                putJsonObject("create") { put(createId, address) }
            }
            add(JMAP_CALL_ID)
        }
    }
}

/** Reads `field[createId]`, where the field is either `created` or `notCreated`. */
internal fun JsonObject?.jmapEntryOrNull(
    field: String,
    createId: String,
): JsonObject? = (this?.get(field) as? JsonObject)?.get(createId) as? JsonObject
