package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.SendVersion
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.EditorController
import com.artemchep.keyguard.feature.editor.EditorDraft
import com.artemchep.keyguard.feature.editor.EditorRead
import com.artemchep.keyguard.feature.editor.EditorRecovery
import com.artemchep.keyguard.feature.editor.EditorReviewConfig
import com.artemchep.keyguard.feature.editor.FieldBindings
import com.artemchep.keyguard.feature.editor.FieldSpec
import com.artemchep.keyguard.feature.editor.restoreFields
import com.artemchep.keyguard.feature.editor.reviewPreviews
import com.artemchep.keyguard.feature.editor.saveFields
import com.artemchep.keyguard.feature.editor.validator
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorForm
import com.artemchep.keyguard.presentation.editor.ValidationPolicy
import com.artemchep.keyguard.presentation.editor.VersionedInput
import com.artemchep.keyguard.provider.bitwarden.usecase.util.canEdit
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@kotlinx.serialization.Serializable
internal data class SendAccess(
    val mode: DSend.AuthType,
    val emails: String,
    val password: String = "",
    val credentialRevision: Long = 0,
) {
    override fun toString() = "SendAccess([redacted])"
}

@kotlinx.serialization.Serializable
internal data class SendDate(
    val duration: Duration?,
    val date: LocalDateTime?,
) {
    constructor(instant: Instant?, default: Duration) : this(
        default.takeIf { instant == null },
        instant?.toLocalDateTime(TimeZone.currentSystemDefault()),
    )
}

private fun SendDate.preview(never: String) = when {
    duration == Duration.INFINITE -> never
    duration != null -> duration.toString()
    else -> date?.toString()?.replace('T', ' ').orEmpty()
}

internal data class SendInput(
    val accountId: String?,
    val title: String,
    val text: String,
    val hidden: Boolean,
    val file: CreateSendRequest.File,
    val disabled: Boolean,
    val limit: String,
    val access: SendAccess,
    val deletion: SendDate,
    val expiration: SendDate,
    val hideEmail: Boolean,
    val note: String,
) {
    override fun toString() = "SendInput([redacted])"

    fun request(
        type: DSend.Type,
        version: SendVersion?,
    ) = CreateSendRequest(
        now = Clock.System.now(),
        expectedVersion = version,
        ownership = CreateSendRequest.Ownership(accountId),
        type = type,
        title = title,
        note = note,
        disabled = disabled,
        hideEmail = hideEmail,
        maxAccessCount = limit,
        authType = access.mode,
        password = access.password.takeIf { access.mode == DSend.AuthType.Password },
        emails = if (access.mode == DSend.AuthType.Email) {
            access.recipients()
        } else {
            emptyList()
        },
        deletionDateAsDuration = deletion.duration,
        deletionDate = deletion.date,
        expirationDateAsDuration = expiration.duration,
        expirationDate = expiration.date,
        text = if (type == DSend.Type.Text) CreateSendRequest.Text(text, hidden) else CreateSendRequest.Text(),
        file = file.copy(name = file.name?.takeIf(String::isNotBlank)),
    )
}

internal fun sendInput(
    args: SendAddRoute.Args,
    accountId: String?,
    value: DSend? = args.initialValue,
    credentialRevision: Long = 0,
) = SendInput(
    accountId = value?.accountId ?: accountId,
    title = value?.name ?: args.name.orEmpty(),
    text = value?.text?.text ?: args.text.orEmpty(),
    hidden = value?.text?.hidden == true,
    file = selectedFileToCreateSendFile(args.selectedFile),
    disabled = value?.disabled == true,
    limit = value?.maxAccessCount?.toString().orEmpty(),
    access = SendAccess(
        mode = value?.authType ?: DSend.AuthType.None,
        emails = value?.emails?.joinToString().orEmpty(),
        credentialRevision = credentialRevision,
    ),
    deletion = SendDate(value?.deletedDate, 7.days),
    expiration = SendDate(value?.expirationDate, Duration.INFINITE),
    hideEmail = value?.hideEmail == true,
    note = value?.notes.orEmpty(),
)

