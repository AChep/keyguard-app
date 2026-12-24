package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.model.EditorOwnership
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.coroutines.flow.Flow

/**
 * @author Artem Chepurnyi
 */
data class AddState(
    val title: String = "",
    val favourite: SwitchFieldModel,
    val iconPicker: IconPicker? = null,
    val ownership: Ownership,
    val merge: Merge? = null,
    val fileDrag: FileDrag? = null,
    val sideEffects: SideEffects,
    val actions: List<EditorAction> = emptyList(),
    val items: List<EditorItem> = emptyList(),
    val editor: EditorState = EditorState(),
    val onSave: (() -> Unit)? = null,
) {
    data class IconPicker(
        val selected: KeePassIcon,
        val onOpen: () -> Unit,
        val onSelect: (KeePassIcon) -> Unit,
        val image: EntryImage?,
        val images: List<EntryImage>,
        val onSelectImage: (EntryImage) -> Unit,
        val onChooseImage: () -> Unit,
    )

    data class FileDrag(
        val anchorItemId: String,
        val text: String,
        val onFilesDrop: (List<FilePickerResult>) -> Unit,
    )

    data class SideEffects(
        val filePickerIntentFlow: Flow<FilePickerIntent<*>>,
    ) {
        companion object
    }

    data class Ownership(
        val data: Data,
        val ui: EditorOwnership,
    ) {
        data class Data(
            val accountId: String?,
            val folderId: FolderInfo,
            val organizationId: String?,
            val collectionIds: Set<String>,
        )
    }

    data class Merge(
        val ciphers: List<DSecret>,
        val note: SimpleNote?,
        val postAction: CreateRequest.Merge.PostAction?,
        val onChangePostAction: ((CreateRequest.Merge.PostAction?) -> Unit)? = null,
    )
}

val mergePostActions = listOf(null) + CreateRequest.Merge.PostAction.entries

fun CreateRequest.Merge.PostAction?.mergeActionTitle() = when (this) {
    null -> Res.string.additem_merge_keep_origin_ciphers_title
    CreateRequest.Merge.PostAction.TRASH -> Res.string.additem_merge_remove_origin_ciphers_title
    CreateRequest.Merge.PostAction.ARCHIVE -> Res.string.additem_merge_archive_origin_ciphers_title
}
