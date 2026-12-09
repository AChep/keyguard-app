package com.artemchep.keyguard.ui.scrollbar

import com.artemchep.keyguard.feature.localization.TextHolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The sections of the [items], where an item `#X` starts the section `X`. */
internal fun scrollbarSectionsOf(items: List<String>): ScrollbarSections? =
    ScrollbarSections.of(items) { item ->
        item.removePrefix("#")
            .takeIf { item.startsWith("#") }
            ?.let(TextHolder::Value)
    }

class ScrollbarSectionsTest {
    private fun sectionsOf(vararg items: String) = scrollbarSectionsOf(items.toList())

    @Test
    fun noSectionsGiveNothing() {
        assertNull(sectionsOf())
        assertNull(sectionsOf("a", "b"))
    }

    @Test
    fun oneSectionGivesNothing() {
        assertNull(sectionsOf("#A", "a", "b"))
    }

    @Test
    fun itemsBeforeTheFirstSectionHaveNoLabel() {
        val sections = assertNotNull(sectionsOf("fav", "#A", "a", "#B", "b"))
        assertNull(sections.labelAt(0))
    }

    @Test
    fun itemsTakeTheLabelOfTheirSection() {
        val sections = assertNotNull(sectionsOf("fav", "#A", "a1", "a2", "#B", "b1"))
        assertEquals(TextHolder.Value("A"), sections.labelAt(1))
        assertEquals(TextHolder.Value("A"), sections.labelAt(2))
        assertEquals(TextHolder.Value("A"), sections.labelAt(3))
        assertEquals(TextHolder.Value("B"), sections.labelAt(4))
        assertEquals(TextHolder.Value("B"), sections.labelAt(5))
    }

    @Test
    fun indicesPastTheEndTakeTheLastLabel() {
        val sections = assertNotNull(sectionsOf("#A", "a", "#B", "b"))
        assertEquals(TextHolder.Value("B"), sections.labelAt(100))
    }

    @Test
    fun negativeIndicesHaveNoLabel() {
        val sections = assertNotNull(sectionsOf("#A", "a", "#B", "b"))
        assertNull(sections.labelAt(-1))
    }
}
