package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.notes
import kotlinx.coroutines.flow.flow

/** The text of a secure note, which is the content of the item, so it comes first. */
internal fun RememberStateFlowScope.cipherSecureNoteItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    if (cipher.type != DSecret.Type.SecureNote || cipher.notes.isEmpty()) {
        return@flow
    }
    emit(createNoteItem(context, cipher))
}

/** The notes of an item that is not a secure note, under their own section. */
internal fun RememberStateFlowScope.cipherNoteItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    if (cipher.type == DSecret.Type.SecureNote || cipher.notes.isEmpty()) {
        return@flow
    }
    val section = VaultViewItem.Section(
        id = context.display.id("note"),
        text = translate(Res.string.notes),
    )
    emit(section)
    emit(createNoteItem(context, cipher))
}

private fun createNoteItem(
    context: CipherContentContext,
    cipher: DSecret,
): VaultViewItem.Note {
    val display = context.display
    val content = VaultViewItem.Note.Content.of(
        parser = display.markdownParser,
        markdown = display.markdown,
        text = cipher.notes,
    )
    return VaultViewItem.Note(
        id = display.id("note.text"),
        content = content,
        visibility = context.secrecy.noteVisibility(),
    )
}
