package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VaultItemNoteTest {
    @Test
    fun everyMarkdownNoteKeepsItsOwnText() = runTest {
        val parser = MarkdownParser()
        fun note(id: String, text: String) = VaultViewItem.Note(
            id = id,
            content = VaultViewItem.Note.Content.of(
                parser = parser,
                markdown = true,
                text = text,
            ),
        )

        // A send shows the notes of the item it sent and its own notes.
        val snapshots = buildVaultItemSnapshots(
            items = listOf(
                note("item.content.notes", "**Item** notes"),
                note("note.text", "Send notes"),
            ),
            leContext = LeContext(),
            actionHandlers = mutableMapOf(),
        )

        assertEquals(listOf("**Item** notes", "Send notes"), snapshots.map { it.text })
        assertTrue(snapshots.all { it.markdown })
    }
}
