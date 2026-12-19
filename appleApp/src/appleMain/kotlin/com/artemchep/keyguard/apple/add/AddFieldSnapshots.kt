package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.apple.model.toTagsSnapshot
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.localization.textResource

internal suspend fun AddFormSnapshotBuilder.fieldSnapshot(item: EditorItem.CustomField): AddItemSnapshot =
    when (val st = item.state.value) {
        is EditorItem.CustomField.State.Text -> snapshot(
            item.id,
            AddItemKind.FIELD_TEXT,
            fields = listOf(
                textField("${item.id}:name", st.label, null, false, false),
                textField("${item.id}:value", st.text, null, st.hidden, false),
            ),
            actions = actionList("${item.id}:opt", st.options + item.options),
        )

        is EditorItem.CustomField.State.Switch -> {
            st.onCheckedChange?.let { switchHandlers[item.id] = it }
            snapshot(
                item.id,
                AddItemKind.FIELD_SWITCH,
                fields = listOf(textField("${item.id}:name", st.label, null, false, false)),
                switchValue = st.checked,
                switchEnabled = st.onCheckedChange != null,
                switchId = item.id,
                actions = actionList("${item.id}:opt", item.options),
            )
        }

        is EditorItem.CustomField.State.LinkedId -> snapshot(
            item.id,
            AddItemKind.FIELD_LINKED_ID,
            fields = listOf(textField("${item.id}:name", st.label, null, false, false)),
            enumValue = st.value?.let { textResource(it.titleH(), leContext) },
            options = actionList("${item.id}:linked", st.actions),
            actions = actionList("${item.id}:opt", item.options),
        )
    }

internal fun AddFormSnapshotBuilder.tagsSnapshot(item: EditorItem.Tags): AddItemSnapshot = snapshot(
    item.id,
    AddItemKind.TAGS,
    tags = item.state.value.toTagsSnapshot(item.id, fieldHandlers),
)

internal fun AddFormSnapshotBuilder.attachmentSnapshot(item: EditorItem.Attachment): AddItemSnapshot {
    val st = item.state.value
    item.fileDrop?.let { fileDrop ->
        fileDropHandlers[item.id] = fileDrop.onFileDrop
    }
    return snapshot(
        item.id,
        AddItemKind.ATTACHMENT,
        fields = listOf(textField(item.id, st.name, null, false, false)),
        attachment = AddAttachmentSnapshot(
            size = st.size,
            synced = st.synced,
            dropText = item.fileDrop?.text,
        ),
        actions = actionList("${item.id}:opt", item.options),
    )
}

internal fun AddFormSnapshotBuilder.linkSnapshot(item: EditorItem.Link): AddItemSnapshot {
    val st = item.state.value
    return snapshot(
        item.id,
        AddItemKind.LINK,
        title = st.presentation?.title?.text,
        text = st.presentation?.text,
        options = actionList("${item.id}:link", item.options),
    )
}

internal fun AddFormSnapshotBuilder.sectionSnapshot(item: EditorItem.Section): AddItemSnapshot =
    snapshot(item.id, AddItemKind.SECTION, title = item.text)
