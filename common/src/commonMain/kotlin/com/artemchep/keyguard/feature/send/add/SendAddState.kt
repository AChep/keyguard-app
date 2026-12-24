package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.model.EditorOwnership
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.presentation.editor.EditorAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

data class SendAddState(
    val title: String = "",
    val ownership: Ownership,
    val sideEffects: SideEffects = SideEffects(),
    val actions: List<EditorAction> = emptyList(),
    val items: List<EditorItem> = emptyList(),
    val editor: EditorState = EditorState(),
    val onSave: (() -> Unit)? = null,
) {
    data class SideEffects(
        val filePickerIntentFlow: Flow<FilePickerIntent<*>> = emptyFlow(),
    )

    data class Ownership(
        val data: Data,
        val ui: EditorOwnership,
    ) {
        data class Data(
            val accountId: String?,
        )
    }
}
