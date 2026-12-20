package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.apple.model.TagsFieldSnapshot
import com.artemchep.keyguard.apple.model.TextFieldSnapshot
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.presentation.editor.ConflictChoice

enum class AddItemKind {
    TITLE,
    USERNAME,
    PASSWORD,
    TEXT,
    LINK,
    NOTE,
    TOTP,
    URL,
    FIELD_TEXT,
    FIELD_SWITCH,
    FIELD_LINKED_ID,
    TAGS,
    PASSKEY,
    ATTACHMENT,
    SSH_KEY,
    GPG_KEY,
    ENUM_FIELD,
    SWITCH_FIELD,
    SECTION,
    DATE_MONTH_YEAR,
    DATE_TIME,
    ADD,
    SUGGESTION,
}

/** [id] routes back to [AddFormSession.invokeAddAction]; [selected] marks the chosen entry of a dropdown. */
data class AddActionSnapshot(
    val id: String,
    val title: String,
    val selected: Boolean,
    val toggle: Boolean = false,
    val danger: Boolean = false,
    val text: String? = null,
)

data class AddIconOptionSnapshot(
    val id: String,
    val title: String,
    val systemImage: String,
    val png: String? = null,
)

data class AddIconGroupSnapshot(
    val id: String,
    val title: String,
    val icons: List<AddIconOptionSnapshot>,
)

data class AddIconPickerSnapshot(
    val title: String,
    val selected: AddIconOptionSnapshot,
    val automatic: AddIconOptionSnapshot,
    val chooseImage: AddIconOptionSnapshot,
    val groups: List<AddIconGroupSnapshot>,
)

/**
 * Arguments for [AddFormSession.observeAutofillGenerator]; [uris] is the cipher's URI context for the
 * username / email generators.
 */
data class AddAutofillSnapshot(
    val username: Boolean,
    val password: Boolean,
    val uris: List<String>,
)

enum class AddTextPurpose { TEXT, CODE, DIGITS, EMAIL, PHONE, CARD_NUMBER }

data class AddTextFieldSnapshot(
    val field: TextFieldSnapshot,
    val label: String?,
    val hidden: Boolean,
    val multiline: Boolean,
    /**
     * The in-form generate button (the shared `AutofillButton`), set only for the username and password fields.
     * Write the generated value back through [AddFormSession.setAddFieldText], not [AddFormSession.setAddField].
     */
    val autofill: AddAutofillSnapshot? = null,
    val purpose: AddTextPurpose = AddTextPurpose.TEXT,
) {
    // Flat accessors for the SwiftUI add form over the shared [TextFieldSnapshot].
    val id get() = field.id
    val value get() = field.text
    val textRevision get() = field.textRevision
    val placeholder get() = field.placeholder
    val error get() = field.error
}

/** Size / sync metadata for an [AddItemKind.ATTACHMENT] row (its name is an editable field). */
data class AddAttachmentSnapshot(
    val size: String?,
    val synced: Boolean,
    /**
     * The hint shown while a file is dragged over the row, or null if the row
     * does not accept drops. A drop goes to [AddFormSession.dropFileOnAddItem].
     */
    val dropText: String? = null,
)

/** The decoded key material of an [AddItemKind.SSH_KEY] row. [hasKey] is false before generate/import. */
data class AddSshKeySnapshot(
    val publicKey: String,
    val privateKey: String,
    val fingerprint: String,
    val hasKey: Boolean,
    val canChange: Boolean,
)

/** The key material of an [AddItemKind.GPG_KEY] row. [hasKey] is false before generate/import. */
data class AddGpgKeySnapshot(
    val publicKey: String,
    val privateKey: String,
    val fingerprint: String,
    val hasKey: Boolean,
    val canChange: Boolean,
    val userIdsAction: AddGpgUserIdActionSnapshot? = null,
    val userIdsSummary: String? = null,
    val userIds: AddGpgUserIdsSnapshot? = null,
)

data class AddMergeSourceSnapshot(
    val id: String,
    val title: String,
)

data class AddMergeSnapshot(
    val sources: List<AddMergeSourceSnapshot>,
    val note: String?,
    val actions: List<AddActionSnapshot>,
    val canChange: Boolean,
)

