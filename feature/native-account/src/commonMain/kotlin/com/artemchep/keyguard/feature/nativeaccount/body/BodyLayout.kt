package com.artemchep.keyguard.feature.nativeaccount.body

/**
 * How a list's elements are named.
 */
enum class ElementIds {
    /** From the tag's name and its item: [ItemIds.tag]. */
    Tag,

    /** The item it points to: [ItemIds.link]. */
    Link,

    /** A UUID of version 7 that the save which first writes the element draws: [ItemIds.drawn]. */
    Drawn,
}

/**
 * One of the eight lists of an item's body: its own path holds its
 * order, and `‹path›/‹id›` each element, the element's JSON without its id.
 *
 * @property segments the list's pointer, as segments.
 * @property ids how its elements are named.
 * @property member the member of an element that holds what names it: for [ElementIds.Drawn]
 * the member the app keeps the id in, which a value never holds; for [ElementIds.Tag] the
 * tag's name; for [ElementIds.Link] the id of the item it points to. Those two stay in the
 * value, and the id is worked out from them.
 */
data class ListLayout(
    val segments: List<String>,
    val ids: ElementIds,
    val member: String,
) {
    /** The list's own path: its order. */
    val pointer: String = JsonPointer.write(segments)

    /** The path of the element [id]. */
    fun element(id: String): String = JsonPointer.write(segments + id)
}

/** What a path of an item's body is. */
sealed interface PathKind {
    /** A part that holds one value at [segments]. */
    data class Part(val segments: List<String>) : PathKind

    /** The element [id] of [list]. */
    data class Element(
        val list: ListLayout,
        val id: String,
    ) : PathKind

    /** The order of [list]. */
    data class Order(val list: ListLayout) : PathKind

    /**
     * A path this build does not know: one the format does not list, one with an empty
     * segment, or one that is not a pointer. It is held, and not shown, written or deleted.
     */
    data object Unknown : PathKind
}

/**
 * The parts of one kind of item of format 1, as data.
 *
 * @property parts the parts that hold one value, as segments.
 * @property lists the lists, each element one part and its order one more.
 * @property kinds `/type`'s value to the member of its kind's object; empty where the item has
 * no kinds. Of these objects a body shows only the one of its `/type`.
 * @property leftOut members that are not in a part's value, by the part: `metadata` of
 * `/gpgKey`, which each device works out.
 */
class BodyLayout private constructor(
    val parts: List<List<String>>,
    val lists: List<ListLayout>,
    val kinds: Map<String, String>,
    val leftOut: Map<List<String>, Set<String>>,
) {
    private val partSet = parts.toSet()

    /** The members that hold the objects of the kinds of item. */
    val kindObjects: Set<String> = kinds.values.toSet()

    /** What [path] is in this layout. */
    fun classify(path: String): PathKind {
        val segments = JsonPointer.parse(path)
        return when {
            segments == null || segments.isEmpty() || segments.any { it.isEmpty() } -> PathKind.Unknown
            segments in partSet -> PathKind.Part(segments)
            else -> classifyInList(segments)
        }
    }

    /**
     * Whether [path] could be a part that a later build of this format added: a pointer with no
     * empty segment that this layout does not know, inside no list, and neither above nor below
     * a part. A copy carries such a path as it is.
     */
    fun isLaterPart(path: String): Boolean {
        val segments = JsonPointer.parse(path)
        return segments != null && segments.isNotEmpty() && segments.none { it.isEmpty() } &&
            segments !in partSet &&
            lists.none { segments.startsWith(it.segments) } &&
            parts.none { segments.startsWith(it) || it.startsWith(segments) }
    }

    private fun List<String>.startsWith(prefix: List<String>): Boolean =
        size >= prefix.size && subList(0, prefix.size) == prefix

    private fun classifyInList(segments: List<String>): PathKind {
        val order = lists.firstOrNull { it.segments == segments }
        val element = lists.firstOrNull { it.segments == segments.dropLast(1) }
        return when {
            order != null -> PathKind.Order(order)
            element != null -> PathKind.Element(element, segments.last())
            else -> PathKind.Unknown
        }
    }

    companion object {
        /** An item of a collection, as [names] cut it into parts. */
        fun collectionItem(names: FormatNames): BodyLayout = of(names.item)

        /**
         * A person's view of an item, as [names] cut it into parts: `/favorite`, `/folderId`,
         * and `/ignoredAlerts/‹type›` for each alert type of the format.
         */
        fun view(names: FormatNames): BodyLayout = of(names.view)

        /** A folder of a person's private part, as [names] cut it into parts. */
        fun folder(names: FormatNames): BodyLayout = of(names.folder)

        /** The reserved all-zero item in a person's private part. */
        fun account(names: FormatNames): BodyLayout = of(names.account)

        private fun of(names: BodyNames): BodyLayout = BodyLayout(
            parts = names.parts.keys.map(::segmentsOf),
            lists = names.naming.map { (pointer, naming) ->
                ListLayout(segmentsOf(pointer), naming.ids, naming.member)
            },
            kinds = names.kinds,
            leftOut = names.leftOut.mapKeys { (pointer, _) -> segmentsOf(pointer) },
        )

        private fun segmentsOf(pointer: String): List<String> = checkNotNull(JsonPointer.parse(pointer))
    }
}
