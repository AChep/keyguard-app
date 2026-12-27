@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.ui.scrollbar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.frameTimeNanos
import com.artemchep.keyguard.ui.keyboardScene
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.theme.plainLightColorScheme
import com.artemchep.keyguard.ui.wizard.WizardPreview
import com.artemchep.keyguard.ui.writeReportPng
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Drags the thumb of a list with sections, as the vault and
 * send lists have, and saves the frames to `build/scrollbar-sections`.
 */
@Suppress("TooManyFunctions")
class ScrollbarSectionLabelSceneTest {
    companion object {
        private const val DENSITY = 2
        private const val WIDTH_DP = 360
        private const val HEIGHT_DP = 640

        /** The center of the thumb, which is 6 dp wide and 4 dp from the edge. */
        private const val THUMB_X_DP = WIDTH_DP - 7f

        private const val THUMB_LEFT_DP = THUMB_X_DP - 3f

        /** Inside the wide handle, but left of the thumb. */
        private const val HANDLE_X_DP = WIDTH_DP - 40f

        private const val FAB_TAG = "fab"
        private val FAB_COLOR = Color.Red

        private const val BOTTOM_BAR_HEIGHT_DP = 80

        /** The rows of a section, after its header. */
        private const val SECTION_ROWS = 12
    }

    private fun items(
        labels: List<String>,
        lastSectionRows: Int,
    ) = labels.flatMapIndexed { index, label ->
        val rows = if (index == labels.lastIndex) lastSectionRows else SECTION_ROWS
        listOf("#$label") + (1..rows).map { "$label item $it" }
    }

    @Test
    fun draggingTheThumbShowsTheSectionOfTheItemAtTheThumb() = withList("letters") {
        reveal()
        assertTrue(labels().isEmpty(), "No label before the drag")

        drag(fromY = 30f, toY = 300f)
        snapshot("dragging")
        val layoutInfo = listState.layoutInfo
        val anchor = assertNotNull(layoutInfo.window(listState.firstVisibleItemIndex))
            .anchorIndex(layoutInfo.totalItemsCount)
        val expected = (sections.labelAt(anchor) as TextHolder.Value).data
        assertEquals(listOf(expected), labels())
        assertTrue(listState.firstVisibleItemIndex > 0, "The drag scrolls the list")

        release(y = 300f)
        advanceTimeBy(500L)
        assertTrue(labels().isEmpty(), "No label after the drag")
    }

    @Test
    fun longLabelsFitNextToTheThumb() = withList(
        name = "dates",
        labels = listOf("December 2026", "November 2026", "October 2026", "September 2026")
            .flatMap { month -> List(4) { year -> month.replace("2026", "${2026 - year}") } },
        dark = true,
    ) {
        reveal()
        drag(fromY = 30f, toY = 420f)
        snapshot("dragging")
        val label = scene.nodeWithText(assertNotNull(labels().singleOrNull(), "One label"))
        assertWhole(label)
        val bounds = label.boundsInRoot
        assertEquals(label.size.width.toFloat(), bounds.width, 1f, "The edge of the screen cuts the label")
        assertTrue(bounds.right <= THUMB_LEFT_DP * DENSITY, "The label at $bounds covers the thumb")
    }

    @Test
    fun aMouseShowsTheLabelBesideTheThumb() {
        fun labelCenterY(type: PointerType): Float {
            var y = Float.NaN
            withList(
                name = "pointer-${type.toString().lowercase()}",
                pointerType = type,
            ) {
                reveal()
                drag(fromY = 30f, toY = 300f)
                snapshot("dragging")
                val label = assertNotNull(labels().singleOrNull(), "One label")
                y = scene.nodeWithText(label).boundsInRoot.center.y / DENSITY
            }
            return y
        }

        val touchY = labelCenterY(PointerType.Touch)
        val mouseY = labelCenterY(PointerType.Mouse)
        // A finger would cover the label beside the
        // thumb, so for a touch it is half a bubble up.
        val shift = mouseY - touchY
        assertTrue(shift in 40f..48f, "The label for a mouse is $shift dp lower")
    }

    @Test
    fun theTrackLeavesTouchesToTheList() = withList("track") {
        reveal()
        // Far below the thumb, at the edge of a row.
        click(x = THUMB_X_DP, y = 500f)
        assertEquals(1, clicks.size, "The row under the track gets the click")
    }

