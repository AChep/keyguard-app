package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.sshagent.bookmarks.SSH_BOOKMARK_FIELD_NAME
import com.artemchep.keyguard.common.service.sshagent.bookmarks.normalizeSshBookmarkValue
import com.artemchep.keyguard.common.service.sshagent.bookmarks.parseSshBookmark
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.BoundRow
import com.artemchep.keyguard.feature.editor.RowFactory
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorDecoration
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.combine

class SshBookmarkRowFactory : RowFactory<EditorItem.Url, DSecret.SshKey.Bookmark> {
    override val type: String = "ssh_bookmark"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.value")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: DSecret.SshKey.Bookmark?,
    ): BoundRow<EditorItem.Url, DSecret.SshKey.Bookmark> {
        val valueHandle = textFieldHandle(
            key = "$key.value",
            initial = initial?.url.orEmpty(),
        )
        val labelFlow = ioEffect {
            translate(Res.string.ssh_bookmark)
        }.asFlow()
        val placeholderFlow = ioEffect {
            translate(Res.string.ssh_bookmark_placeholder)
        }.asFlow()
        val stateFlow = combine(
            valueHandle.sink,
            labelFlow,
            placeholderFlow,
        ) { cell, label, placeholder ->
            val text = TextFieldModel(
                text = cell.text,
                textRevision = cell.revision,
                vl = createSshBookmarkWarning(cell.text),
                onChange = valueHandle.editAt(cell.revision),
                onSetText = valueHandle::setText,
            )
            EditorItem.Url.State(
                text = text,
                label = label,
                placeholder = placeholder,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = EditorItem.Url.State(
                    text = TextFieldModel.empty,
                ),
            )
        val item = EditorItem.Url(
            id = key,
            decoration = EditorDecoration.Terminal,
            state = stateFlow,
        )
        return BoundRow(item) {
            createSshBookmark(valueHandle.sink.value.text, initial)
        }
    }
}

/** A warning if the [text] is not a bookmark that the SSH configuration can hold. */
private suspend fun TranslatorScope.createSshBookmarkWarning(text: String): TextFieldModel.Vl? {
    val value = normalizeSshBookmarkValue(text)
    if (value.isEmpty() || parseSshBookmark(value) != null) {
        return null
    }
    return TextFieldModel.Vl(
        type = TextFieldModel.Vl.Type.WARNING,
        text = translate(Res.string.ssh_bookmark_invalid),
    )
}

/** The bookmark, or `null` if the [text] is blank. */
private fun createSshBookmark(
    text: String,
    initial: DSecret.SshKey.Bookmark?,
): DSecret.SshKey.Bookmark? {
    val url = normalizeSshBookmarkValue(text)
    if (url.isEmpty()) {
        return null
    }
    return DSecret.SshKey.Bookmark(
        name = initial?.name
            ?.takeIf { it.isNotBlank() }
            ?: SSH_BOOKMARK_FIELD_NAME,
        url = url,
    )
}
