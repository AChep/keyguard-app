@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)

package com.artemchep.keyguard.ui.toolbar.material

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.artemchep.keyguard.ui.theme.plainLightColorScheme
import com.artemchep.keyguard.ui.writeReportPng
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Compares the vendored toolbar with Material's `LargeFlexibleTopAppBar`.
 * It can save the frames of the titles' fade to `build/toolbar-morph`,
 * see [writeReportPng].
 */
class LargeTwoRowsToolbarTest {
    companion object {
        private const val DENSITY = 2
        private const val WIDTH_DP = 360
        private const val HEIGHT_DP = 200

        private val TITLES = listOf(
            TitleCase.PlainText("Settings"),
            // Wraps when expanded, but fits when collapsed.
            TitleCase.PlainText("Autofill preferences"),
            TitleCase.PlainText("A long title that wraps onto a second line when expanded"),
            // As the account screen: the title does not use the toolbar's text style.
            TitleCase.IconAndStyledText("octocat@example.com"),
            // The label wraps when collapsed, so the titles differ in height.
            TitleCase.IconAndStyledText(
                text = "octocat@example.com",
                label = "my-keyguard-database-backup-2026-12.kdbx",
            ),
            // As the vault item screen: the text auto-sizes, which can not
            // tell its intrinsic size.
            TitleCase.IconAndSubcomposedText("GitHub"),
        )

        private val CASES = listOf(false, true).flatMap { rtl ->
            TITLES.map { title -> Case(rtl, title) }
        }

        private const val ICON_SIZE_DP = 40

        private const val STEPS = 40

        /** Shared by the tests: each of them runs in an instance of its own. */
        private var cachedCollapses: List<Collapse>? = null

        /** How far the collapsed title may move from where it rests: it drifts while it fades in. */
        private val MAX_DRIFT_PX = TitleDrift.value * DENSITY + 1f

        private const val TOOLBAR_TAG = "toolbar"
        private const val ICON_TAG = "icon"

        private fun fractionOf(step: Int) = step / STEPS.toFloat()
    }

    private data class Case(
        val rtl: Boolean,
        val title: TitleCase,
    )

    private class Collapse(
        val case: Case,
        /** The frame of each step. */
        val frames: List<Frame>,
    )

    private sealed interface TitleCase {
        /** The text of the title, to find it. */
        val text: String

        data class PlainText(override val text: String) : TitleCase

        data class IconAndStyledText(
            override val text: String,
            val label: String = "example.com",
        ) : TitleCase

        data class IconAndSubcomposedText(override val text: String) : TitleCase
    }

    private class Frame(
        /** Null if the test did not ask for them. */
        val pixels: IntArray?,
        /** Every semantics node. */
        val nodes: List<String>,
        /** The bar, its icons and its height offset limit. */
        val layout: List<String>,
        /** Where the visible title is drawn. */
        val title: TitleBounds?,
        /** Where the visible title's icon is drawn. */
        val icon: TitleBounds?,
        /** Where the bar is. */
        val bar: TitleBounds?,
    )

    /** At rest the bar looks the same as Material's. */
    @Test
    fun matchesMaterialAtRest() {
        val fractions = listOf(0f, 1f)
        for (case in CASES) {
            val expectedFrames = render(material = true, case, fractions, readPixels = true)
            val actualFrames = render(material = false, case, fractions, readPixels = true)
            fractions.forEachIndexed { index, fraction ->
                val name = "$case, fraction=$fraction"
                val expected = expectedFrames[index]
                val actual = actualFrames[index]
                assertEquals(expected.nodes, actual.nodes, "Semantics differ: $name")
                val expectedPixels = assertNotNull(expected.pixels, name)
                val actualPixels = assertNotNull(actual.pixels, name)
                val diff = expectedPixels.indices
                    .count { expectedPixels[it] != actualPixels[it] }
                assertEquals(0, diff, "Pixels differ: $name")
            }
        }
    }

    /** Only the titles move differently: the bar and its icons do not change. */
    @Test
    fun matchesMaterialLayoutWhileCollapsing() {
        val steps = 0..STEPS step 4
        for (collapse in collapses) {
            val material = render(material = true, collapse.case, steps.map(::fractionOf))
            steps.forEachIndexed { index, step ->
                assertEquals(
                    material[index].layout,
                    collapse.frames[step].layout,
                    "Layout differs: ${collapse.case}, fraction=${fractionOf(step)}",
                )
            }
        }
    }

