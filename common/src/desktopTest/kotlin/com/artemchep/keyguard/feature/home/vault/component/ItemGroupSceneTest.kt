@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.boundsOfTag
import com.artemchep.keyguard.ui.frameTimeNanos
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val OUTER = Color.Red
private val INNER = Color.Green

private const val FRAME_MILLIS = 100L
private const val ROW_PADDING = 16
private const val ROW_MARGIN_TOP = 1
private const val ROW_MARGIN_BOTTOM = 2
private const val CORNER_OFFSET = 3

/** Reads the corners from the pixels, so it covers the rows too and not only the local. */
class ItemGroupSceneTest {
    @Test
    fun `a single row has all corners large`() = withScene(
        {
            Column {
                Row("no-group")
                Group("a")
            }
        },
    ) {
        assertEquals(ShapeState.ALL, cornersOf("no-group"))
        assertEquals(ShapeState.ALL, cornersOf("a"))
    }

    @Test
    fun `only the ends of a group are large`() = withScene({ Group("a", "b", "c", "d") }) {
        assertEquals(
            listOf(ShapeState.START, ShapeState.CENTER, ShapeState.CENTER, ShapeState.END),
            listOf("a", "b", "c", "d").map { cornersOf(it) },
        )
    }

    @Test
    fun `corners follow a conditional row`() {
        var last by mutableStateOf(false)
        withScene(
            {
                ItemGroup {
                    item { Row("a") }
                    if (last) item { Row("b") }
                }
            },
        ) {
            assertEquals(ShapeState.ALL, cornersOf("a"))
            last = true
            advanceTimeBy(FRAME_MILLIS)
            assertEquals(ShapeState.START, cornersOf("a"))
            assertEquals(ShapeState.END, cornersOf("b"))
            last = false
            advanceTimeBy(FRAME_MILLIS)
            assertEquals(ShapeState.ALL, cornersOf("a"))
        }
    }

    @Test
    fun `a keyed row keeps its state when a row above it goes`() {
        var first by mutableStateOf(true)
        var state: Any? = null
        withScene(
            {
                ItemGroup {
                    if (first) item(key = "a") { Row("a") }
                    item(key = "b") {
                        state = remember { Any() }
                        Row("b")
                    }
                }
            },
        ) {
            val before = state
            first = false
            advanceTimeBy(FRAME_MILLIS)
            assertEquals(ShapeState.ALL, cornersOf("b"))
            assertSame(before, state)
        }
    }

    @Test
    fun `every kind of row takes the corners of the group`() = withScene(
        {
            ItemGroup {
                item { Row("a") }
                item {
                    FlatDropdownSimpleExpressive(
                        modifier = Modifier.testTag("b"),
                        backgroundColor = OUTER,
                        content = { FlatItemTextContent(title = { Text("b") }) },
                    )
                }
                item {
                    FlatSurfaceExpressive(
                        modifier = Modifier.testTag("c"),
                        backgroundColor = OUTER,
                    ) {
                        Spacer(Modifier.height(48.dp))
                    }
                }
            }
        },
    ) {
        assertEquals(ShapeState.START, cornersOf("a"))
        assertEquals(ShapeState.CENTER, cornersOf("b"))
        assertEquals(ShapeState.END, cornersOf("c"))
    }

    @Test
    fun `the content of a row starts a new block`() = withScene(
        {
            ItemGroup {
                item { Row("a") }
                item {
                    FlatItemLayoutExpressive(
                        modifier = Modifier.testTag("b"),
                        backgroundColor = OUTER,
                        content = { Row("b.content", INNER) },
                        footer = { Row("b.footer", INNER) },
                    )
                }
                item {
                    FlatSurfaceExpressive(
                        modifier = Modifier.testTag("c"),
                        backgroundColor = OUTER,
                    ) {
                        Column { Group("c.1", "c.2", color = INNER) }
                    }
                }
                item { Row("d") }
            }
        },
    ) {
        assertEquals(ShapeState.CENTER, cornersOf("b"))
        assertEquals(ShapeState.ALL, cornersOf("b.content", INNER))
        assertEquals(ShapeState.ALL, cornersOf("b.footer", INNER))
        assertEquals(ShapeState.CENTER, cornersOf("c"))
        assertEquals(ShapeState.START, cornersOf("c.1", INNER))
        assertEquals(ShapeState.END, cornersOf("c.2", INNER))
    }

