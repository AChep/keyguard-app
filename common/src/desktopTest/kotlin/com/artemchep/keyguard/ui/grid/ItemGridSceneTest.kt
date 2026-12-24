@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.ui.grid

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.artemchep.keyguard.feature.home.vault.component.defaultFlatItemPaddingValues
import com.artemchep.keyguard.ui.boundsOfTag
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.keyboardScene
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.wizard.WizardPreview
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val GRID = "grid"
private const val ROW_BEFORE = "row-before"
private const val ROW_AFTER = "row-after"

// The default padding and spacing, at the density of 1.
private const val EDGE = 16
private const val TOP = 1
private const val BOTTOM = 2
private const val GAP = 8

private const val CELL_HEIGHT = 40
private const val LONG_TEXT = "Decrypt text or files with the private keys stored in the vault of the account"

@Suppress("TooManyFunctions")
class ItemGridSceneTest {
    @Test
    fun `the number of columns follows the width`() {
        val columns = listOf(320, 360, 407, 408, 600, 840, 1280)
            .associateWith { width -> columnsAt(width) }
        assertEquals(
            mapOf(320 to 1, 360 to 1, 407 to 1, 408 to 2, 600 to 3, 840 to 4, 1280 to 6),
            columns,
        )
    }

    @Test
    fun `a large font leaves fewer columns and a small one no more`() {
        assertEquals(
            listOf(1, 1, 2, 3),
            listOf(360, 600, 840, 1280).map { width -> columnsAt(width, fontScale = 2f) },
        )
        assertEquals(1, columnsAt(width = 360, fontScale = 0.8f))
        assertEquals(3, columnsAt(width = 600, fontScale = 0.8f))
    }

    @Test
    fun `the narrowest cell sets the columns up to the limit`() {
        assertEquals(2, columnsAt(width = 360, minCellWidth = 160.dp))
        assertEquals(1, columnsAt(width = 360, minCellWidth = 161.dp))
        assertEquals(2, columnsAt(width = 1280, maxColumns = 2))
        assertEquals(1, columnsAt(width = 1280, maxColumns = 1))
    }

    @Test
    fun `the cells of a row are as wide and as high as each other`() = gridScene(
        width = 408,
        content = {
            ItemGrid {
                Card("a", text = "Short")
                Card("b", text = LONG_TEXT)
                Card("c", text = "Short")
                Card("d", text = "Short")
            }
        },
    ) {
        val first = boundsOfTag("a")
        val second = boundsOfTag("c")
        assertEquals(first.size, boundsOfTag("b").size)
        assertEquals(second.size, boundsOfTag("d").size)
        assertEquals(first.width, second.width)
        assertTrue(second.height < first.height, "The second row is $second, the first one is $first")
    }

    @Test
    fun `a card inside of a wrapper is as high as the row`() = gridScene(
        width = 408,
        content = {
            ItemGrid {
                Box(propagateMinConstraints = true) {
                    Card("wrapped", text = "Short")
                }
                Card("b", text = LONG_TEXT)
            }
        },
    ) {
        assertEquals(boundsOfTag("b").size, boundsOfTag("wrapped").size)
    }

    @Test
    fun `a text that wraps is not cut`() {
        var layout: TextLayoutResult? = null
        gridScene(
            width = 408,
            fontScale = 1.1f,
            content = {
                ItemGrid(minCellWidth = 100.dp) {
                    Card("a", text = "Short")
                    Card("b", text = LONG_TEXT, onTextLayout = { layout = it })
                }
            },
        ) {
            val text = assertNotNull(layout)
            assertTrue(text.lineCount > 2, "Only ${text.lineCount} lines")
            assertFalse(text.hasVisualOverflow)
            assertTrue(text.size.height < boundsOfTag("b").height)
        }
    }

    @Test
    fun `a short last row keeps the width of the cells`() = gridScene(
        width = 600,
        content = { Cells(4) },
    ) {
        val first = cell(0)
        val last = cell(3)
        assertEquals(first.width, last.width)
        assertEquals(first.left, last.left)
        assertEquals(first.bottom + GAP, last.top)
    }

    @Test
    fun `the padding is around the cells and the spacing only between them`() = gridScene(
        width = 600,
        content = { Cells(4) },
    ) {
        assertEquals(TOP + CELL_HEIGHT + GAP + CELL_HEIGHT + BOTTOM, boundsOfTag(GRID).height.toInt())
        assertEquals(TOP, cell(0).top.toInt())
        assertEquals(EDGE, cell(0).left.toInt())
        assertEquals(cell(0).right + GAP, cell(1).left)
        assertEquals(600 - EDGE, cell(2).right.toInt())
    }

    @Test
    fun `the last cell ends at the edge if the width does not divide`() = gridScene(
        width = 841,
        content = { Cells(4) },
    ) {
        assertEquals(cell(0).top, cell(3).top)
        assertEquals(841 - EDGE, cell(3).right.toInt())
        val widths = (0..3).map { cell(it).width.toInt() }
        assertEquals(1, widths.max() - widths.min(), "$widths")
    }

    @Test
    fun `the cells go from right to left in a right-to-left layout`() = gridScene(
        width = 600,
        layoutDirection = LayoutDirection.Rtl,
        content = { Cells(4) },
    ) {
        assertEquals(600 - EDGE, cell(0).right.toInt())
        assertEquals(cell(0).left - GAP, cell(1).right)
        assertEquals(EDGE, cell(2).left.toInt())
        assertEquals(cell(0).left, cell(3).left)
    }

