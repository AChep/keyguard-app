package com.artemchep.keyguard.design

import com.artemchep.keyguard.design.catalog.catalogEntries
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesignCatalogTest {
    @Test
    fun `every entry draws on a phone and on a desktop`() {
        val failures = mutableListOf<String>()
        SwingUtilities.invokeAndWait {
            catalogEntries.forEach { entry ->
                listOf(DesignVariant.Phone, DesignVariant.Desktop).forEach { variant ->
                    val problem = runCatching {
                        renderDesign(variant, content = entry.content) { image, _ -> image.contentHeight() }
                    }.fold(
                        onSuccess = { height -> "drew nothing".takeIf { height == 0 } },
                        onFailure = { it.stackTraceToString() },
                    )
                    if (problem != null) failures += "${entry.id} ${variant.id}: $problem"
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun `entries have different ids`() {
        assertEquals(catalogEntries.distinctBy { it.id }, catalogEntries)
    }
}
