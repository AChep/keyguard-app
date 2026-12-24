package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.apple.model.ActionKeyAllocator
import com.artemchep.keyguard.apple.model.TagsFieldSnapshot
import com.artemchep.keyguard.apple.model.toFieldSnapshot
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.editor.collectAutofillUris
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.model.EditorOwnership
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.home.vault.add.AddState
import com.artemchep.keyguard.feature.home.vault.add.mergeActionTitle
import com.artemchep.keyguard.feature.home.vault.add.mergePostActions
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import kotlinx.coroutines.flow.Flow

internal class AddFormModel(
    val title: String,
    val filePickerIntentFlow: Flow<FilePickerIntent<*>>,
    val actions: List<EditorAction>,
    val items: List<EditorItem>,
    val ownership: EditorOwnership?,
    val editor: com.artemchep.keyguard.feature.editor.EditorState,
    val onClose: () -> Unit,
    val onSave: (() -> Unit)?,
    val favorite: SwitchFieldModel? = null,
    val merge: AddState.Merge? = null,
    val buildIconPicker: suspend (MutableMap<String, () -> Unit>) -> AddIconPickerSnapshot? = { null },
    val fileDrag: AddState.FileDrag? = null,
)

/** A single projection and its matching handlers. These are published together. */
internal class AddFormSnapshotBuilder(
    private val model: AddFormModel,
    val leContext: LeContext,
) {
    val autofillUris = collectAutofillUris(model.items)
    val fieldHandlers = LinkedHashMap<String, (String) -> Unit>()
    private val textRevisions = mutableMapOf<String, Int>()
    val setTextHandlers = LinkedHashMap<String, (String) -> Unit>()
    val switchHandlers = LinkedHashMap<String, (Boolean) -> Unit>()
    val actionHandlers = LinkedHashMap<String, () -> Unit>()
    val totpScanHandlers = LinkedHashMap<String, (String) -> Unit>()
    val fileDropHandlers = LinkedHashMap<String, (FilePickerResult) -> Unit>()
    val keyTargets = LinkedHashMap<String, AddKeyTarget>()

    suspend fun build(): Pair<AddItemFormSnapshot, AddFormActions> {
        val snapshot = formSnapshot()
        val saving = model.editor.saving || model.editor.discardingDraft
        // Saving freezes everything that could edit or resubmit the form.
        return snapshot to AddFormActions(
            requestExit = { model.editor.requestExit(model.onClose) },
            editor = model.editor,
            textRevisions = textRevisions,
            fields = fieldHandlers.takeUnless { saving }.orEmpty(),
            setText = setTextHandlers.takeUnless { saving }.orEmpty(),
            switches = switchHandlers.takeUnless { saving }.orEmpty(),
            actions = actionHandlers.takeUnless { saving }.orEmpty(),
            totpScan = totpScanHandlers.takeUnless { saving }.orEmpty(),
            formFileDrop = model.fileDrag?.onFilesDrop
                ?.let { onFilesDrop -> { file: FilePickerResult -> onFilesDrop(listOf(file)) } }
                .takeUnless { saving },
            itemFileDrop = fileDropHandlers.takeUnless { saving }.orEmpty(),
            keyTargets = keyTargets.takeUnless { saving }.orEmpty(),
            save = model.onSave.takeUnless { saving },
            ownership = model.ownership?.onClick.takeUnless { saving },
        )
    }

    private suspend fun formSnapshot(): AddItemFormSnapshot {
        val items = model.items.map { itemSnapshot(it) }
        val formActions = actionList("form", model.actions)

        model.favorite?.onChange?.let { switchHandlers["editor.favorite"] = it }
        val ownership = model.ownership?.let { owner ->
            val accountItem = owner.account?.items?.firstOrNull()
            val location = listOfNotNull(owner.organization, owner.collection, owner.folder)
                .flatMap { it.items }
                .filterNot { it.stub }
                .map { it.title }
            AddOwnershipSnapshot(
                title = accountItem?.title.orEmpty(),
                text = (listOfNotNull(accountItem?.text) + location)
                    .joinToString(" · ").ifBlank { null },
                canPick = owner.onClick != null,
            )
        }

        val merge = model.merge?.let { merge ->
            val actions = mergePostActions.map { postAction ->
                val id = "merge.postAction:${postAction?.name ?: "KEEP"}"
                merge.onChangePostAction?.let { onChange ->
                    actionHandlers[id] = { onChange(postAction) }
                }
                val title = postAction.mergeActionTitle()
                AddActionSnapshot(
                    id = id,
                    title = textResource(title, leContext),
                    selected = postAction == merge.postAction,
                )
            }
            AddMergeSnapshot(
                sources = merge.ciphers.map { AddMergeSourceSnapshot(it.id, it.name) },
                note = merge.note?.text,
                actions = actions,
                canChange = merge.onChangePostAction != null,
            )
        }

        return AddItemFormSnapshot(
            loaded = true,
            title = model.title,
            canSave = model.onSave != null,
            editor = model.editor.toSnapshot(model.favorite?.checked),
            ownership = ownership,
            merge = merge,
            iconPicker = model.buildIconPicker(actionHandlers),
            items = items,
            actions = formActions,
            fileDropText = model.fileDrag?.text,
        )
    }

    private suspend fun itemSnapshot(item: EditorItem): AddItemSnapshot = when (item) {
        is EditorItem.Title -> titleSnapshot(item)
        is EditorItem.Username -> usernameSnapshot(item)
        is EditorItem.Password -> passwordSnapshot(item)
        is EditorItem.Text -> textSnapshot(item)
        is EditorItem.Note -> noteSnapshot(item)
        is EditorItem.Totp -> totpSnapshot(item)
        is EditorItem.Url -> urlSnapshot(item)
        is EditorItem.CustomField -> fieldSnapshot(item)
        is EditorItem.Tags -> tagsSnapshot(item)
        is EditorItem.Passkey -> passkeySnapshot(item)
        is EditorItem.Attachment -> attachmentSnapshot(item)
        is EditorItem.SshKey -> sshKeySnapshot(item)
        is EditorItem.GpgKey -> gpgKeySnapshot(item)
        is EditorItem.Enum -> enumSnapshot(item)
        is EditorItem.Switch -> switchSnapshot(item)
        is EditorItem.Link -> linkSnapshot(item)
        is EditorItem.Section -> sectionSnapshot(item)
        is EditorItem.DateMonthYear -> dateMonthYearSnapshot(item)
        is EditorItem.Date -> dateSnapshot(item)
        is EditorItem.DateTime -> dateTimeSnapshot(item)
        is EditorItem.AddRow -> addSnapshot(item)
        is EditorItem.Suggestion -> suggestionSnapshot(item)
    }

    internal fun textField(
        fieldId: String,
        model: TextFieldModel,
        label: String?,
        hidden: Boolean,
        multiline: Boolean,
        autofill: AddAutofillSnapshot? = null,
        purpose: EditorTextPurpose = EditorTextPurpose.Text,
    ): AddTextFieldSnapshot {
        textRevisions[fieldId] = model.textRevision
        if (autofill != null) {
            model.onSetText?.let { setTextHandlers[fieldId] = it }
        }
        return AddTextFieldSnapshot(
            field = model.toFieldSnapshot(fieldHandlers, id = fieldId),
            label = label,
            hidden = hidden,
            multiline = multiline,
            autofill = autofill,
            purpose = when (purpose) {
                EditorTextPurpose.Text -> AddTextPurpose.TEXT
                EditorTextPurpose.Code -> AddTextPurpose.CODE
                EditorTextPurpose.Digits -> AddTextPurpose.DIGITS
                EditorTextPurpose.Email -> AddTextPurpose.EMAIL
                EditorTextPurpose.Phone -> AddTextPurpose.PHONE
                EditorTextPurpose.CardNumber -> AddTextPurpose.CARD_NUMBER
            },
        )
    }

    internal fun actionList(
        prefix: String,
        items: List<EditorAction>,
    ): List<AddActionSnapshot> {
        val keys = ActionKeyAllocator(prefix)
        val out = ArrayList<AddActionSnapshot>()
        items.forEach { ci ->
            val id = keys.keyFor(ci.id)
            ci.onClick?.let { actionHandlers[id] = it }
            ci.onToggle?.let { switchHandlers[id] = it }
            out += AddActionSnapshot(
                id = id,
                title = ci.title,
                selected = ci.selected,
                toggle = ci.onToggle != null,
                danger = ci.danger,
                text = ci.text,
            )
        }
        return out
    }

    internal fun snapshot(
        id: String,
        kind: AddItemKind,
        title: String? = null,
        text: String? = null,
        fields: List<AddTextFieldSnapshot> = emptyList(),
        switchValue: Boolean = false,
        switchEnabled: Boolean = false,
        switchId: String? = null,
        enumValue: String? = null,
        dateText: String? = null,
        timeText: String? = null,
        attachment: AddAttachmentSnapshot? = null,
        sshKey: AddSshKeySnapshot? = null,
        gpgKey: AddGpgKeySnapshot? = null,
        passkeyName: String? = null,
        tags: TagsFieldSnapshot? = null,
        totpScanId: String? = null,
        options: List<AddActionSnapshot> = emptyList(),
        actions: List<AddActionSnapshot> = emptyList(),
    ) = AddItemSnapshot(
        id = id,
        kind = kind,
        title = title,
        text = text,
        fields = fields,
        switchValue = switchValue,
        switchEnabled = switchEnabled,
        switchId = switchId,
        enumValue = enumValue,
        dateText = dateText,
        timeText = timeText,
        attachment = attachment,
        sshKey = sshKey,
        gpgKey = gpgKey,
        passkeyName = passkeyName,
        tags = tags,
        totpScanId = totpScanId,
        options = options,
        actions = actions,
    )
}