/** The section renderers and Save use the same persisted handles, including currently hidden fields. */
internal class SendForm(
    private val scope: RememberStateFlowScope,
    private val args: SendAddRoute.Args,
    private val ownership: MutableStateFlow<SendOwnershipData>,
    private val draft: EditorDraft? = null,
) : EditorForm<SendInput> {
    private val initial = sendInput(args, ownership.value.accountId)
    val hidden = scope.mutablePersistedFlow(SendFields.hidden.id) { initial.hidden }
    val fileUri = scope.mutablePersistedFlow("file.uri") { initial.file.uri }
    val fileSize = scope.mutablePersistedFlow("file.size") { initial.file.size }
    val fileName = scope.textFieldHandle("file.name", initial.file.name.orEmpty())
    val disabled = scope.mutablePersistedFlow(SendFields.disabled.id) { initial.disabled }
    val access = scope.mutablePersistedFlow(SendFields.access.id) { initial.access.mode.name }
    val password = scope.textFieldHandle(SendFields.passwordId)
    val emails = scope.textFieldHandle(SendFields.emailsId, initial.access.emails)
    val deletion = DateFields(scope, SendFields.deletion, initial)
    val expiration = DateFields(scope, SendFields.expiration, initial)
    val hideEmail = scope.mutablePersistedFlow(SendFields.hideEmail.id) { initial.hideEmail }
    private var credentialRevision = 0L
    private var storedRevision = 0L
    private var previous: SendVersion? = null
    private var copying = false
    private var hasPassword = args.initialValue?.hasPassword == true

    val controls = with(SendFields) {
        FieldBindings(
            scope,
            initial.copy(text = args.text ?: initial.text),
            listOf(title, text, limit, note),
            account.bind(ownership, capture = { ownership.value.accountId }) {
                ownership.value = SendOwnershipData(it)
            },
            hidden.bind(this@SendForm.hidden),
            file.bind(fileUri, fileName.sink, fileSize, capture = {
                CreateSendRequest.File(fileUri.value, fileName.sink.value.text.ifEmpty { null }, fileSize.value)
            }) { next ->
                fileUri.value = next.uri
                fileSize.value = next.size
                if (fileName.sink.value.text != next.name.orEmpty()) fileName.setText(next.name.orEmpty())
            },
            disabled.bind(this@SendForm.disabled),
            access.bind(
                this@SendForm.access,
                emails.sink,
                password.sink,
                capture = ::captureAccess,
                apply = ::setAccess,
            ),
            deletion.bindDate(this@SendForm.deletion),
            expiration.bindDate(this@SendForm.expiration),
            hideEmail.bind(this@SendForm.hideEmail),
        )
    }

    val title get() = controls[SendFields.title]
    val text get() = controls[SendFields.text]
    val note get() = controls[SendFields.note]
    val limit get() = controls[SendFields.limit]
    val groups get() = controls.groups

    private fun captureAccess() = SendAccess(
        DSend.AuthType.valueOf(access.value),
        emails.sink.value.text,
        password.sink.value.text,
        credentialRevision,
    )

    private fun setAccess(value: SendAccess) {
        access.value = value.mode.name
        if (emails.sink.value.text != value.emails) emails.setText(value.emails)
        if (password.sink.value.text != value.password) password.setText(value.password)
        credentialRevision = value.credentialRevision
    }

    override fun capture() = controls.capture(initial)

    override fun changes(
        id: String,
        before: SendInput,
        after: SendInput,
    ): List<EditorChange> = when (id) {
        SendFields.deletion.id -> listOf(EditorChange(SendFields.deletionId))

        SendFields.expiration.id -> listOf(EditorChange(SendFields.expirationId))

        SendFields.access.id -> buildList {
            val was = before.access
            val now = after.access
            if (was.mode != now.mode) add(EditorChange(id))
            if (was.emails != now.emails) add(EditorChange("$id.emails"))
            if (was.password != now.password || was.credentialRevision != now.credentialRevision) {
                add(EditorChange("$id.password"))
            }
        }

        "file" -> buildList {
            if (before.file.uri != after.file.uri) add(EditorChange("file.uri"))
            if (before.file.name != after.file.name) add(EditorChange("file.name"))
            if (before.file.size != after.file.size) add(EditorChange("file.size"))
        }

        else -> super.changes(id, before, after)
    }

    override val readyToSave get() = !ownership.value.accountId.isNullOrBlank()

    suspend fun validator() = controls.validator(
        scope,
        scope.sendChecks(args, copying = { copying }) { !copying && hasPassword },
    )

    override fun applyChanges(
        before: SendInput,
        after: SendInput,
    ) = controls.apply(after)

    suspend fun editor(
        getSends: GetSends,
        writable: Flow<Boolean> = flowOf(true),
    ): EditorController<SendInput, SendVersion> {
        val target = args.initialValue?.takeIf { args.ownershipRo }
        draft?.takeUnless { it.warm }?.restored?.let { restored ->
            val before = capture()
            applyChanges(before, controls.fields.restoreFields(before, restored.values))
        }
        val source: Flow<EditorRead<SendInput, SendVersion>?>? = target?.let {
            getSends.observeForEdit(it.accountId, it.id).combine(writable) { next, allowed ->
                val value = next?.value
                copying = false
                when {
                    !allowed || value?.service?.canEdit() == false -> null

                    value != null && value.type != args.type -> null

                    value == null || value.service.deleted -> {
                        copying = true
                        val deleted = DeletedItem(target.accountId, target.id, next?.version?.counter)
                        EditorRead<SendInput, SendVersion>(deleted)
                    }

                    value.file?.id != target.file?.id -> null

                    else -> {
                        if (previous?.sameCredential(next.version) == false) storedRevision++
                        previous = next.version
                        hasPassword = value.hasPassword
                        EditorRead(
                            VersionedInput(sendInput(args, target.accountId, value, storedRevision), next.version),
                        )
                    }
                }
            }
        }
        val never = scope.translate(Res.string.expiration_date_never)
        return EditorController(
            scope, this, initial.copy(file = CreateSendRequest.File()), groups, controls.changes, source,
            recovery = draft?.let {
                EditorRecovery(it, SendVersion::counter) { input, edited ->
                    controls.fields.saveFields(input, edited)
                }
            },
            review = EditorReviewConfig(
                labels = controls.labels(scope),
                preview = scope.reviewPreviews(
                    text = mapOf(
                        SendFields.title.id to SendInput::title,
                        SendFields.note.id to SendInput::note,
                        SendFields.limit.id to SendInput::limit,
                        SendFields.deletion.id to { input: SendInput -> input.deletion.preview(never) },
                        SendFields.expiration.id to { input: SendInput -> input.expiration.preview(never) },
                    ),
                    flags = mapOf(
                        SendFields.hidden.id to SendInput::hidden,
                        SendFields.disabled.id to SendInput::disabled,
                        SendFields.hideEmail.id to SendInput::hideEmail,
                    ),
                ),
                explanations = mapOf(SendFields.access.id to scope.translate(Res.string.editor_review_access)),
            ),
            validate = validator(),
            policy = ValidationPolicy.ShowErrorsOnSubmit,
        )
    }

    class DateFields(
        scope: RememberStateFlowScope,
        val field: FieldSpec<SendInput, SendDate>,
        input: SendInput,
    ) {
        private val initial = field.read(input)
        val durationId = field.durationId
        val duration = scope.mutablePersistedFlow<Duration?, Long?>(
            key = durationId,
            serialize = { _, value -> encodeDurationForPersistedState(value) },
            deserialize = { _, value -> decodeDurationFromPersistedState(value) },
        ) { initial.duration }
        val date = scope.mutablePersistedFlow(field.id + ".datetime") {
            initial.date ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        }

        fun capture() = SendDate(duration.value, date.value.takeIf { duration.value == null })

        fun apply(value: SendDate) {
            duration.value = value.duration
            value.date?.let { date.value = it }
        }
    }
}
