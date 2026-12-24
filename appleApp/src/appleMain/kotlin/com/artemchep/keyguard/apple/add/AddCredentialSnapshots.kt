package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.feature.editor.model.EditorItem

internal fun AddFormSnapshotBuilder.titleSnapshot(item: EditorItem.Title): AddItemSnapshot {
    val m = item.state.value
    return snapshot(item.id, AddItemKind.TITLE, fields = listOf(textField(item.id, m, null, false, false)))
}

internal fun AddFormSnapshotBuilder.usernameSnapshot(item: EditorItem.Username): AddItemSnapshot {
    val st = item.state.value
    return snapshot(
        item.id,
        AddItemKind.USERNAME,
        fields = listOf(
            textField(
                item.id,
                st.value,
                null,
                false,
                false,
                autofill = AddAutofillSnapshot(username = true, password = false, uris = autofillUris),
            ),
        ),
    )
}

internal fun AddFormSnapshotBuilder.passwordSnapshot(item: EditorItem.Password): AddItemSnapshot {
    val m = item.state.value
    return snapshot(
        item.id,
        AddItemKind.PASSWORD,
        title = item.label,
        fields = listOf(
            textField(
                item.id,
                m,
                item.label,
                true,
                false,
                autofill = AddAutofillSnapshot(username = false, password = true, uris = autofillUris),
            ),
        ),
    )
}

internal fun AddFormSnapshotBuilder.textSnapshot(item: EditorItem.Text): AddItemSnapshot {
    val st = item.state.value
    return snapshot(
        item.id,
        AddItemKind.TEXT,
        title = st.label,
        fields = listOf(textField(item.id, st.value, st.label, false, !st.singleLine, purpose = st.purpose)),
    )
}

internal fun AddFormSnapshotBuilder.noteSnapshot(item: EditorItem.Note): AddItemSnapshot {
    val m = item.state.value
    return snapshot(item.id, AddItemKind.NOTE, fields = listOf(textField(item.id, m, null, false, true)))
}

internal fun AddFormSnapshotBuilder.totpSnapshot(item: EditorItem.Totp): AddItemSnapshot {
    val st = item.state.value
    val scanId = st.onScanned?.let { onScanned ->
        val id = "${item.id}:scan"
        totpScanHandlers[id] = onScanned
        id
    }
    return snapshot(
        item.id,
        AddItemKind.TOTP,
        fields = listOf(textField(item.id, st.value, null, false, false)),
        totpScanId = scanId,
    )
}

internal fun AddFormSnapshotBuilder.urlSnapshot(item: EditorItem.Url): AddItemSnapshot {
    val st = item.state.value
    return snapshot(
        item.id,
        AddItemKind.URL,
        fields = listOf(textField(item.id, st.text, st.label, false, false)),
        enumValue = st.matchTypeTitle,
        options = actionList("${item.id}:match", st.options),
        actions = actionList("${item.id}:opt", item.options),
    )
}
