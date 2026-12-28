package com.artemchep.keyguard.feature.credentialexchange

import com.artemchep.keyguard.common.service.credentialexchange.CxfExportSkipReason
import com.artemchep.keyguard.common.service.credentialexchange.cxfExportSkips
import com.artemchep.keyguard.common.service.imports.ImportSkipReason
import com.artemchep.keyguard.common.service.imports.importSkips
import com.artemchep.keyguard.feature.credentialexchange.export.toNotes
import com.artemchep.keyguard.feature.imports.toNotes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The tally-to-warning-row wiring on both review screens: one row per counted
 * reason, in enum-declaration order — which is the order the user reads them in
 * — with a positive count.
 */
class CxfSkipNoteMappingTest {
    @Test
    fun `the import side turns every counted reason into exactly one row`() {
        val skips = importSkips(
            ImportSkipReason.Account to 4,
            ImportSkipReason.Otp to 2,
            ImportSkipReason.Item to 0,
            ImportSkipReason.Passkey to 1,
        )
        val notes = skips.toNotes()
        assertEquals(3, notes.size)
        assertEquals(listOf(1, 2, 4), notes.map { it.count })
        assertTrue(importSkips().toNotes().isEmpty())
    }

    @Test
    fun `an attributed reason becomes an expandable row listing its items`() {
        val skips = cxfExportSkips(CxfExportSkipReason.Attachment to 3).titled("Netflix") +
                cxfExportSkips(CxfExportSkipReason.Attachment to 1).titled("GitHub")
        val note = skips.toNotes().single()
        assertEquals("Attachment", note.id)
        assertEquals(4, note.count)
        assertEquals(
            listOf("Netflix" to 3, "GitHub" to 1),
            note.titles.map { it.text to it.count },
        )
        assertNotNull(note.onToggle)
        assertEquals(0, note.remainingCount)
    }

    @Test
    fun `a reason that attributed nothing offers no toggle`() {
        // Renders exactly as it did before notes could expand — no chevron on a
        // row that would open onto nothing.
        val note = importSkips(ImportSkipReason.Account to 2).toNotes().single()
        assertTrue(note.titles.isEmpty())
        assertNull(note.onToggle)
        assertFalse(note.expanded)
    }

    @Test
    fun `titles that fall short of the count leave a remainder`() {
        // Two items lost an item-level skip; only one of them had a readable
        // name. The row must not let one title imply it is the whole story.
        val skips = importSkips(ImportSkipReason.Item to 1).titled("Netflix") +
                importSkips(ImportSkipReason.Item to 2)
        val note = skips.toNotes().single()
        assertEquals(3, note.count)
        assertEquals(listOf("Netflix"), note.titles.map { it.text })
        assertEquals(2, note.remainingCount)
    }

    @Test
    fun `only the opened note reports itself expanded`() {
        val skips = importSkips(
            ImportSkipReason.Passkey to 1,
            ImportSkipReason.Otp to 1,
        ).titled("Netflix")
        val toggled = mutableListOf<String>()
        val notes = skips.toNotes(
            expandedIds = setOf(ImportSkipReason.Otp.name),
            onToggle = toggled::add,
        )
        assertEquals(
            listOf(false, true),
            notes.map { it.expanded },
            "expansion follows the id, not the position",
        )
        notes.first().onToggle?.invoke()
        assertEquals(listOf(ImportSkipReason.Passkey.name), toggled)
    }
}
