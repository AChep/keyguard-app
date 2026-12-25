package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

// Reading the fields of a trace's JSON objects. A field at its default is left out of a trace;
// one a reader needs and that is absent fails the replay.

/** An id as a trace writes it: eight hexadecimal digits. */
fun traceId(text: String): Id = Id.parseHex(text)

fun JsonObject.string(key: String): String =
    requireNotNull(present(key)) { "The object has no '$key'" }.jsonPrimitive.content

fun JsonObject.int(key: String): Int = string(key).toInt()

/** A flag, false where the trace leaves it out. */
fun JsonObject.flag(key: String): Boolean = present(key)?.jsonPrimitive?.boolean ?: false

fun JsonObject.isPresent(key: String): Boolean = present(key) != null

fun JsonObject.intList(key: String): List<Int>? = present(key)?.jsonArray?.map { it.jsonPrimitive.int }

fun JsonObject.id(key: String): Id = traceId(string(key))

fun JsonObject.idOrNull(key: String): Id? = present(key)?.let { traceId(it.jsonPrimitive.content) }

fun JsonObject.ids(key: String): Set<Id> = idSet(get(key))

fun idSet(element: JsonElement?): Set<Id> =
    element?.jsonArray?.map { traceId(it.jsonPrimitive.content) }?.toSet().orEmpty()

internal fun JsonObject.present(key: String): JsonElement? = get(key)?.takeUnless { it is JsonNull }
