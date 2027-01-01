package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.input.TextFieldValue
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.feature.editor.keyboard.editorSaveShortcuts
import com.artemchep.keyguard.feature.environments.edit.EnvironmentEditState
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationComposeHarness
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.click
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvent
import com.artemchep.keyguard.feature.navigation.press
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.withNavigationHarness
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.ui.MutableFabScope
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithDescription
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EditorSaveTest {
    @Test
    fun saveActionHasItsCurrentAccessibleLabelEvenWhenCollapsed() = withNavigationHarness {
        val expanded = mutableStateOf(true)
        var editor by mutableStateOf(EditorState())
        var saves = 0
        start(
            object : Route {
                @Composable
                override fun Content() {
                    val state = rememberSaveFabState(onSave = { saves++ })
                    MutableFabScope(state, expanded).EditorSaveFab(editor)
                }
            },
        )
        click(scene.nodeWithDescription("Save").boundsInRoot.center)
        assertEquals(1, saves)

        expanded.value = false
        editor = editor.copy(saveFeedback = EditorState.SaveFeedback.SaveAgain)
        frame()
        click(scene.nodeWithDescription("Save again").boundsInRoot.center)
        assertEquals(2, saves)
    }

    @Test
    fun otherModifiersDoNotSave() = withNavigationHarness {
        val editor = Editor()
        start(routerHost("root", editor))
        val mac = CurrentPlatform is Platform.Desktop.MacOS
        for (key in listOf(Key.S, Key.Enter)) {
            press(key)
            press(key, ctrl = mac, meta = !mac)
            press(key, ctrl = !mac, meta = mac, shift = true)
        }
        assertTrue(editor.saved.isEmpty())
    }

    @Test
    fun bothShortcutsSaveOnceAndPlainEnterStillEditsNotes() = withNavigationHarness {
        val editor = Editor()
        start(routerHost("root", editor))
        save(Key.S)
        assertEquals(listOf("notes"), editor.saved)

        val field = scene.mergedNodes()
            .first { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "notes" }
        click(field.boundsInRoot.center)
        press(Key.Enter)
        assertTrue('\n' in editor.notes)
        val edited = editor.notes
        save(Key.Enter)
        save(Key.S)
        assertEquals(edited, editor.notes)
        assertEquals(listOf("notes", edited, edited), editor.saved)
    }

    @Test
    fun busyOrDisabledEditorDoesNotSave() = withNavigationHarness {
        val editor = Editor()
        start(routerHost("root", editor))
        editor.busy = true
        frame()
        save(Key.S)
        editor.busy = false
        editor.enabled = false
        frame()
        save(Key.Enter)
        assertTrue(editor.saved.isEmpty())

        editor.enabled = true
        frame()
        save(Key.Enter)
        assertEquals(listOf("notes"), editor.saved)
    }

    private fun NavigationComposeHarness.save(key: Key) {
        val mac = CurrentPlatform is Platform.Desktop.MacOS
        press(key, ctrl = !mac, meta = mac)
    }

    private class Editor : Route {
        private var field by mutableStateOf(TextFieldValue("notes"))
        val notes get() = field.text
        var busy by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        val saved = mutableListOf<String>()

        @Composable
        override fun Content() {
            val draft = notes
            val entry = LocalNavigationEntry.current
            val onSave = remember { MutableStateFlow<(() -> Unit)?>(null) }
            val state = EnvironmentEditState(
                title = "",
                actions = persistentListOf(),
                content = null,
                onSave = if (enabled) ({ saved += draft }) else null,
                fileDrop = null,
                busy = busy,
            )
            SideEffect {
                onSave.value = state.enabledSave
            }
            // Run the producer synchronously so each simulated key sees the latest draft.
            DisposableEffect(entry) {
                val scope = CoroutineScope(Dispatchers.Unconfined)
                val producer = object : RememberStateFlowScope by AddStateTestScope(scope) {
                    override fun interceptKeyEvent(interceptorFlow: Flow<((KeyPress) -> Boolean)?>) =
                        entry.interceptKeyEvent(scope, interceptorFlow)
                }
                producer.editorSaveShortcuts(onSave)
                onDispose { scope.cancel() }
            }
            BasicTextField(
                value = field,
                onValueChange = { field = it },
            )
        }
    }
}