    @Test
    fun `a group in the place of a row continues the block`() = withScene(
        {
            ItemGroup {
                item { Row("a") }
                item { Group("b", "c") }
            }
        },
    ) {
        assertEquals(ShapeState.START, cornersOf("a"))
        assertEquals(ShapeState.CENTER, cornersOf("b"))
        assertEquals(ShapeState.END, cornersOf("c"))
    }

    @Test
    fun `a lazy group follows its items`() {
        var items by mutableStateOf(listOf("a", "b", "c"))
        withScene(
            {
                LazyColumn {
                    itemGroup(items, key = { it }) { Row(it) }
                    item { Row("other") }
                }
            },
        ) {
            assertEquals(
                listOf(ShapeState.START, ShapeState.CENTER, ShapeState.END),
                items.map { cornersOf(it) },
            )
            assertEquals(ShapeState.ALL, cornersOf("other"))
            items = listOf("b")
            advanceTimeBy(FRAME_MILLIS)
            assertEquals(ShapeState.ALL, cornersOf("b"))
        }
    }

    @Test
    fun `a lazy group is split by the items that are not rows`() {
        var items by mutableStateOf(listOf("a", "b", "#1", "c", "d", "e", "#2", "f"))
        withScene(
            {
                LazyColumn {
                    itemGroup(
                        items = items,
                        key = { it },
                        contentType = { it.startsWith("#") },
                        isRow = { !it.startsWith("#") },
                    ) { Row(it) }
                }
            },
        ) {
            val first = listOf(ShapeState.START, ShapeState.END)
            // Not a row, so it does not take the corners of the group.
            val section = ShapeState.ALL
            val second = listOf(ShapeState.START, ShapeState.CENTER, ShapeState.END)
            assertEquals(
                first + section + second + section + ShapeState.ALL,
                items.map { cornersOf(it) },
            )
            items = listOf("a", "b", "c")
            advanceTimeBy(FRAME_MILLIS)
            assertEquals(second, items.map { cornersOf(it) })
        }
    }

    @Test
    fun `a text field takes the corners of the group`() = withScene(
        {
            Column {
                Field("no-group")
                ItemGroup {
                    item { Field("a") }
                    item { Row("b") }
                    item { Field("c") { Row("c.content", INNER) } }
                }
            }
        },
    ) {
        assertEquals(ShapeState.ALL, cornersOf("no-group"))
        assertEquals(ShapeState.START, cornersOf("a"))
        assertEquals(ShapeState.CENTER, cornersOf("b"))
        assertEquals(ShapeState.END, cornersOf("c"))
        assertEquals(ShapeState.ALL, cornersOf("c.content", INNER))
    }
}

@Composable
private fun Group(
    vararg rows: String,
    color: Color = OUTER,
) {
    ItemGroup {
        rows.forEach { row ->
            item { Row(row, color) }
        }
    }
}

@Composable
private fun Row(
    tag: String,
    color: Color = OUTER,
) {
    FlatItemSimpleExpressive(
        modifier = Modifier.testTag(tag),
        backgroundColor = color,
        title = { Text(tag) },
    )
}

/** A text field with the color and the padding of a [Row]. */
@Composable
private fun Field(
    tag: String,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(surfaceVariant = OUTER),
    ) {
        FlatTextField(
            modifier = Modifier
                .testTag(tag)
                .padding(defaultFlatItemPaddingValues()),
            value = TextFieldModel(text = tag, onChange = {}),
            content = content,
        )
    }
}

/** The [ShapeState] that the row with the [tag] is drawn with. */
private fun ImageComposeScene.cornersOf(
    tag: String,
    color: Color = OUTER,
): Int {
    val bounds = boundsOfTag(tag)
    val pixels = render(frameTimeNanos).use { it.toComposeImageBitmap().asSkiaBitmap() }
    val left = bounds.left.toInt() + ROW_PADDING
    val isRow = { x: Int, y: Int -> pixels.getColor(x, y) == color.toArgb() }
    val right = bounds.right.toInt() - ROW_PADDING - CORNER_OFFSET - 1
    assertTrue(isRow(right, bounds.center.y.toInt()), "The row $tag is not there")
    // A point that is inside of a small corner, and outside of a large one.
    val top = isRow(left + CORNER_OFFSET, bounds.top.toInt() + ROW_MARGIN_TOP + CORNER_OFFSET)
    val bottom = isRow(left + CORNER_OFFSET, bounds.bottom.toInt() - ROW_MARGIN_BOTTOM - CORNER_OFFSET - 1)
    return (if (top) 0 else ShapeState.START) or (if (bottom) 0 else ShapeState.END)
}