    @Test
    fun theVisibleScrollbarHasAWideHandle() = withList("handle") {
        reveal()
        drag(fromY = 30f, toY = 300f)
        release(y = 300f)
        // The thumb stays visible for a while: grab
        // it again, left of its visible part.
        advanceTimeBy(300L)
        drag(fromY = 300f, toY = 400f, x = HANDLE_X_DP)
        assertEquals(1, labels().size, "The wide handle grabs the thumb")
        release(y = 400f, x = HANDLE_X_DP)

        // Once hidden, the same touch goes to the row.
        advanceTimeBy(3_000L)
        assertTrue(labels().isEmpty())
        click(x = HANDLE_X_DP, y = 400f)
        assertEquals(1, clicks.size, "The row gets the click once the scrollbar hides")
    }

    @Test
    fun theLabelShowsAboveTheFab() = withList("fab", fab = true) {
        reveal()
        // To the bottom, where the bubble meets the FAB.
        drag(fromY = 30f, toY = HEIGHT_DP.toFloat())
        snapshot("dragging")
        val label = assertNotNull(labels().singleOrNull(), "One label")

        // Right of the letter, near the sharp corner of the
        // bubble, on its background.
        val text = scene.nodeWithText(label).boundsInRoot
        val point = Offset(text.right + 4f * DENSITY, text.bottom)
        val fab = scene.mergedNodes()
            .first { it.config.getOrNull(SemanticsProperties.TestTag) == FAB_TAG }
            .boundsInRoot
        assertTrue(fab.contains(point), "The bubble at $point overlaps the FAB at $fab")

        val color = pixel(point)
        assertNotEquals(FAB_COLOR, color, "The FAB covers the bubble")
        assertEquals(plainLightColorScheme().primary, color, "The bubble is on top")
    }

    @Test
    fun draggingTheThumbToTheBottomScrollsToTheEnd() = withList(
        name = "end",
        fab = true,
        bottomBar = true,
    ) {
        reveal()
        // Past the end of the track, which ends at the bottom bar.
        drag(fromY = 30f, toY = HEIGHT_DP.toFloat())
        snapshot("dragging")
        assertFalse(listState.canScrollForward, "The list is at its end")
    }

    @Test
    fun draggingTheThumbToTheBottomShowsTheLastSection() = withList(
        name = "last",
        // Too short to ever reach the top of the screen.
        lastSectionRows = 2,
        fab = true,
        bottomBar = true,
    ) {
        reveal()
        drag(fromY = 30f, toY = HEIGHT_DP.toFloat())
        snapshot("dragging")
        assertFalse(listState.canScrollForward, "The list is at its end")
        assertEquals(listOf("Z"), labels())
    }

    private fun withList(
        name: String,
        labels: List<String> = ('A'..'Z').map(Char::toString),
        lastSectionRows: Int = SECTION_ROWS,
        dark: Boolean = false,
        fab: Boolean = false,
        bottomBar: Boolean = false,
        // As on a phone.
        pointerType: PointerType = PointerType.Touch,
        block: SceneScope.() -> Unit,
    ) {
        val items = items(labels, lastSectionRows)
        val sections = assertNotNull(scrollbarSectionsOf(items))
        val listState = LazyListState()
        val clicks = mutableListOf<String>()
        SwingUtilities.invokeAndWait {
            keyboardScene(
                width = WIDTH_DP * DENSITY,
                height = HEIGHT_DP * DENSITY,
                density = Density(DENSITY.toFloat()),
            ) {
                WizardPreview(dark = dark) {
                    SceneContent(
                        fab = fab,
                        bottomBar = bottomBar,
                        listState = listState,
                        sections = sections,
                        items = items,
                        onClick = { clicks += it },
                    )
                }
            }.use { scene ->
                SceneScope(name, scene, listState, sections, clicks, pointerType).apply {
                    advanceTimeBy(100L)
                    block()
                }
            }
        }
    }

