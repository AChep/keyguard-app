package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// A value of a part is the JSON text of what its path points to. The
// protocol does not read a value: these functions parse and compare it as JSON, and never
// print it.

/** The parser of values: its exceptions never quote the input, which may be a secret. */
@OptIn(ExperimentalSerializationApi::class)
private val json = Json {
    exceptionsWithDebugInfo = false
}

/** A number as JSON's grammar writes it (RFC 8259, section 6). */
private val JSON_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

/**
 * [text] as JSON, or null where it is not. The library reads a bare word such as `None` as a
 * literal: a tree that holds a literal other than a string, `true`, `false`, `null` or a number
 * by JSON's grammar is not JSON, so a value that does not read is never taken for one that
 * does. No exception of the library leaves here: its message can quote
 * the input.
 */
fun parseJson(text: String): JsonElement? {
    val element = try {
        json.parseToJsonElement(text)
    } catch (_: IllegalArgumentException) {
        // A SerializationException is one.
        return null
    }
    return element.takeIf(::isStrictJson)
}

/** `true` if every literal of [element] is JSON's: walked with a stack of its own, at any depth. */
private fun isStrictJson(element: JsonElement): Boolean {
    val stack = mutableListOf(element)
    while (stack.isNotEmpty()) {
        when (val here = stack.removeAt(stack.lastIndex)) {
            is JsonObject -> stack.addAll(here.values)
            is JsonArray -> stack.addAll(here)
            is JsonNull -> Unit
            is JsonPrimitive -> if (!here.isString && !isJsonLiteral(here.content)) return false
        }
    }
    return true
}

private fun isJsonLiteral(content: String): Boolean =
    content == "true" || content == "false" || JSON_NUMBER.matches(content)

/** The JSON text of [element]. */
internal fun jsonText(element: JsonElement): String = json.encodeToString(JsonElement.serializer(), element)

/**
 * `true` if [a] and [b] are the same JSON (It compares two values as JSON, not as bytes):
 * objects by their members whatever their order, arrays element by element, strings by their
 * text, numbers by the number they write, so `1`, `1.0` and `1e0` are one. Text that is not
 * JSON equals only the same text.
 */
fun sameJson(
    a: String,
    b: String,
): Boolean {
    val left = parseJson(a)
    val right = parseJson(b)
    return if (left == null || right == null) a == b else sameJson(left, right)
}

/** `true` if [a] and [b] are the same JSON, see the other [sameJson]. */
fun sameJson(
    a: JsonElement,
    b: JsonElement,
): Boolean = when {
    a is JsonObject && b is JsonObject ->
        a.keys == b.keys && a.all { (name, value) -> sameJson(value, b.getValue(name)) }

    a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }

    a is JsonPrimitive && b is JsonPrimitive -> samePrimitive(a, b)

    else -> false
}

/** Strings are compared first, as text: a string, which may be a secret, never reaches the number parser. */
private fun samePrimitive(
    a: JsonPrimitive,
    b: JsonPrimitive,
): Boolean = when {
    a is JsonNull || b is JsonNull -> a is JsonNull && b is JsonNull
    a.isString || b.isString -> a.isString && b.isString && a.content == b.content
    a.content == b.content -> true
    else -> sameNumber(a, b)
}

/** Two literals that are not strings, by the number they write. */
private fun sameNumber(
    a: JsonPrimitive,
    b: JsonPrimitive,
): Boolean {
    val longs = a.longOrNull to b.longOrNull
    if (longs.first != null && longs.second != null) return longs.first == longs.second
    val doubles = a.doubleOrNull to b.doubleOrNull
    return doubles.first != null && doubles.first == doubles.second
}

/** The value at [segments] of [body], where every member on the way is an object; null where there is none. */
internal fun JsonObject.at(segments: List<String>): JsonElement? {
    var here: JsonElement = this
    for (segment in segments) {
        here = (here as? JsonObject)?.get(segment) ?: return null
    }
    return here
}

/**
 * The object that holds each value of [values] at its segments. Two values never stand at
 * one member, nor one inside another: the layouts have no such parts.
 */
internal fun objectOf(values: List<Pair<List<String>, JsonElement>>): JsonObject = JsonObject(
    values
        .groupBy({ it.first.first() }, { it.first.drop(1) to it.second })
        .mapValues { (_, inside) ->
            inside.singleOrNull()?.takeIf { it.first.isEmpty() }?.second ?: objectOf(inside)
        },
)

/** Compares two texts as the bytes of their UTF-8, which is how two ids compare. */
internal val Utf8Order: Comparator<String> = Comparator { a, b ->
    val left = a.encodeToByteArray()
    val right = b.encodeToByteArray()
    val index = left.indices.firstOrNull { it < right.size && left[it] != right[it] }
    when {
        index != null -> left[index].toUByte().compareTo(right[index].toUByte())
        else -> left.size.compareTo(right.size)
    }
}
