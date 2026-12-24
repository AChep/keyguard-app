@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.artemchep.keyguard.ui.wizard.WizardPreview
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScaffoldLazyColumnWidthSceneTest {
    @Test
    fun `items fill a narrow window`() = widthScene(windowWidth = 360) {
        assertItem(left = 0, right = 360)
    }

    @Test
    fun `items stop at the limit on a wide window`() = widthScene(windowWidth = 1280) {
        assertItem(left = 0, right = 768)
        // The list itself takes the whole window.
        assertEquals(1280f, boundsOfTag(LIST).width)
    }

    @Test
    fun `items start at the right edge in a right-to-left layout`() = widthScene(
        windowWidth = 1280,
        layoutDirection = LayoutDirection.Rtl,
    ) {
        assertItem(left = 1280 - 768, right = 1280)
    }

    @Test
    fun `items fill a wide window without a limit`() = widthScene(
        windowWidth = 1280,
        maxContentWidth = Dp.Unspecified,
    ) {
        assertItem(left = 0, right = 1280)
    }

    @Test
    fun `the limit does not count the padding of the content`() {
        val insets = WindowInsets(left = 100, right = 20)
        widthScene(windowWidth = 1280, insets = insets) {
            assertItem(left = 100, right = 100 + 768)
        }
        widthScene(windowWidth = 1280, insets = insets, layoutDirection = LayoutDirection.Rtl) {
            assertItem(left = 1280 - 20 - 768, right = 1280 - 20)
        }
        widthScene(windowWidth = 800, insets = insets) {
            assertItem(left = 100, right = 780)
        }
    }

    @Test
    fun `items follow the width of the window`() {
        var width by mutableStateOf(1280.dp)
        widthScene(windowWidth = 1280, listWidth = { width }) {
            assertItem(left = 0, right = 768)
            width = 600.dp
            advanceTimeBy(FRAME_MILLIS)
            assertItem(left = 0, right = 600)
            width = 1000.dp
            advanceTimeBy(FRAME_MILLIS)
            assertItem(left = 0, right = 768)
        }
    }

    @Test
    fun `the wheel scrolls the list next to the items`() {
        val listState = LazyListState()
        widthScene(windowWidth = 1280, listState = listState) {
            val position = Offset(x = 1200f, y = 300f)
            sendPointerEvent(PointerEventType.Move, position)
            sendPointerEvent(PointerEventType.Scroll, position, scrollDelta = Offset(0f, 5f))
            advanceTimeBy(1000L)
            assertTrue(listState.canScrollBackward)
        }
    }

    private fun widthScene(
        windowWidth: Int,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        maxContentWidth: Dp = screenMaxWidth,
        insets: WindowInsets = WindowInsets(0),
        listWidth: () -> Dp = { windowWidth.dp },
        listState: LazyListState = LazyListState(),
        block: ImageComposeScene.() -> Unit,
    ) = SwingUtilities.invokeAndWait {
        keyboardScene(
            width = windowWidth,
            height = 600,
            layoutDirection = layoutDirection,
        ) {
            WizardPreview {
                Box(
                    modifier = Modifier.width(listWidth()),
                ) {
                    ScaffoldLazyColumn(
                        topAppBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(),
                        contentWindowInsets = insets,
                        listModifier = Modifier.testTag(LIST),
                        listState = listState,
                        maxContentWidth = maxContentWidth,
                    ) {
                        item {
                            Box(Modifier.fillMaxWidth().height(ITEM_HEIGHT).testTag(ITEM))
                        }
                        item {
                            Box(Modifier.fillParentMaxWidth().height(ITEM_HEIGHT).testTag(PARENT_WIDTH_ITEM))
                        }
                        items(ITEM_COUNT) {
                            Box(Modifier.fillMaxWidth().height(ITEM_HEIGHT))
                        }
                    }
                }
            }
        }.use { scene ->
            scene.draw()
            scene.block()
        }
    }

    private fun ImageComposeScene.assertItem(
        left: Int,
        right: Int,
    ) {
        listOf(ITEM, PARENT_WIDTH_ITEM).forEach { tag ->
            val bounds = boundsOfTag(tag)
            assertEquals(left.toFloat() to right.toFloat(), bounds.left to bounds.right, tag)
        }
    }

    private companion object {
        const val LIST = "list"
        const val ITEM = "item"
        const val PARENT_WIDTH_ITEM = "parent-width-item"
        const val ITEM_COUNT = 30
        const val FRAME_MILLIS = 100L
        val ITEM_HEIGHT = 48.dp
    }
}
