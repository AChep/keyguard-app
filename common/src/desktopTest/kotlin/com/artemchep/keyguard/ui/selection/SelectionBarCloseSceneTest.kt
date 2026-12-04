package com.artemchep.keyguard.ui.selection

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import com.artemchep.keyguard.ui.MENU_FIRST_LAYER
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.menuOption
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.sendKeyPress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** How the selection popup closes. */
class SelectionBarCloseSceneTest {
    @Test
    fun `deselecting the last item closes the popup`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
            ),
        )
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            clickMenuOption("Alpha")
            advanceTimeBy(1_000L)
            assertEquals(listOf("a"), fake.deselected)
            assertNull(menuOption("Alpha"))
        }
    }

    @Test
    fun `the popup closes when the last item is deselected and the selection goes away`() {
        withProducerLikeSelection { _ ->
            clickText("1 selected")
            advanceTimeBy(1_000L)
            clickMenuOption("Alpha")
            // The popup closes on its own, before the bar finishes
            // its exit animation.
            advanceTimeBy(250L)
            assertNull(menuOption("Alpha"))
        }
    }

    @Test
    fun `the popup closes when the selection is cleared elsewhere`() {
        withProducerLikeSelection { setSelected ->
            clickText("1 selected")
            advanceTimeBy(1_000L)
            assertNotNull(menuOption("Alpha"))
            // For example, a sync removed the item.
            setSelected(emptyList())
            advanceTimeBy(250L)
            assertNull(menuOption("Alpha"))
        }
    }

    @Test
    fun `tapping a row twice within one frame keeps the popup open`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
                item("b", "Beta"),
            ),
        )
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            // No frame in between, so the row is still there.
            clickMenuOption("Alpha")
            clickMenuOption("Alpha")
            advanceTimeBy(1_000L)
            assertEquals(listOf("a"), fake.deselected)
            assertNotNull(menuOption("Beta"))
        }
    }

    @Test
    fun `a selection without items closes the popup`() {
        // The selected items do not exist anymore.
        val fake = FakeSelection(emptyList())
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            assertEquals(emptyList(), mergedNodes(MENU_FIRST_LAYER))
        }
    }

    @Test
    fun `rows do nothing once the popup is dismissed`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
                item("b", "Beta"),
            ),
        )
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            val click = assertNotNull(
                menuOption("Alpha")
                    ?.config
                    ?.getOrNull(SemanticsActions.OnClick)
                    ?.action,
            )
            // Input that arrives after the dismissal, but
            // before the next frame.
            sendKeyPress(Key.Escape)
            click()
            advanceTimeBy(1_000L)
            assertEquals(emptyList(), fake.deselected)
            assertNull(menuOption("Alpha"))
        }
    }

    @Test
    fun `tapping two rows within one frame keeps the popup open on the rest`() {
        val fake = FakeSelection(
            listOf(
                item("a", "Alpha"),
                item("b", "Beta"),
                item("c", "Gamma"),
            ),
        )
        withSelectionBar(fake) {
            clickText(BUTTON_TEXT)
            advanceTimeBy(1_000L)
            // No frame in between.
            clickMenuOption("Alpha")
            clickMenuOption("Beta")
            advanceTimeBy(1_000L)
            assertEquals(listOf("a", "b"), fake.deselected)
            assertNotNull(menuOption("Gamma"))
        }
    }
}
