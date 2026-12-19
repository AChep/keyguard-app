package com.artemchep.keyguard.feature.home.vault.add.attachment

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.BoundRow
import com.artemchep.keyguard.feature.editor.RowFactory
import com.artemchep.keyguard.feature.editor.attachment.AttachmentItemStateConfig
import com.artemchep.keyguard.feature.editor.attachment.createAttachmentStateItem
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.flowOf

class AttachmentRowFactory : RowFactory<EditorItem.Attachment, SkeletonAttachment> {
    override val type: String = "attachment"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.identity")
        clearPersistedFlow("$key.name")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: SkeletonAttachment?,
    ): BoundRow<EditorItem.Attachment, SkeletonAttachment> {
        val identitySink = mutablePersistedFlow("$key.identity") {
            val identity = initial?.identity
            requireNotNull(identity)
        }
        val identity = identitySink.value
        val synced = identity is SkeletonAttachment.Remote.Identity

        val nameHandle = textFieldHandle("$key.name", initial?.name.orEmpty())
        val item = EditorItem.Attachment(
            id = key,
            state = createAttachmentStateItem(
                nameHandle = nameHandle,
                initialConfig = AttachmentItemStateConfig(
                    id = "id",
                    size = initial?.size,
                    synced = synced,
                ),
                configFlow = flowOf(
                    AttachmentItemStateConfig(
                        id = "id",
                        size = initial?.size,
                        synced = synced,
                    ),
                ),
            ),
        )
        return BoundRow(item) {
            val name = nameHandle.sink.value.text
            val size = initial?.size.orEmpty()
            when (identity) {
                is SkeletonAttachment.Remote.Identity -> SkeletonAttachment.Remote(identity, name, size)
                is SkeletonAttachment.Local.Identity -> SkeletonAttachment.Local(identity, name, size)
            }
        }
    }
}

internal fun SkeletonAttachment.toRequest(): CreateRequest.Attachment = when (val identity = identity) {
    is SkeletonAttachment.Remote.Identity -> {
        CreateRequest.Attachment.Remote(
            id = identity.id,
            name = name,
        )
    }

    is SkeletonAttachment.Local.Identity -> {
        CreateRequest.Attachment.Local(
            id = identity.id,
            uri = identity.uri,
            size = identity.size,
            name = name,
            keyBase64 = identity.keyBase64,
        )
    }
}