/**
 * The populated fields depend on [kind]:
 *  - editable text lives in [fields] (routed via [AddFormSession.setAddField]); a custom text field has two
 *    (name, value), a month / year date two (month, year), other items at most one;
 *  - a toggle lives in [switchValue] / [switchEnabled] / [switchId] (routed via
 *    [AddFormSession.setAddSwitch]);
 *  - a current dropdown value is [enumValue], its choices [options];
 *  - a tags editor lives in [tags] (its commands are routed via [AddFormSession.setAddField]);
 *  - inline / overflow actions live in [actions];
 *  - [options] and [actions] entries route via [AddFormSession.invokeAddAction].
 */
data class AddItemSnapshot(
    val id: String,
    val kind: AddItemKind,
    val title: String?,
    val text: String?,
    val fields: List<AddTextFieldSnapshot>,
    val switchValue: Boolean,
    val switchEnabled: Boolean,
    val switchId: String?,
    val enumValue: String?,
    val dateText: String?,
    val timeText: String?,
    val attachment: AddAttachmentSnapshot?,
    val sshKey: AddSshKeySnapshot?,
    val gpgKey: AddGpgKeySnapshot?,
    val passkeyName: String?,
    val tags: TagsFieldSnapshot?,
    /**
     * TOTP rows only: pass a raw scanned `otpauth://` URI or Base32 secret to [AddFormSession.scanAddTotp] with
     * this id. Null when the form can't accept a scan.
     */
    val totpScanId: String?,
    val options: List<AddActionSnapshot>,
    val actions: List<AddActionSnapshot>,
)

/**
 * The "Save to" account row: [title] / [text] are the account name and email. [canPick] gates the row tap,
 * which goes to [AddFormSession.invokeAddOwnership] and opens the account picker.
 */
data class AddOwnershipSnapshot(
    val title: String,
    val text: String?,
    val canPick: Boolean,
)

data class EditorValidationIssueSnapshot(
    val fieldId: String?,
    val label: String,
    val message: String,
)

data class EditorReviewItemSnapshot(
    val id: String,
    val label: String,
    val mine: String?,
    val saved: String?,
    val canKeep: Boolean,
    val mineSelected: Boolean,
    val savedSelected: Boolean,
    val changed: Boolean,
    val explanation: String?,
) {
    override fun toString() = "EditorReviewItemSnapshot([redacted])"
}

data class EditorRestoredDraftSnapshot(
    val updatedAtMillis: Long,
    val reselectFiles: Boolean,
    val canDiscard: Boolean,
)

data class EditorStateSnapshot(
    val dirty: Boolean,
    val saving: Boolean,
    val validationId: String?,
    val validationErrors: List<EditorValidationIssueSnapshot>,
    val restoredDraft: EditorRestoredDraftSnapshot?,
    val confirmingReset: Boolean,
    val discardingDraft: Boolean,
    val exitId: String?,
    val reviewToken: String?,
    val unavailable: Boolean,
    val canSaveAsNew: Boolean,
    val canRetry: Boolean,
    val reviewId: String?,
    val reviewCount: Int,
    val reviewRowIds: List<String>,
    val reviewItems: List<EditorReviewItemSnapshot>,
    val applyToken: String?,
    val saveAgain: Boolean,
    val alreadyCurrent: Boolean,
    val favorite: Boolean?,
)

internal fun com.artemchep.keyguard.feature.editor.EditorState.toSnapshot(
    favorite: Boolean? = null,
) = EditorStateSnapshot(
    favorite = favorite,
    dirty = dirty,
    saving = saving,
    validationId = validationDialog?.id,
    validationErrors = validation.errors.map { EditorValidationIssueSnapshot(it.fieldId, it.label, it.message) },
    restoredDraft = restoredDraft?.let {
        EditorRestoredDraftSnapshot(it.updatedAt.toEpochMilliseconds(), it.reselectFiles, it.discard != null)
    },
    confirmingReset = confirmingReset,
    discardingDraft = discardingDraft,
    exitId = exitId,
    reviewToken = review?.token,
    unavailable = unavailable,
    canSaveAsNew = deleted != null,
    canRetry = retry != null,
    reviewId = review?.dialog?.id,
    reviewCount = review?.fieldIds.orEmpty().size,
    reviewRowIds = review?.rowIds.orEmpty().toList(),
    reviewItems = review?.dialog?.items.orEmpty().map {
        EditorReviewItemSnapshot(
            id = it.id,
            label = it.label,
            mine = it.mine,
            saved = it.saved,
            canKeep = it.canKeep,
            mineSelected = it.selected == ConflictChoice.KeepMine,
            savedSelected = it.selected == ConflictChoice.UseLatest,
            changed = it.changed,
            explanation = it.explanation,
        )
    },
    applyToken = review?.dialog?.applyToken,
    saveAgain = saveFeedback == EditorState.SaveFeedback.SaveAgain,
    alreadyCurrent = saveFeedback == EditorState.SaveFeedback.AlreadyCurrent,
)

