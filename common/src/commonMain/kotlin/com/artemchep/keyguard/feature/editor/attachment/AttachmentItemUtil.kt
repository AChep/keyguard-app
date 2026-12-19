package com.artemchep.keyguard.feature.editor.attachment

import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine

internal data class AttachmentItemStateConfig(
    val id: String,
    val size: String? = null,
    val synced: Boolean,
    val editable: Boolean = true,
)

internal fun attachmentNameTextField(
    cell: TextCell,
    editable: Boolean,
    handle: TextFieldHandle,
    validated: Validated<String> = Validated.Success(
        model = cell.text,
    ),
): TextFieldModel = if (editable) {
    TextFieldModel.of(
        cell = cell,
        handle = handle,
        onChange = handle.editAt(cell.revision),
        validated = validated,
    )
} else {
    TextFieldModel(
        text = cell.text,
        textRevision = cell.revision,
        onChange = null,
    )
}

internal fun attachmentState(
    name: TextFieldModel,
    config: AttachmentItemStateConfig,
): EditorItem.Attachment.State = EditorItem.Attachment.State(
    id = config.id,
    name = name,
    size = config.size,
    synced = config.synced,
)

context(stateScope: RememberStateFlowScope)
internal fun createAttachmentStateItem(
    nameHandle: TextFieldHandle,
    initialConfig: AttachmentItemStateConfig,
    configFlow: Flow<AttachmentItemStateConfig>,
    validateName: (String) -> Validated<String> = {
        Validated.Success(
            model = it,
        )
    },
): StateFlow<EditorItem.Attachment.State> = with(stateScope) {
    val initialStateCell = nameHandle.sink.value

    val stateFlow = combine(
        nameHandle.sink,
        configFlow,
    ) { cell, config ->
        attachmentState(
            name = attachmentNameTextField(
                cell = cell,
                editable = config.editable,
                handle = nameHandle,
                validated = validateName(cell.text),
            ),
            config = config,
        )
    }
        .persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = attachmentState(
                name = attachmentNameTextField(
                    cell = initialStateCell,
                    editable = initialConfig.editable,
                    handle = nameHandle,
                    validated = validateName(initialStateCell.text),
                ),
                config = initialConfig,
            ),
        )

    return stateFlow
}
