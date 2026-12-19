package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.feature.editor.DraftCodec
import com.artemchep.keyguard.feature.editor.FieldSpec
import com.artemchep.keyguard.feature.editor.requiredText
import com.artemchep.keyguard.res.*
import kotlinx.serialization.json.Json

internal object VaultScalars {
    val title = FieldSpec(
        "title",
        Res.string.generic_name,
        VaultInput::title,
        DraftCodec.text,
        listOf(requiredText()),
    ) { copy(title = it) }
    val notes = FieldSpec("notes.note", Res.string.notes, VaultInput::notes, DraftCodec.text) { copy(notes = it) }
    val icon = FieldSpec(
        "entryIconChoice",
        Res.string.entry_icon_choose,
        VaultInput::icon,
        DraftCodec<EditorIcon>({ Json.encodeToString(it) }, { Json.decodeFromString(it) }),
    ) { copy(icon = it) }
    val favorite = FieldSpec(
        "favourite",
        Res.string.favorite,
        VaultInput::favorite,
        DraftCodec.flag,
    ) { copy(favorite = it) }
    val reprompt = FieldSpec(
        "reprompt",
        Res.string.additem_auth_reprompt_title,
        VaultInput::reprompt,
        DraftCodec.flag,
    ) { copy(reprompt = it) }
    val username = FieldSpec(
        "login.username",
        Res.string.username,
        VaultInput::username,
        DraftCodec.text,
    ) { copy(username = it) }
    val password = FieldSpec(
        "login.password",
        Res.string.password,
        VaultInput::password,
        DraftCodec.text,
    ) { copy(password = it) }
    val totp = FieldSpec(
        "totp",
        Res.string.one_time_password_authenticator_key,
        VaultInput::totp,
        DraftCodec.text,
        controlId = "login.totp",
    ) { copy(totp = it) }
}
