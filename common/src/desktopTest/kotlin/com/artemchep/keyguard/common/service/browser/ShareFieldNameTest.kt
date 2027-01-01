package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShareFieldNameTest {
    @Test
    fun onlyLongFieldNamesGetAPreview() {
        val exact = "a".repeat(512)
        assertNull(ReceiveField(exact).labelPreview)
        assertNull(WebRow(exact, "value").labelPreview)
        val name = exact + "b".repeat(240 * 1024)
        val send = WebRow(name, "value")
        val received = ReceiveField(name, "value")
        assertEquals("$exact…", send.labelPreview)
        assertEquals(send.labelPreview, received.labelPreview)
        assertEquals(name, send.label)
        assertEquals(name, received.label)
        assertNull(WebRow(name, "Account", type = DSecret.Type.Login).labelPreview)
        assertNull(WebRow(name, "", bytes = 42).labelPreview)
    }

    @Test
    fun previewsEndBeforeASplitCharacter() {
        val prefix = "a".repeat(511)
        for (cluster in listOf("e\u0301", "🙂", "a\u0308\u0301")) {
            assertEquals("$prefix…", shareFieldNamePreview(prefix + cluster + "tail"))
        }
        assertEquals("…", shareFieldNamePreview("e" + "\u0301".repeat(600)))
    }
}
