package com.artemchep.keyguard.ui.toolbar.material

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TitleFadeTest {
    /** Titles that differ never show as a double image. */
    @Test
    fun theTitlesNeverShowTogether() {
        for (step in 0..1000) {
            val fraction = step / 1000f
            val both = minOf(expandedTitleAlpha(fraction), collapsedTitleAlpha(fraction))
            assertEquals(0f, both, "Both titles show at fraction=$fraction")
        }
    }

    /** The bar looks empty only for a moment around the hand-off. */
    @Test
    fun theBarIsEmptyOnlyBriefly() {
        for (step in 0..1000) {
            val fraction = step / 1000f
            if (abs(fraction - 0.5f) < 0.05f) continue
            val shown = maxOf(expandedTitleAlpha(fraction), collapsedTitleAlpha(fraction))
            assertTrue(shown >= 0.3f, "The bar is empty at fraction=$fraction: $shown")
        }
    }

    @Test
    fun atRestOnlyOneTitleShows() {
        assertEquals(1f, expandedTitleAlpha(0f))
        assertEquals(0f, collapsedTitleAlpha(0f))
        assertEquals(0f, expandedTitleAlpha(1f))
        assertEquals(1f, collapsedTitleAlpha(1f))
    }
}