    /**
     * The visible title moves only a little, and never faster than the
     * bar, so it never runs ahead of the finger. The expanded title stays
     * in place until the bar's bottom pushes it, the collapsed title
     * drifts into place. A title with an icon is tracked by its icon.
     */
    @Test
    fun theTitleMovesALittle() = forEachStep { name, fraction, rest, frame, previous ->
        val expected = assertNotNull(rest.icon ?: rest.title, name)
        val actual = assertNotNull(frame.icon ?: frame.title, name)
        val bar = assertNotNull(frame.bar, name)
        assertEquals(expected.left, actual.left, 0.5f, "The title moves sideways: $name")
        if (fraction < 0.5f) {
            // It stays in place until the bar's bottom pushes it.
            val pushed = frame.title!!.bottom >= bar.bottom - 1f
            assertTrue(
                pushed || abs(expected.top - actual.top) <= 1f,
                "The title moves on its own: $name, $expected -> $actual",
            )
        } else {
            assertTrue(
                abs(expected.top - actual.top) <= MAX_DRIFT_PX,
                "The title moves too far: $name, $expected -> $actual",
            )
        }
        // The visible title changes half-way, skip that step.
        if (previous != null && (fraction < 0.5f || fraction - 1f / STEPS >= 0.5f)) {
            val moved = abs((previous.icon ?: previous.title)!!.top - actual.top)
            val barMoved = abs(previous.bar!!.bottom - bar.bottom)
            assertTrue(
                moved <= barMoved + 1f,
                "The title is faster than the bar: $name, $moved > $barMoved",
            )
        }
    }

    /** The bar never cuts the visible title. */
    @Test
    fun theTitleStaysInsideTheBar() = forEachStep { name, _, rest, frame, _ ->
        val text = assertNotNull(frame.title, name)
        val bar = assertNotNull(frame.bar, name)
        assertTrue(text.bottom <= bar.bottom + 0.5f, "The bar cuts the title: $name")
        assertTrue(text.top >= bar.top - 0.5f, "The bar cuts the title: $name")
        // The bounds leave out what a row of the bar clips.
        val restText = assertNotNull(rest.title, name)
        assertEquals(restText.height, text.height, 0.5f, "A row cuts the title: $name")
    }

    /** The titles do not scale, so an icon in them keeps its size. */
    @Test
    fun theIconKeepsItsSize() = forEachStep { name, _, rest, frame, _ ->
        if (rest.icon == null) return@forEachStep
        val size = (ICON_SIZE_DP * DENSITY).toFloat()
        val icon = assertNotNull(frame.icon, name)
        assertEquals(size, icon.width, 0.5f, "The icon changes size: $name, $icon")
        assertEquals(size, icon.height, 0.5f, "The icon changes size: $name, $icon")
    }

    /**
     * The frames of our bar as it collapses, one for each of [STEPS],
     * for every case. A scene is slow to set up, so there is one per case.
     */
    private val collapses: List<Collapse>
        get() = cachedCollapses ?: CASES
            .map { case ->
                val title = case.title
                val frames = render(
                    material = false,
                    case = case,
                    fractions = (0..STEPS).map(::fractionOf),
                    save = "${case.rtl}-${title::class.simpleName}-${title.hashCode().toUInt()}",
                )
                Collapse(case, frames)
            }
            .also { cachedCollapses = it }

    /** Runs [block] for every frame of [collapses]. */
    private fun forEachStep(
        block: (name: String, fraction: Float, rest: Frame, frame: Frame, previous: Frame?) -> Unit,
    ) {
        for (collapse in collapses) {
            collapse.frames.forEachIndexed { step, frame ->
                val fraction = fractionOf(step)
                // The collapsed title's semantics take over half-way.
                val rest = if (fraction < 0.5f) collapse.frames.first() else collapse.frames.last()
                block(
                    "${collapse.case}, fraction=$fraction",
                    fraction,
                    rest,
                    frame,
                    collapse.frames.getOrNull(step - 1),
                )
            }
        }
    }

