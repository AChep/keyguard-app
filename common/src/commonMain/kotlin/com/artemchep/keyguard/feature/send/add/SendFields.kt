package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.feature.auth.common.util.ValidationInteger
import com.artemchep.keyguard.feature.auth.common.util.validateInteger
import com.artemchep.keyguard.feature.editor.DraftCodec
import com.artemchep.keyguard.feature.editor.FieldRule
import com.artemchep.keyguard.feature.editor.FieldSpec
import com.artemchep.keyguard.feature.editor.requiredText
import com.artemchep.keyguard.res.*
import kotlinx.serialization.json.Json

internal object SendFields {
    private val dateCodec = DraftCodec<SendDate>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })
    private val accessCodec = DraftCodec<SendAccess>(
        { Json.encodeToString(it.copy(credentialRevision = 0)) },
        { Json.decodeFromString(it) },
    )

    // Account and file picker grants are never recovered from a draft.
    val account = FieldSpec("ownership", Res.string.save_to, SendInput::accountId, null) { copy(accountId = it) }
    val file = FieldSpec("file", Res.string.file, SendInput::file, null) { copy(file = it) }
    val title = FieldSpec(
        "title",
        Res.string.generic_name,
        SendInput::title,
        DraftCodec.text,
        listOf(requiredText()),
    ) { copy(title = it) }
    val text = FieldSpec("text.text", Res.string.text, SendInput::text, DraftCodec.text) { copy(text = it) }
    val hidden = FieldSpec(
        "text.hidden_by_default",
        Res.string.addsend_text_hide_by_default_title,
        SendInput::hidden,
        DraftCodec.flag,
    ) { copy(hidden = it) }
    val disabled = FieldSpec(
        "deactivate",
        Res.string.sends_action_disable_title,
        SendInput::disabled,
        DraftCodec.flag,
    ) { copy(disabled = it) }
    val limit = FieldSpec(
        "options.max_access_count",
        Res.string.max_access_count,
        SendInput::limit,
        DraftCodec.text,
        rules = listOf(
            FieldRule(Res.string.error_must_be_number) {
                validateInteger(it.trim()) == ValidationInteger.ERROR_INVALID
            },
        ),
    ) { copy(limit = it) }
    val access = FieldSpec(
        "options.access",
        Res.string.send_auth_title,
        SendInput::access,
        accessCodec,
    ) { copy(access = it) }
    val deletion = FieldSpec(
        "options.deletion_date",
        Res.string.deletion_date,
        SendInput::deletion,
        dateCodec,
    ) { copy(deletion = it) }
    val expiration = FieldSpec(
        "options.expiration_date",
        Res.string.expiration_date,
        SendInput::expiration,
        dateCodec,
    ) { copy(expiration = it) }
    val hideEmail = FieldSpec(
        "options.hide_email",
        Res.string.addsend_hide_email_title,
        SendInput::hideEmail,
        DraftCodec.flag,
    ) { copy(hideEmail = it) }
    val note = FieldSpec("options.note", Res.string.note, SendInput::note, DraftCodec.text) { copy(note = it) }

    // These rows are rendered separately but updated together with their parent group.
    val attachmentId = file.id + ".attachment"
    val passwordId = access.id + ".password"
    val emailsId = access.id + ".emails"
    val expirationId = expiration.durationId
    val deletionId = deletion.durationId

    fun FieldSpec<SendInput, SendDate>.bindDate(date: SendForm.DateFields) =
        bind(date.duration, date.date, capture = date::capture, apply = date::apply)
}

internal val FieldSpec<SendInput, SendDate>.durationId get() = id + "_as_duration"
