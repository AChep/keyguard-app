package com.artemchep.keyguard.feature.filepicker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FilePickerEffectTest {
    @Test
    fun `icon picker includes all supported image extensions`() {
        assertEquals(
            setOf("png", "jpg", "jpeg", "webp"),
            mimeTypesToExtensions(FilePickerIntent.mimeTypesIcon.asIterable()),
        )
    }

    @Test
    fun `deduplicates mixed mime types`() {
        assertEquals(
            setOf("png", "jpg", "jpeg"),
            mimeTypesToExtensions(
                listOf(
                    "image/png",
                    "image/jpeg",
                    "image/jpg",
                    "image/png",
                ),
            ),
        )
    }

    @Test
    fun `returns null when no supported mime types are present`() {
        assertNull(
            mimeTypesToExtensions(listOf("application/json")),
        )
    }
}
