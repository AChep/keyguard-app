@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.use
import com.artemchep.keyguard.ui.ProvideScaffoldLocalValues
import com.artemchep.keyguard.ui.boundsOfTag
import com.artemchep.keyguard.ui.frameTimeNanos
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals

class SectionSceneTest {
    @Test
    fun `a section without a text is a gap on an expressive screen`() = assertSection(
        expected = GAP,
        expressive = true,
    )

    @Test
    fun `a section without a text is a line on a plain screen`() = assertSection(
        expected = LINE,
        expressive = false,
    )

    @Test
    fun `a caller can ask for a line or for a gap`() {
        assertSection(expected = LINE, expressive = true, divider = true)
        assertSection(expected = PLAIN_GAP, expressive = false, divider = false)
    }

    @Test
    fun `a divider is a line on any screen`() {
        listOf(true, false).forEach { expressive ->
            withScene(
                {
                    ProvideScaffoldLocalValues(expressive) {
                        Column { SectionDivider(modifier) }
                    }
                },
            ) {
                assertEquals(LINE, separator())
            }
        }
    }

    private fun assertSection(
        expected: Separator,
        expressive: Boolean,
        divider: Boolean? = null,
    ) = withScene(
        {
            ProvideScaffoldLocalValues(expressive) {
                Column {
                    if (divider != null) {
                        Section(modifier, divider = divider)
                    } else {
                        Section(modifier)
                    }
                }
            }
        },
    ) {
        assertEquals(expected, separator())
    }

    /** What is drawn in the place of the separator, read from the pixels. */
    private fun ImageComposeScene.separator(): Separator {
        val bounds = boundsOfTag(TAG)
        val pixels = render(frameTimeNanos).use { it.toComposeImageBitmap().asSkiaBitmap() }
        val top = bounds.top.toInt()
        val x = bounds.center.x.toInt()
        val background = pixels.getColor(x, top)
        return Separator(
            height = bounds.height.toInt(),
            line = (0 until bounds.height.toInt()).filter { pixels.getColor(x, top + it) != background },
        )
    }

    /** The [height], and the rows of pixels with a [line] in them. */
    private data class Separator(
        val height: Int,
        val line: List<Int>,
    )

    private companion object {
        const val TAG = "separator"

        // A gap has no width of its own, and then no bounds.
        val modifier = Modifier
            .testTag(TAG)
            .fillMaxWidth()

        // A row adds 3 dp, so together it is the gutter: 16 dp, or 8 dp on a plain screen.
        val GAP = Separator(height = 13, line = emptyList())
        val PLAIN_GAP = Separator(height = 5, line = emptyList())
        val LINE = Separator(height = 17, line = listOf(8))
    }
}
