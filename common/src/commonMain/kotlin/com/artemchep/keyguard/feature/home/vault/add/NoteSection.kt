package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.noteItem
import kotlinx.coroutines.flow.map

internal val AddRoute.Args.noteId: String
    get() = when (editorType) {
        DSecret.Type.SecureNote, DSecret.Type.GpgKey -> VaultScalars.notes.id
        else -> "misc.note"
    }

internal suspend fun VaultPage.noteItems(markdown: Boolean): List<EditorItem> = with(fields) {
    val id = args.noteId
    val primary = id == VaultScalars.notes.id
    val handle = form.controls[VaultScalars.notes]
    val note = noteItem(handle, markdown, id)
    val suggestions = mergeSuggestionItem(
        prefix = if (primary) "notes" else id,
        key = "note",
        args = args,
        getSuggestion = { it.notes },
        selectedFlow = handle.sink.map { it.text },
        onClick = handle::setText,
    )
    listOfNotNull(EditorItem.Section("misc").takeUnless { primary }, note, suggestions)
}
