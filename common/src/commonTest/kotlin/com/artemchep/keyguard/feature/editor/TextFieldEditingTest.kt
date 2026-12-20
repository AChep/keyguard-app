package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class TextFieldEditingTest {
    @Test
    fun initialModelUsesCurrentRevisionAndRejectsRetiredEdits() = runTest {
        val handle = TextFieldHandle(MutableStateFlow(TextCell("saved", revision = 3)), id = "title")
        val state = handle.fieldStateIn(backgroundScope) { it.model(hint = "hint") }
        val initial = state.value
        assertEquals("title", initial.state.id)
        assertEquals("saved", initial.text)
        assertEquals(3, initial.textRevision)
        assertEquals("hint", initial.hint)

        val edit = assertNotNull(initial.onChange)
        edit("first")
        edit("second")
        assertEquals(TextCell("second", revision = 3), handle.sink.value)
        assertNotNull(initial.onSetText)("replacement")
        edit("late")
        assertEquals(TextCell("replacement", revision = 4), handle.sink.value)
    }

    @Test
    fun validationCanArriveAfterAnEditAndAProgrammaticReplacement() = runTest {
        val handle = TextFieldHandle(MutableStateFlow(TextCell("saved")))
        val pending = CompletableDeferred<String>()
        val errors = flow { emit(pending.await()) }
        val state = handle.fieldStateIn(backgroundScope, errors) { field, error ->
            field.model(error = error)
        }
        assertEquals("saved", state.value.text)
        backgroundScope.launch { state.collect() }
        runCurrent()
        assertNotNull(state.value.onChange)("typed")
        runCurrent()
        assertEquals("typed", state.value.text)
        handle.setText("selected")
        runCurrent()
        assertEquals("selected", state.value.text)
        assertNull(state.value.error)
        pending.complete("warning")
        runCurrent()
        assertEquals("warning", state.value.error)
        assertEquals("selected", state.value.text)
        assertEquals(1, state.value.textRevision)
    }
}