/** Shared by the cipher and Send forms. Submit via [AddFormSession.submitAddItem] when [canSave] is true. */
data class AddItemFormSnapshot(
    val loaded: Boolean,
    val title: String,
    val canSave: Boolean,
    val editor: EditorStateSnapshot? = null,
    /** Null while loading or when the form has no ownership. */
    val ownership: AddOwnershipSnapshot?,
    val merge: AddMergeSnapshot? = null,
    val iconPicker: AddIconPickerSnapshot? = null,
    val items: List<AddItemSnapshot>,
    val actions: List<AddActionSnapshot>,
    /**
     * The hint shown while a file is dragged over the form, or null if the form
     * does not accept drops. A drop goes to [AddFormSession.dropFileOnAddForm].
     */
    val fileDropText: String? = null,
) {
    companion object {
        val empty = AddItemFormSnapshot(
            loaded = false,
            title = "",
            canSave = false,
            ownership = null,
            items = emptyList(),
            actions = emptyList(),
        )
    }
}

/** [requestId] routes the choice back via [AddFormSession.resolveFilePicker] / [AddFormSession.cancelFilePicker]. */
data class AddFilePickerRequest(
    val requestId: String,
    val kind: AddFilePickerKind,
    val mimeTypes: List<String>,
    val suggestedName: String?,
)

enum class AddFilePickerKind {
    OPEN_DOCUMENT,
    OPEN_DIRECTORY,
    NEW_DOCUMENT,
}

/**
 * Swift feeds the choice back through [AddFormSession.resolveDatePicker] / [AddFormSession.cancelDatePicker].
 * Dates use [year] / [month] (1-12) / [day]; times use [hour] (0-23) / [minute]; unused components are
 * placeholders. The inclusive `min*` / `max*` range is valid only when [hasRange]. [presentsInAddForm] is false
 * when the day picker comes from another screen.
 */
data class AddDatePickerRequest(
    val requestId: String,
    val kind: AddDatePickerKind,
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
    val minYear: Int,
    val minMonth: Int,
    val minDay: Int,
    val maxYear: Int,
    val maxMonth: Int,
    val maxDay: Int,
    val hasRange: Boolean,
    val presentsInAddForm: Boolean = true,
)

enum class AddDatePickerKind {
    MONTH_YEAR,
    DATE,
    TIME,
}

/**
 * Swift opens the form keyed by [requestId] using [KeyguardAddItemCore.makeEditCipherSession] or
 * [KeyguardAddItemCore.makeEditSendSession] per [isSend], and closes its session when dismissed.
 */
data class AddEditFormRequest(
    val requestId: String,
    val isSend: Boolean,
)

/** An embedded subflow; all actions and fields belong to the current add-form session. */
data class AddGpgUserIdsSnapshot(
    val title: String,
    val message: String,
    val error: String?,
    val busy: Boolean,
    val loading: Boolean,
    val page: AddGpgUserIdsPage,
    val identities: List<AddGpgIdentitySnapshot>,
    val history: List<AddGpgIdentitySnapshot>,
    val fields: List<AddGpgUserIdFieldSnapshot>,
    val add: AddGpgUserIdActionSnapshot?,
    val formats: List<AddGpgUserIdFormatSnapshot>,
    val confirm: AddGpgUserIdActionSnapshot?,
    val back: AddGpgUserIdActionSnapshot,
)

enum class AddGpgUserIdsPage {
    LIST,
    EDIT,
    REVOKE,
}

data class AddGpgUserIdFormatSnapshot(
    val key: String,
    val action: AddGpgUserIdActionSnapshot,
    val selected: Boolean,
)

data class AddGpgIdentitySnapshot(
    val id: String,
    val value: String,
    val status: String?,
    val actions: List<AddGpgUserIdActionSnapshot>,
)

data class AddGpgUserIdFieldSnapshot(
    val field: TextFieldSnapshot,
    val label: String,
    val kind: AddGpgUserIdFieldKind,
)

enum class AddGpgUserIdFieldKind {
    NAME,
    EMAIL,
    RAW,
}

data class AddGpgUserIdActionSnapshot(
    val id: String,
    val title: String,
    val enabled: Boolean,
    val destructive: Boolean,
)