    /** Renders the bar collapsed by each of the [fractions], in one scene. */
    private fun render(
        material: Boolean,
        case: Case,
        fractions: List<Float>,
        readPixels: Boolean = false,
        save: String? = null,
    ): List<Frame> {
        val state = TopAppBarState(
            initialHeightOffsetLimit = -Float.MAX_VALUE,
            initialHeightOffset = 0f,
            initialContentOffset = 0f,
        )
        return ImageComposeScene(
            width = WIDTH_DP * DENSITY,
            height = HEIGHT_DP * DENSITY,
            density = Density(DENSITY.toFloat()),
            layoutDirection = if (case.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            MaterialTheme(colorScheme = plainLightColorScheme()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Magenta),
                ) {
                    Toolbar(material, case.title, state)
                }
            }
        }.use { scene ->
            // The first frame measures the bar and sets the height offset limit.
            scene.render(0).close()
            val limit = state.heightOffsetLimit
            fractions.mapIndexed { index, fraction ->
                // A frame between two pixels leaves the limit rounded.
                state.heightOffsetLimit = limit
                state.heightOffset = limit * fraction
                scene.render((index + 1) * 1_000_000_000L).use { image ->
                    if (save != null) {
                        val name = index.toString().padStart(2, '0')
                        image.writeReportPng("build/toolbar-morph/$save/$name.png")
                    }
                    toFrame(
                        nodes = scene.semanticsOwners
                            .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) },
                        pixels = if (readPixels) {
                            image.toComposeImageBitmap().toPixelMap().buffer
                        } else {
                            null
                        },
                        title = case.title,
                        heightOffsetLimit = state.heightOffsetLimit,
                    )
                }
            }
        }
    }

    private fun toFrame(
        nodes: List<SemanticsNode>,
        pixels: IntArray?,
        title: TitleCase,
        heightOffsetLimit: Float,
    ) = Frame(
        pixels = pixels,
        // Material's rows clip to their bounds, which adds nodes
        // that only tell their shape.
        nodes = nodes
            .filter { node ->
                node.config.any { it.key.name != "Shape" } ||
                    node.config.isClearingSemantics
            }
            .map(::describe),
        layout = nodes
            .filter {
                it.config.getOrNull(SemanticsProperties.TestTag) == TOOLBAR_TAG ||
                    SemanticsProperties.ContentDescription in it.config
            }
            .map(::describe) + "limit=$heightOffsetLimit",
        title = nodes
            .filterNot(::isHidden)
            .firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                    .any { it.text == title.text }
            }
            ?.boundsInRoot
            ?.let { TitleBounds(it.left, it.top, it.right, it.bottom) },
        icon = nodes
            .filterNot(::isHidden)
            .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == ICON_TAG }
            ?.boundsInRoot
            ?.let { TitleBounds(it.left, it.top, it.right, it.bottom) },
        bar = nodes
            .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == TOOLBAR_TAG }
            ?.boundsInRoot
            ?.let { TitleBounds(it.left, it.top, it.right, it.bottom) },
    )

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Toolbar(
        material: Boolean,
        title: TitleCase,
        state: TopAppBarState,
    ) {
        val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(state)
        val colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.White,
            scrolledContainerColor = Color.LightGray,
        )
        val titleContent = @Composable { Title(title) }
        val navigationIcon = @Composable {
            IconButton(onClick = {}) {
                Icon(Icons.Outlined.Close, contentDescription = "Close")
            }
        }
        val actions = @Composable {
            IconButton(onClick = {}) {
                Icon(Icons.Outlined.MoreVert, contentDescription = "More")
            }
        }
        if (material) {
            LargeFlexibleTopAppBar(
                modifier = Modifier.testTag(TOOLBAR_TAG),
                title = titleContent,
                navigationIcon = navigationIcon,
                actions = { actions() },
                windowInsets = WindowInsets(0),
                colors = colors,
                scrollBehavior = scrollBehavior,
            )
        } else {
            LargeTwoRowsToolbar(
                modifier = Modifier.testTag(TOOLBAR_TAG),
                title = titleContent,
                navigationIcon = navigationIcon,
                actions = { actions() },
                windowInsets = WindowInsets(0),
                colors = colors,
                scrollBehavior = scrollBehavior,
            )
        }
    }

    @Composable
    private fun Title(title: TitleCase) {
        when (title) {
            is TitleCase.PlainText -> Text(title.text)
            is TitleCase.IconAndStyledText -> Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon()
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(
                        text = title.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                    )
                    Text(
                        text = title.text,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                    )
                }
            }

            is TitleCase.IconAndSubcomposedText -> Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon()
                Spacer(Modifier.width(16.dp))
                BoxWithConstraints {
                    Text(title.text, maxLines = 2)
                }
            }
        }
    }

    @Composable
    private fun Icon() {
        Box(
            modifier = Modifier
                .testTag(ICON_TAG)
                .size(ICON_SIZE_DP.dp)
                .background(Color.Blue),
        )
    }

    /** Plain bounds, so that the frames compare by value. */
    private data class TitleBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width get() = right - left
        val height get() = bottom - top
    }
}

/** The title that is not shown has its semantics cleared. */
private fun isHidden(node: SemanticsNode): Boolean =
    generateSequence(node) { it.parent }.any { it.config.isClearingSemantics }

private fun describe(node: SemanticsNode): String {
    val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
        .joinToString { it.text }
    val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        .joinToString()
    // A hidden title is not shown and its semantics are cleared,
    // so where it is does not matter.
    val bounds = if (isHidden(node)) "hidden" else node.boundsInRoot.toString()
    return "[$texts|$description] $bounds"
}
