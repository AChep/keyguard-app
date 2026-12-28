package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The value to write over [held], the value the account holds at a part, where [read] is
 * [held] as this build reads it (decoded by its model and encoded again) and the writer made
 * [made]. A member that the writer's code does not hold, or that this build does not know,
 * stays, at every depth:
 *
 * - where [made] is [read] as JSON, [held] stays as it is;
 * - where all three are objects, member by member: one in [made] is written over the same
 *   way, one in [read] and not in [made] is taken out, and one in neither, which this build
 *   does not know, stays;
 * - where all three are arrays and [shape] gives the array a key ([Shape.List.key]), element
 *   by element, see [writeElementsOver];
 * - anything else, an array without a key or a primitive that differs, is [made]'s.
 *
 * Where [held] or [read] is absent or not JSON, [made] as it is. Whether a change of some
 * members may be written where the device cannot read [held] is the caller's to decide.
 *
 * @param shape the shape of the value at the part, which says which
 * arrays inside it have a key. Null, the default, gives no array one: each is [made]'s whole.
 */
fun writeOver(
    held: String?,
    read: String?,
    made: String,
    shape: Shape? = null,
): String {
    val new = parseJson(made)
    val old = held?.let(::parseJson)
    val reading = read?.let(::parseJson)
    return if (new == null || old == null || reading == null) made else jsonText(writeOver(old, reading, new, shape))
}

private fun writeOver(
    held: JsonElement?,
    read: JsonElement?,
    made: JsonElement,
    shape: Shape?,
): JsonElement = when {
    held == null || read == null -> made

    sameJson(made, read) -> held

    held is JsonObject && read is JsonObject && made is JsonObject ->
        writeMembersOver(held, read, made, shape as? Shape.Object)

    held is JsonArray && read is JsonArray && made is JsonArray && shape is Shape.List && shape.key != null ->
        writeElementsOver(held, read, made, shape.element, shape.key)

    else -> made
}

/** Three objects, member by member, see the other [writeOver]. */
private fun writeMembersOver(
    held: JsonObject,
    read: JsonObject,
    made: JsonObject,
    shape: Shape.Object?,
): JsonObject {
    val members = linkedMapOf<String, JsonElement>()
    held.forEach { (name, value) ->
        when (name) {
            in made -> {
                val inner = shape?.members?.get(name)?.shape
                members[name] = writeOver(value, read[name], made.getValue(name), inner)
            }

            in read -> Unit

            else -> members[name] = value
        }
    }
    made.forEach { (name, value) -> if (name !in held) members[name] = value }
    return JsonObject(members)
}

/**
 * Three arrays inside a value whose elements have the member [key], element by element. The
 * element at an index of [read] is the one at that index of [held]; where their sizes
 * differ, the two do not line up and the array is [made]'s.
 *
 * Each element of [made] is matched to one of [read] that no other took: one that is the
 * same JSON first, then one with the same [key], the first of those with an equal key going
 * to the first that has it. A matched element is written over its held one the way [writeOver]
 * does; one of [made] that matches none is new and taken as it is; one of [read] that none
 * matched was taken out. The array has [made]'s order.
 *
 * So an element whose [key] the writer changed, such as a bookmark's `url`, is a new one: the
 * members this build does not know of the element it replaces go.
 */
private fun writeElementsOver(
    held: JsonArray,
    read: JsonArray,
    made: JsonArray,
    element: Shape,
    key: String,
): JsonArray {
    if (held.size != read.size) return made
    val matched = arrayOfNulls<Int>(made.size)
    val taken = BooleanArray(read.size)

    fun match(test: (JsonElement, JsonElement) -> Boolean) = made.forEachIndexed { index, new ->
        if (matched[index] != null) return@forEachIndexed
        val at = read.indices.firstOrNull { !taken[it] && test(read[it], new) } ?: return@forEachIndexed
        matched[index] = at
        taken[at] = true
    }
    match(::sameJson)
    match { old, new ->
        val oldKey = (old as? JsonObject)?.get(key)
        val newKey = (new as? JsonObject)?.get(key)
        oldKey != null && newKey != null && sameJson(oldKey, newKey)
    }
    return JsonArray(
        made.mapIndexed { index, new ->
            matched[index]?.let { at -> writeOver(held[at], read[at], new, element) } ?: new
        },
    )
}

/** The order a list has before a user puts it in order. */
sealed interface HeldOrder {
    /** No order counts, or the one that wins cannot be read: the list stands by id. */
    data object None : HeldOrder

    /** The order that wins is not received: the user's order replaces it. */
    data object NotReceived : HeldOrder

    /** The [ids] of the order that wins, as its value lists them. */
    data class Ids(val ids: List<String>) : HeldOrder
}

/**
 * The order to write when a user puts a list in order: the
 * ids of [user], the order of the ids the row shows as the user put them, merged with the ids
 * the row does not show, which keep their places. The order as it stood is [held]'s ids, each
 * once, whether or not an element is there, then the elements of [there] it does not name, by
 * id. Each id of it that [user] does not hold is put back after the nearest id before it there
 * that is still in the list, or first. So putting a list in order moves nothing the device has
 * not received. Where [held] is not received, [user] replaces it.
 *
 * @param there the ids of the elements that are there, whether or not the row shows them.
 * @return the order's value, the JSON array of its ids.
 */
fun userOrder(
    held: HeldOrder,
    there: Set<String>,
    user: List<String>,
): String {
    val stood = when (held) {
        HeldOrder.NotReceived -> return jsonText(orderOf(user))
        HeldOrder.None -> orderedIds(emptyList(), there)
        is HeldOrder.Ids -> orderedIds(held.ids, there)
    }
    // Each run of hidden ids follows the same visible id, or stays at the start.
    val visible = user.toSet()
    val hidden = mutableMapOf<String?, MutableList<String>>()
    var after: String? = null
    for (id in stood) {
        if (id in visible) after = id else hidden.getOrPut(after) { mutableListOf() }.add(id)
    }
    val order = buildList {
        addAll(hidden[null].orEmpty())
        for (id in visible) {
            add(id)
            addAll(hidden[id].orEmpty())
        }
    }
    return jsonText(JsonArray(order.map(::JsonPrimitive)))
}