    @Test
    fun `an empty grid takes no space`() = gridScene(
        width = 600,
        content = {
            Column {
                Row(ROW_BEFORE)
                Cells(0)
                Row(ROW_AFTER)
            }
        },
    ) {
        assertEquals(boundsOfTag(ROW_BEFORE).bottom + BOTTOM + TOP, boundsOfTag(ROW_AFTER).top)
    }

    @Test
    fun `it lines up with the rows of a lazy list`() = gridScene(
        width = 600,
        content = {
            LazyColumn {
                item { Row(ROW_BEFORE) }
                item { Cells(3) }
                item { Row(ROW_AFTER) }
            }
        },
    ) {
        val before = boundsOfTag(ROW_BEFORE)
        assertEquals(before.left, cell(0).left)
        assertEquals(before.right, cell(2).right)
        // The gaps are those between two rows.
        assertEquals(before.bottom + BOTTOM + TOP, cell(0).top)
        assertEquals(cell(0).bottom + BOTTOM + TOP, boundsOfTag(ROW_AFTER).top)
    }

    @Test
    fun `a parent can ask for its intrinsic height`() = gridScene(
        width = 600,
        content = {
            Box(Modifier.height(IntrinsicSize.Min)) {
                Cells(4)
            }
        },
    ) {
        assertEquals(TOP + CELL_HEIGHT + GAP + CELL_HEIGHT + BOTTOM, boundsOfTag(GRID).height.toInt())
    }

    @Test
    fun `tab goes through the cards in the reading order`() = gridScene(
        width = 408,
        content = {
            ItemGrid {
                Card("a", text = "First", onClick = {})
                Card("b", text = "Second", onClick = {})
                Card("c", text = "Third", onClick = {})
            }
        },
    ) {
        val order = List(3) {
            press(Key.Tab)
            focusedTexts().single()
        }
        assertEquals(listOf("First", "Second", "Third"), order)
    }

    @Test
    fun `a card is a button only with a click`() {
        var menus = 0
        gridScene(
            width = 408,
            content = {
                ItemGrid {
                    Card("a", text = "Button", onClick = {})
                    Card("b", text = "Plain", onLongClick = { menus++ })
                }
            },
        ) {
            assertEquals(Role.Button, nodeWithText("Button").config.getOrNull(SemanticsProperties.Role))
            val plain = nodeWithText("Plain").config
            assertEquals(null, plain.getOrNull(SemanticsProperties.Role))
            assertFalse(SemanticsProperties.Disabled in plain)
            // A screen reader focuses the whole card and not only its text.
            assertEquals(boundsOfTag("b"), nodeWithText("Plain").boundsInRoot)

            rightClick(boundsOfTag("b"))
            assertEquals(1, menus)
        }
    }

    private fun columnsAt(
        width: Int,
        fontScale: Float = 1f,
        minCellWidth: Dp = GridCardMinCellWidth,
        maxColumns: Int = Int.MAX_VALUE,
    ): Int {
        var columns = 0
        gridScene(
            width = width,
            fontScale = fontScale,
            content = { Cells(12, minCellWidth = minCellWidth, maxColumns = maxColumns) },
        ) {
            columns = (0 until 12).count { cell(it).top == cell(0).top }
        }
        return columns
    }

    private fun gridScene(
        width: Int,
        fontScale: Float = 1f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        content: @Composable () -> Unit,
        test: ImageComposeScene.() -> Unit,
    ) = SwingUtilities.invokeAndWait {
        keyboardScene(
            width = width,
            height = 800,
            density = Density(1f, fontScale),
            layoutDirection = layoutDirection,
        ) {
            WizardPreview { content() }
        }.use { scene ->
            scene.draw()
            scene.test()
        }
    }

    private fun ImageComposeScene.cell(index: Int): Rect = boundsOfTag("$index")

    private fun ImageComposeScene.rightClick(bounds: Rect) {
        sendPointerEvent(
            eventType = PointerEventType.Press,
            position = bounds.center,
            buttons = PointerButtons(isSecondaryPressed = true),
            button = PointerButton.Secondary,
        )
        sendPointerEvent(
            eventType = PointerEventType.Release,
            position = bounds.center,
            buttons = PointerButtons(),
            button = PointerButton.Secondary,
        )
        draw()
    }

    @Composable
    private fun Cells(
        count: Int,
        minCellWidth: Dp = GridCardMinCellWidth,
        maxColumns: Int = Int.MAX_VALUE,
    ) = ItemGrid(
        modifier = Modifier.testTag(GRID),
        minCellWidth = minCellWidth,
        maxColumns = maxColumns,
    ) {
        repeat(count) { index ->
            Box(Modifier.height(CELL_HEIGHT.dp).testTag("$index"))
        }
    }

    @Composable
    private fun Card(
        tag: String,
        text: String,
        onClick: (() -> Unit)? = null,
        onLongClick: (() -> Unit)? = null,
        onTextLayout: (TextLayoutResult) -> Unit = {},
    ) = GridCard(
        modifier = Modifier.testTag(tag),
        onClick = onClick,
        onLongClick = onLongClick,
    ) {
        Text(
            modifier = Modifier.padding(12.dp),
            text = text,
            onTextLayout = onTextLayout,
        )
    }

    /** The space that a row of a list takes. */
    @Composable
    private fun Row(tag: String) = Box(
        Modifier
            .fillMaxWidth()
            .padding(defaultFlatItemPaddingValues())
            .height(CELL_HEIGHT.dp)
            .testTag(tag),
    )
}
