package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.artemchep.keyguard.feature.editor.EditorState

@Composable
internal fun EditorScreenScope.rememberEditorListState(editor: EditorState?): LazyListState {
    val list = rememberLazyListState()
    // The loading skeleton and form share the ownership row's key. Without an
    // explicit first position the list can anchor there and hide the notice above it.
    var revealedDraft by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(editor?.restoredDraft?.updatedAt) {
        if (editor?.restoredDraft != null && !revealedDraft) {
            revealedDraft = true
            initialFocusRequestedState.value = true
            list.scrollToItem(0)
        }
    }
    var target by remember { mutableStateOf<String?>(null) }
    if (editor != null) {
        EditorDialog(editor) { id ->
            initialFocusRequestedState.value = true
            target = id
        }
    }
    LaunchedEffect(target, editor?.validationDialog?.id) {
        val id = target ?: return@LaunchedEffect
        if (editor?.validationDialog != null) return@LaunchedEffect
        val items = itemsState.value
        val index = items.indexOfFirst { it.id == id }
        if (index >= 0) {
            // The editor rows follow the ownership, merge and notice headers.
            val headers = list.layoutInfo.totalItemsCount - items.size
            list.scrollToItem((headers + index).coerceAtLeast(0))
            requestedField = id
        }
        target = null
    }
    return list
}

@Composable
internal fun EditorScreenScope.validationFocus(id: String): Modifier {
    if (id != requestedField) return Modifier
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) {
        withFrameNanos { }
        focus.requestFocus()
        requestedField = null
    }
    return Modifier.focusRequester(focus)
}
