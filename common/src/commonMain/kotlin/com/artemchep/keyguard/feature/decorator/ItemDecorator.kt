package com.artemchep.keyguard.feature.decorator

import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.platform.LeLocale
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.monthsUntil

interface ItemDecorator<out Generic, in Value> {
    suspend fun getOrNull(item: Value): Generic?
}

object ItemDecoratorNone : ItemDecorator<Nothing, Any> {
    override suspend fun getOrNull(item: Any) = null
}

class ItemDecoratorDate<Generic, Value>(
    private val dateFormatter: DateFormatter,
    private val selector: (Value) -> Instant?,
    private val factory: (String, String) -> Generic,
) : ItemDecorator<Generic, Value> {
    private val past = Instant.fromEpochMilliseconds(0L)

    /**
     * Last shown month, used to not repeat the sections
     * if it stays the same.
     */
    private var lastMonths: Int? = null

    override suspend fun getOrNull(item: Value): Generic? {
        val instant = selector(item) ?: return null
        val months = instant
            .monthsUntil(past, TimeZone.UTC)
        if (months == lastMonths) {
            return null
        }

        lastMonths = months

        val text = dateFormatter.formatDateShort(instant)
        return factory(
            "decorator.date.$months",
            text,
        )
    }
}

internal fun titleSectionChar(first: Char?): Char =
    first?.uppercaseChar()?.takeIf { it.isLetter() } ?: '#'

class ItemDecoratorTitle<Generic, Value>(
    private val selector: (Value) -> String?,
    private val reversed: Boolean = false,
    private val ranked: Boolean = false,
    private val factory: (id: String, title: String, first: Value) -> Generic,
) : ItemDecorator<Generic, Value> {
    private var lastChar: Char? = null

    override suspend fun getOrNull(item: Value): Generic? {
        val char = titleSectionChar(selector(item)?.firstOrNull())
        if (char == lastChar) return null
        lastChar = char
        return section(char.toString(), item)
    }

    internal val groupByPinyin: Boolean
        get() = !ranked && usesPinyinSections(LeLocale.languageTag)

    internal fun forEachPinyinSection(
        items: Collection<Value>,
        skipSection: (Value) -> Boolean,
        onSection: (Generic) -> Unit,
        onItem: (Value) -> Unit,
    ) {
        // Collators can sort Latin and Han in separate runs. Merge matching initials
        // without changing the existing sort order within each section.
        val sections = mutableMapOf<String, MutableList<Value>>()
        for (item in items) {
            if (skipSection(item)) {
                onItem(item)
            } else {
                val key = pinyinTitleSectionKey(selector(item).orEmpty())
                sections.getOrPut(key) { mutableListOf() }.add(item)
            }
        }
        val keys = if (reversed) sections.keys.sortedDescending() else sections.keys.sorted()
        for (key in keys) {
            val group = sections.getValue(key)
            onSection(section(key, group.first()))
            group.forEach(onItem)
        }
    }

    private fun section(key: String, first: Value): Generic = factory("decorator.title.$key", key, first)
}
