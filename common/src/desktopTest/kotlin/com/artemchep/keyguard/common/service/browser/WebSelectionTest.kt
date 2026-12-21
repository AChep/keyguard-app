package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.sharing.WebTransfer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebSelectionTest {
    @Test
    fun enforcesBothCountLimitsIndependently() {
        val fields = List(WebTransfer.MAX_FIELDS) { WebRow("Repeated label", "••••••") }
        val attachments = List(WebTransfer.MAX_FILES) { WebRow("file", "", 0L) }
        assertFalse(WebSelection(emptyList()).canReview)
        val full = WebSelection(fields + attachments)
        assertTrue(full.canReview)
        assertEquals(WebTransfer.MAX_FIELDS, full.fields)
        assertEquals(WebTransfer.MAX_FILES, full.files)
        assertFalse(WebSelection(fields + fields.first()).canReview)
        assertFalse(WebSelection(attachments + attachments.first()).canReview)
    }

    @Test
    fun sizeEstimateDoesNotRejectAFileBeforeDecryption() {
        val file = WebRow("file", "", WebTransfer.MAX_BYTES.toLong())
        val exact = WebSelection(listOf(file))
        assertFalse(exact.overEstimate)
        assertEquals(file.sizeLabel, exact.size)
        assertTrue(exact.size.endsWith("MiB"))
        val over = WebSelection(listOf(file, WebRow("extra", "", 1L)))
        assertTrue(over.overEstimate)
        assertTrue(over.canReview)
        assertTrue(WebSelection(List(2) { WebRow("file", "", Long.MAX_VALUE) }).overEstimate)
    }
}