    /**
     * The list in a scaffold with a FAB, as on the vault and
     * send screens, or the list with its scrollbar alone. The
     * scaffold may have an opaque bottom bar too.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SceneContent(
        fab: Boolean,
        bottomBar: Boolean,
        listState: LazyListState,
        sections: ScrollbarSections,
        items: List<String>,
        onClick: (String) -> Unit,
    ) {
        if (fab) {
            ScaffoldLazyColumn(
                topAppBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(),
                bottomBar = {
                    if (bottomBar) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(BOTTOM_BAR_HEIGHT_DP.dp)
                                .background(Color.DarkGray),
                        )
                    }
                },
                // As on the real screens: the list
                // leaves a gap for the FAB at its end.
                floatingActionState = rememberUpdatedState(FabState(onClick = {}, model = null)),
                floatingActionButton = {
                    FloatingActionButton(
                        modifier = Modifier.testTag(FAB_TAG),
                        onClick = {},
                        containerColor = FAB_COLOR,
                    ) {}
                },
                listState = listState,
                scrollbarSections = sections,
            ) {
                sectionedItems(items, onClick)
            }
        } else {
            LazyColumnScrollbar(
                modifier = Modifier.fillMaxSize(),
                listState = listState,
                // As on a phone: only the thumb is grabbed.
                selectionMode = ScrollbarSelectionMode.Thumb,
                sections = sections,
                contentPadding = PaddingValues(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                ) {
                    sectionedItems(items, onClick)
                }
            }
        }
    }

    private fun LazyListScope.sectionedItems(
        items: List<String>,
        onClick: (String) -> Unit,
    ) {
        items(items) { item ->
            if (item.startsWith("#")) {
                Text(
                    modifier = Modifier.padding(16.dp),
                    text = "Section ${item.removePrefix("#")}",
                    style = MaterialTheme.typography.labelLarge,
                )
            } else {
                Text(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onClick(item) }
                        .padding(16.dp),
                    text = item,
                )
            }
        }
    }

    private class SceneScope(
        val name: String,
        val scene: ImageComposeScene,
        val listState: LazyListState,
        val sections: ScrollbarSections,
        val clicks: List<String>,
        val pointerType: PointerType,
    ) {
        fun advanceTimeBy(millis: Long) = scene.advanceTimeBy(millis)

        private fun position(x: Float, y: Float) = Offset(x * DENSITY, y * DENSITY)

        private fun send(
            type: PointerEventType,
            x: Float,
            y: Float,
            pressed: Boolean,
            pointerType: PointerType = this.pointerType,
        ) {
            scene.sendPointerEvent(
                eventType = type,
                position = position(x, y),
                timeMillis = scene.frameTimeNanos / 1_000_000L,
                type = pointerType,
                buttons = PointerButtons(isPrimaryPressed = pressed),
                button = PointerButton.Primary.takeIf { type != PointerEventType.Move },
            )
            advanceTimeBy(16L)
        }

        /**
         * Turns the mouse wheel by a notch. The scrollbar shows while the
         * list scrolls, and slides off the edge a while after.
         */
        fun reveal() {
            scene.sendPointerEvent(
                eventType = PointerEventType.Scroll,
                position = position(WIDTH_DP / 2f, HEIGHT_DP / 2f),
                scrollDelta = Offset(0f, 1f),
            )
            advanceTimeBy(300L)
        }

        /** Presses at [fromY] and moves to [toY], without a release. */
        fun drag(fromY: Float, toY: Float, x: Float = THUMB_X_DP) {
            send(PointerEventType.Press, x, fromY, pressed = true)
            val steps = 12
            for (i in 1..steps) {
                val y = fromY + (toY - fromY) * i / steps
                send(PointerEventType.Move, x, y, pressed = true)
            }
            advanceTimeBy(200L)
        }

        fun release(y: Float, x: Float = THUMB_X_DP) {
            send(PointerEventType.Release, x, y, pressed = false)
        }

        /** A mouse click: the scene does not turn a touch into a click. */
        fun click(x: Float, y: Float) {
            send(PointerEventType.Press, x, y, pressed = true, PointerType.Mouse)
            send(PointerEventType.Release, x, y, pressed = false, PointerType.Mouse)
            advanceTimeBy(100L)
        }

        /** The texts on screen that are a label, not a row of the list. */
        fun labels(): List<String> = scene.mergedNodes()
            .flatMap { it.texts() }
            .filter { text -> !text.startsWith("Section ") && " item " !in text }

        /** The color of the pixel at the [point], in pixels. */
        fun pixel(point: Offset): Color = scene.render(scene.frameTimeNanos).use { image ->
            image.toComposeImageBitmap()
                .toPixelMap()[point.x.toInt(), point.y.toInt()]
        }

        fun snapshot(step: String) {
            scene.render(scene.frameTimeNanos).use { image ->
                image.writeReportPng("build/scrollbar-sections/$name-$step.png")
            }
        }
    }
}
