package com.artemchep.keyguard.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The widths of a segmented bar's segments: each its share of the bar, none below the minimum,
 * and together the whole of it.
 */
class SegmentedBarTest {
    @Test
    fun `each segment takes its share`() {
        val widths = segmentWidths(listOf(6f, 3f, 1f), available = 100f, minWidth = 5f)
        assertEquals(3, widths.size)
        listOf(60f, 30f, 10f).zip(widths).forEach { (expected, width) ->
            assertEquals(expected, width, 0.001f)
        }
    }

    @Test
    fun `a small segment is raised to the minimum, and the others give it up in proportion`() {
        val widths = segmentWidths(listOf(990f, 9f, 1f), available = 100f, minWidth = 10f)
        assertEquals(3, widths.size)
        assertEquals(listOf(10f, 10f), widths.drop(1))
        assertEquals(80f, widths[0], 0.001f)
    }

    @Test
    fun `where all do not fit at the minimum, each gets an equal share at most`() {
        val widths = segmentWidths(listOf(1_000f, 1f, 1f, 1f), available = 40f, minWidth = 20f)
        assertEquals(4, widths.size)
        widths.forEach { assertEquals(10f, it, 0.001f) }
    }

    @Test
    fun `the widths fill the bar, and none is below the minimum`() {
        listOf(
            listOf(1f),
            listOf(1f, 1f),
            listOf(500f, 3f, 2f, 1f),
            listOf(0.001f, 0.002f, 1f),
            // Raising the last one takes the middle one below the minimum.
            listOf(86f, 13f, 1f),
        ).forEach { values ->
            val widths = segmentWidths(values, available = 48f, minWidth = 6f)
            assertEquals(48f, widths.sum(), 0.001f, "$values")
            assertTrue(widths.all { it >= 6f }, "$values: $widths")
        }
    }
}
