package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.ui.focus.FocusRequester2
import kotlinx.coroutines.delay

class EditorScreenScope(initialFocusRequested: Boolean = false) {
    private val itemsStateSink = mutableStateOf<List<EditorItem>>(emptyList())

    val itemsState: State<List<EditorItem>> get() = itemsStateSink

    internal var requestedField by mutableStateOf<String?>(null)

    val initialFocusRequestedState = mutableStateOf(initialFocusRequested)

    @Composable
    fun initialFocusRequesterEffect(): FocusRequester2 {
        val focusRequester = remember { FocusRequester2() }
        // Auto focus the text field
        // on launch.
        LaunchedEffect(focusRequester) {
            var initialFocusRequested by initialFocusRequestedState
            if (!initialFocusRequested) {
                delay(100L)
                if (!initialFocusRequested) focusRequester.requestFocus()
                // do not request it the second time
                initialFocusRequested = true
            }
        }
        return focusRequester
    }

    fun updateItems(items: List<EditorItem>) {
        itemsStateSink.value = items
    }
}
