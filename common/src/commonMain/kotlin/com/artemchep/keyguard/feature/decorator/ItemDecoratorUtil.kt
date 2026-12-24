package com.artemchep.keyguard.feature.decorator

import com.artemchep.keyguard.platform.recordException

suspend fun <Generic, Value> Collection<Value>.forEachWithDecor(
    decorator: ItemDecorator<Generic, Value>,
    skipSection: (Value) -> Boolean = { false },
    onSection: (Generic) -> Unit,
    onItem: (Value) -> Unit,
) {
    if (decorator is ItemDecoratorTitle && decorator.groupByPinyin) {
        decorator.forEachPinyinSection(this, skipSection, onSection, onItem)
        return
    }
    forEach { item ->
        val section = if (skipSection(item)) null else decorator.getOrNull(item)
        if (section != null) {
            onSection(section)
        }
        onItem(item)
    }
}

suspend fun <Generic, Value, GenericId> Collection<Value>.forEachWithDecorUniqueSectionsOnly(
    decorator: ItemDecorator<Generic, Value>,
    tag: String,
    provideItemId: (Generic) -> GenericId,
    skipSection: (Value) -> Boolean = { false },
    onItem: (Generic) -> Unit,
) where Value : Generic {
    val sectionIds = mutableSetOf<GenericId>()
    forEachWithDecor(
        decorator = decorator,
        skipSection = skipSection,
        onSection = {
            val sectionId = provideItemId(it)
            if (sectionIds.add(sectionId)) {
                onItem(it)
            } else {
                val sections = sectionIds
                    .joinToString()

                val msg = "Duplicate sections prevented @ $tag: $sections, [$sectionId]"
                val exception = RuntimeException(msg)
                recordException(exception)
            }
        },
        onItem = onItem,
    )
}
