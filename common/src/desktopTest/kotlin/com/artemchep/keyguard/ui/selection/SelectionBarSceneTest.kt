package com.artemchep.keyguard.ui.selection

import androidx.compose.ui.semantics.SemanticsProperties
import com.artemchep.keyguard.ui.MENU_FIRST_LAYER
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.menuOption
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.collections.immutable.toImmutableList

class SelectionBarSceneTest {
    @Test
    fun `the button lists the selected items and a click deselects one`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
                item("b", "Beta"),
                item("c", "Gamma"),
            ),
        )
        withSelectionBar(fake) {
            assertNull(menuOption("Alpha"))

            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            assertNotNull(menuOption("Alpha"))
            assertNotNull(menuOption("Beta"))
            assertNotNull(menuOption("Gamma"))

            clickMenuOption("Beta")
            advanceTimeBy(1_000L)
            assertEquals(listOf("b"), fake.deselected)
            // The popup stays open on the other items.
            assertNull(menuOption("Beta"))
            assertNotNull(menuOption("Alpha"))
            assertNotNull(menuOption("Gamma"))
        }
    }

    @Test
    fun `a long selection composes only the visible rows`() {
        val fake = FakeSelection(
            List(2_000) { index ->
                item("$index", "Item $index")
            },
        )
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            assertNotNull(menuOption("Item 0"))
            assertNull(menuOption("Item 1999"))
        }
    }

    @Test
    fun `duplicate keys show one row`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
                item("a", "Alpha copy"),
            ),
        )
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            assertNotNull(menuOption("Alpha"))
            assertNull(menuOption("Alpha copy"))
        }
    }

    @Test
    fun `a short selection gets a short popup`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
            ),
        )
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            val menuHeight = mergedNodes(MENU_FIRST_LAYER)
                .filter { SemanticsProperties.VerticalScrollAxisRange in it.config }
                .maxOf { it.size.height }
            // The scene has a density of 1, and the list may
            // grow up to 360 dp.
            val maxHeight = 200
            assertTrue(menuHeight < maxHeight, "Menu height: $menuHeight px")
        }
    }

    @Test
    fun `the button is disabled without items`() {
        val fake = FakeSelection(emptyList())
        withSelectionBar(fake, hasItems = false) {
            val node = nodeWithText(BUTTON_TEXT)
            assertTrue(SemanticsProperties.Disabled in node.config)
        }
    }

    @Test
    fun `a selection that lags behind does not bring a tapped row back`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
                item("b", "Beta"),
            ),
        )
        fake.applyDeselect = false
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            clickMenuOption("Alpha")
            advanceTimeBy(1_000L)
            assertNull(menuOption("Alpha"))
            // A new selection arrives that still holds the tapped item.
            fake.items = (fake.items + item("c", "Gamma")).toImmutableList()
            advanceTimeBy(1_000L)
            assertNull(menuOption("Alpha"))
            assertNotNull(menuOption("Gamma"))
        }
    }
}
