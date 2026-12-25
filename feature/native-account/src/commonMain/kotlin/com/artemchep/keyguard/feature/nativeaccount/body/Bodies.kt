package com.artemchep.keyguard.feature.nativeaccount.body

import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The parts of a body, each a path and the JSON text of its
 * value, sorted by path as UTF-8.
 *
 * @property unnamed the lists with an element whose id cannot be worked out: a tag whose name,
 * or a link whose item, is not there as text, or not a UUID for a link. It has no part.
 */
class BodyParts(
    val parts: List<PayloadValue>,
    val unnamed: Set<String>,
)

/**
 * A change read off two bodies: the parts to [set], sorted by path as
 * UTF-8, and the paths to delete, in the same order.
 */
class BodyChange(
    val set: List<PayloadValue>,
    val deleted: List<String>,
)

/**
 * An item's body and its parts, for one [layout]. Its functions take the item's [Id] and
 * the id of its collection's `create`, which a tag's id is worked out from.
 */
class Bodies(
    private val layout: BodyLayout,
    private val ids: ItemIds,
) {
    /**
     * The body made from [values], the JSON text that shows at each part: a part not among them
     * shows nothing. A value of JSON `null` is absent, as the stored form leaves absent values
     * out. A list stands in its order: the ids of its order part, each once and only where an
     * element shows, then the elements it does not name by id as text; with no readable order,
     * by id. Each element of a list with drawn ids gets its id in the member the app keeps it
     * in; a tag or a link is shown only at the path its value gives. A list is written, empty
     * or not, wherever the object that holds it is. Only the object for the kind in `/type`
     * shows. Unknown paths and malformed parts are skipped independently of their siblings.
     */
    fun shown(
        values: List<PayloadValue>,
        collection: Id,
        item: Id,
    ): JsonObject {
        require(values.distinctBy { it.path }.size == values.size) { "A part shows one value." }
        val reading = Reading(collection, item)
        values.sortedWith(compareBy(Utf8Order) { it.path }).forEach(reading::read)
        return reading.body()
    }

    /**
     * Every part of the whole [body] of a new item: each
     * part that holds a value, `/gpgKey` without its `metadata`; each element of each list,
     * named by an id worked out for a tag and a link, the same tag or link met again in one
     * list one element, the first; and by an id drawn at [time] for every element of a list
     * with drawn ids, whatever id the body's element holds: an id is never taken from a row,
     * so it neither links the item to another nor names an element twice. And the order of
     * each list of two or more elements, as the body has them, in those ids.
     */
    fun parts(
        body: JsonObject,
        collection: Id,
        item: Id,
        time: ULong,
    ): BodyParts {
        val unnamed = mutableSetOf<String>()
        val plain = layout.parts.mapNotNull { segments ->
            partValue(body, segments)?.let { PayloadValue(JsonPointer.write(segments), jsonText(it)) }
        }
        val lists = layout.lists.flatMap { list ->
            val elements = elementsOf(body, list, collection, item, keep = { false }) { ids.drawn(time) }
            if (elements.unnamed) unnamed += list.pointer
            listParts(list, elements.byId, elements.byId.keys.toList(), ordered = elements.byId.size >= 2)
        }
        return BodyParts((plain + lists).sortedWith(compareBy(Utf8Order) { it.path }), unnamed)
    }

    /**
     * The change from [before] to [after], limited to
     * [scope]: the parts and the lists, by their paths, that the caller means; a list in
     * [ordered] is meant too. A part is set
     * where its value differs as JSON, and deleted where [after] has none and [before] has
     * one. A list's elements are matched by id, never by what they hold or where they stand:
     * an element of [after] whose id is an element of [before] and that holds another value
     * is set; an element of [before] whose id [after] lacks is deleted; an element of [after]
     * with no id, or with an id that is not an element of [before], or the second with one id,
     * is new, and its id is drawn at [time]: a list with drawn ids never takes an id from a
     * row. Tags and links keep their worked-out ids. The order of a list is written only for a list
     * in [ordered], the user put in order: the ids of [after], each once.
     */
    @Suppress("LongParameterList") // Two bodies, what the caller means, and the item and time ids are worked out of.
    fun change(
        before: JsonObject,
        after: JsonObject,
        scope: Set<String>,
        ordered: Set<String>,
        item: Id,
        collection: Id,
        time: ULong,
    ): BodyChange {
        val set = mutableListOf<PayloadValue>()
        val deleted = mutableListOf<String>()
        layout.parts.filter { JsonPointer.write(it) in scope }.forEach { segments ->
            val path = JsonPointer.write(segments)
            val old = partValue(before, segments)
            val new = partValue(after, segments)
            when {
                new != null && (old == null || !sameJson(old, new)) -> set += PayloadValue(path, jsonText(new))
                new == null && old != null -> deleted += path
            }
        }
        layout.lists.filter { it.pointer in scope || it.pointer in ordered }.forEach { list ->
            val old = elementsOf(before, list, collection, item, keep = { true }) { null }.byId
            val new = elementsOf(after, list, collection, item, keep = { it in old }) { ids.drawn(time) }.byId
            new.filter { (id, value) -> old[id]?.let { sameJson(it, value) } != true }
                .forEach { (id, value) -> set += PayloadValue(list.element(id), jsonText(value)) }
            deleted += old.keys.filter { it !in new }.map(list::element)
            if (list.pointer in ordered) set += PayloadValue(list.pointer, jsonText(orderOf(new.keys.toList())))
        }
        return BodyChange(set.sortedWith(compareBy(Utf8Order) { it.path }), deleted.sortedWith(Utf8Order))
    }

    /** The value of the part at [segments] of [body], without the members it leaves out; null where it has none. */
    private fun partValue(
        body: JsonObject,
        segments: List<String>,
    ): JsonElement? {
        val value = body.at(segments)?.takeUnless { it is JsonNull }
        val leftOut = layout.leftOut[segments].orEmpty()
        return when {
            value is JsonObject && leftOut.isNotEmpty() -> JsonObject(value.filterKeys { it !in leftOut })
            else -> value
        }
    }

    /**
     * The elements of [list] in [body], by id in the order the body has them. An element of a
     * list with drawn ids is named by the id it holds where [keep] takes it and no element
     * before it holds it, else by [draw]; null from [draw] leaves it out. Its value is the
     * element without that member.
     */
    @Suppress("LongParameterList") // The body, its list, the ids a tag is worked out of, and how ids are named.
    private fun elementsOf(
        body: JsonObject,
        list: ListLayout,
        collection: Id,
        item: Id,
        keep: (String) -> Boolean,
        draw: () -> String?,
    ): Elements {
        val array = body.at(list.segments) as? JsonArray ?: return Elements(emptyMap(), unnamed = false)
        val byId = linkedMapOf<String, JsonElement>()
        var unnamed = false
        for (element in array) {
            val named = when (list.ids) {
                ElementIds.Drawn -> (element as? JsonObject)?.let { value ->
                    drawnElement(list, value) { id -> id !in byId && keep(id) } ?: draw()
                        ?.let { it to JsonObject(value - list.member) }
                }

                ElementIds.Tag, ElementIds.Link -> idOf(list, element, collection, item)?.let { it to element }
            }
            when {
                named == null -> unnamed = unnamed || list.ids != ElementIds.Drawn || element !is JsonObject
                named.first !in byId -> byId[named.first] = named.second
            }
        }
        return Elements(byId, unnamed)
    }

    /**
     * The element [value] of a list with drawn ids named by the id it holds, without that
     * member, where [keep] takes the id; null where it holds none or [keep] does not take it.
     */
    private fun drawnElement(
        list: ListLayout,
        value: JsonObject,
        keep: (String) -> Boolean,
    ): Pair<String, JsonElement>? = (value[list.member] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.takeIf { it.isNotEmpty() && keep(it) }
        ?.let { it to JsonObject(value - list.member) }

    /** The id of a tag or a link [element]: worked out from its name, or the item it points to. */
    private fun idOf(
        list: ListLayout,
        element: JsonElement,
        collection: Id,
        item: Id,
    ): String? {
        val text = ((element as? JsonObject)?.get(list.member) as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return null
        return when (list.ids) {
            ElementIds.Tag -> ids.tag(collection, item, text)
            ElementIds.Link -> ItemIds.link(text)
            ElementIds.Drawn -> null
        }
    }

    /** The parts of [list]: each of [elements], and the order of [order] where [ordered]. */
    private fun listParts(
        list: ListLayout,
        elements: Map<String, JsonElement>,
        order: List<String>,
        ordered: Boolean,
    ): List<PayloadValue> {
        val parts = elements.map { (id, value) -> PayloadValue(list.element(id), jsonText(value)) }
        return if (ordered) parts + PayloadValue(list.pointer, jsonText(orderOf(order))) else parts
    }

    private class Elements(
        val byId: Map<String, JsonElement>,
        val unnamed: Boolean,
    )

    /** The body as the values that show make it, read one at a time. */
    private inner class Reading(
        private val collection: Id,
        private val item: Id,
    ) {
        private val parts = mutableListOf<Pair<List<String>, JsonElement>>()
        private val elements = mutableMapOf<ListLayout, MutableMap<String, JsonElement>>()
        private val orders = mutableMapOf<ListLayout, List<String>>()

        fun read(value: PayloadValue) {
            val kind = layout.classify(value.path)
            if (kind == PathKind.Unknown) return
            val element = parseJson(value.value) ?: return
            when (kind) {
                is PathKind.Part -> if (element !is JsonNull) parts += kind.segments to element
                is PathKind.Element -> readElement(kind, element)
                is PathKind.Order -> readOrder(kind.list, element)
                PathKind.Unknown -> Unit
            }
        }

        private fun readElement(
            kind: PathKind.Element,
            element: JsonElement,
        ) {
            val list = kind.list
            val shown = when (list.ids) {
                ElementIds.Drawn -> {
                    if (element !is JsonObject) return
                    JsonObject(element + (list.member to JsonPrimitive(kind.id)))
                }

                ElementIds.Tag, ElementIds.Link -> {
                    if (idOf(list, element, collection, item) != kind.id) return
                    element
                }
            }
            elements.getOrPut(list) { mutableMapOf() }[kind.id] = shown
        }

        private fun readOrder(
            list: ListLayout,
            element: JsonElement,
        ) {
            if (element !is JsonArray) return
            orders[list] = element.map { id ->
                if (id !is JsonPrimitive || !id.isString) return
                id.content
            }
        }

        fun body(): JsonObject {
            val type = parts.firstOrNull { it.first == TYPE }?.second
            val kind = (type as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(layout.kinds::get)
            val hidden = layout.kindObjects - setOfNotNull(kind)
            val shownParts = parts.filter { (segments, _) -> segments.first() !in hidden }
            val present = shownParts.map { it.first.first() }.toMutableSet()
            val lists = layout.lists.mapNotNull { list ->
                val holder = list.segments.dropLast(1).firstOrNull()
                if (holder != null && holder in hidden) return@mapNotNull null
                list to arranged(elements[list].orEmpty(), orders[list])
            }
            lists.forEach { (list, array) -> if (array.isNotEmpty()) present += list.segments.first() }
            val placedLists = lists.filter { (list, _) -> list.segments.size == 1 || list.segments.first() in present }
            return objectOf(shownParts + placedLists.map { (list, array) -> list.segments to array })
        }
    }

    private companion object {
        val TYPE = listOf("type")
    }
}

/**
 * The elements [shown] in stored order: the ids of [order], each
 * once and only where an element shows, then the others by id as UTF-8; with no order, by id.
 */
internal fun arranged(
    shown: Map<String, JsonElement>,
    order: List<String>?,
): JsonArray = JsonArray(orderedIds(order.orEmpty(), shown.keys).mapNotNull(shown::get))

/** Editing preserves missing ids from [order]. Only display filters them out. */
internal fun orderedIds(
    order: List<String>,
    there: Set<String>,
): List<String> {
    val named = order.toSet()
    return buildList {
        addAll(named)
        addAll(there.filterNot(named::contains).sortedWith(Utf8Order))
    }
}

/** The value of an order part: the JSON array of [ids], each a string. */
internal fun orderOf(ids: List<String>): JsonArray = JsonArray(ids.distinct().map(::JsonPrimitive))
