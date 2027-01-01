package com.artemchep.keyguard.copy

import platform.AppKit.NSPasteboardTypeString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ItemReceiveClipboardTest {
    @Test
    fun refusingTheConcealmentMarkerPreventsTheTextWrite() {
        val calls = mutableListOf<String>()
        val copied = ClipboardServiceMacos.writeClipboardText("value", concealed = true) { text, type ->
            calls += type
            assertEquals("", text)
            false
        }
        assertFalse(copied)
        assertEquals(listOf("org.nspasteboard.ConcealedType"), calls)
    }

    @Test
    fun failureToWriteTextIsReportedEvenIfTheMarkerSucceeded() {
        for (concealed in listOf(true, false)) {
            assertFalse(
                ClipboardServiceMacos.writeClipboardText("value", concealed) { _, type ->
                    type != NSPasteboardTypeString
                },
            )
            assertTrue(ClipboardServiceMacos.writeClipboardText("value", concealed) { _, _ -> true })
        }
    }
}
