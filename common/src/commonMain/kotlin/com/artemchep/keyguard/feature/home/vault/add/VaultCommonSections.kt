package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.titleItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.feature.tags.tagUsage
import com.artemchep.keyguard.feature.tags.tagsField
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorActionIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

internal suspend fun VaultPage.mergeFlow(): Flow<AddState.Merge?> = with(fields) {
    val merge = args.merge ?: return flowOf(null)
    val note = if (merge.ciphers.any { it.attachments.isNotEmpty() }) {
        SimpleNote(text = translate(Res.string.additem_merge_attachments_note), type = SimpleNote.Type.INFO)
    } else {
        null
    }
    form.postAction.map { action ->
        AddState.Merge(
            ciphers = merge.ciphers,
            note = note,
            postAction = action,
            onChangePostAction = { form.selectPostAction(fields, it) },
        )
    }
}

internal suspend fun VaultPage.actions(): Flow<List<EditorAction>> = with(fields) {
    val title = translate(Res.string.additem_auth_reprompt_title)
    val text = translate(Res.string.additem_auth_reprompt_text)
    form.reprompt.map { checked ->
        val action = EditorAction(
            id = "reprompt",
            title = title,
            text = text,
            icon = EditorActionIcon.Reprompt,
            selected = checked,
            onToggle = form.reprompt::value::set,
            onClick = { form.reprompt.value = !checked },
        )
        listOf(action)
    }
}

internal suspend fun VaultPage.titleItems(): List<EditorItem> = with(fields) {
    val handle = form.title
    val title = titleItem(form.controls, VaultScalars.title, translate(args.editorType.titleH()))
    val suggestions = mergeSuggestionItem(
        prefix = "title",
        key = "title",
        args = args,
        getSuggestion = { it.name },
        selectedFlow = handle.sink.map { it.text },
        onClick = handle::setText,
    )
    listOfNotNull(title, suggestions)
}

private const val TAGS_STOP_TIMEOUT_MS = 1_000L

internal class VaultTags(
    val items: List<EditorItem>,
    val capture: () -> List<String>,
)

internal suspend fun VaultPage.tags(): VaultTags = with(fields) {
    val tagCatalog = dependencies.getCiphers()
        .map(::tagUsage)
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(screenScope, SharingStarted.Eagerly, emptyMap())
    vaultTags(args.initialValue?.let(VaultSectionRegistry.tags.read).orEmpty(), tagCatalog)
}

internal suspend fun RememberStateFlowScope.vaultTags(
    initial: List<String>,
    tagCatalog: StateFlow<Map<String, Int>>,
): VaultTags {
    val id = VaultSectionRegistry.tags.id
    val tags = tagsField(id, initial, tagCatalog)
    val tagsItem = EditorItem.Tags(
        id = id,
        state = tags.models.persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(TAGS_STOP_TIMEOUT_MS),
        ),
    )
    val header = EditorItem.Section(id = "tag.section", text = translate(Res.string.tags))
    return VaultTags(listOf(header, tagsItem)) { tags.capture(tagCatalog.value) }
}
