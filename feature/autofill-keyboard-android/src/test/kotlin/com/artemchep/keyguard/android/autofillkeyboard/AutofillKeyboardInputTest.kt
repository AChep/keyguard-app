package com.artemchep.keyguard.android.autofillkeyboard

import android.view.inputmethod.InputConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class AutofillKeyboardInputTest {
    @Test
    fun replacesTheTextAroundTheCursor() {
        val field = FakeInputConnection(text = "old-user", cursor = 3)
        field.replaceFieldText("kg@example.test")
        assertEquals("kg@example.test", field.text.toString())
        assertEquals(field.text.length, field.selectionStart)
        assertEquals(field.selectionStart, field.selectionEnd)
    }

    @Test
    fun typesIntoAnEmptyField() {
        val field = FakeInputConnection(text = "", cursor = 0)
        field.replaceFieldText("secret")
        assertEquals("secret", field.text.toString())
    }

    @Test
    fun replacesASelectionAndTheTextAroundIt() {
        val field = FakeInputConnection(text = "abcdef", selectionStart = 2, selectionEnd = 4)
        field.replaceFieldText("xyz")
        assertEquals("xyz", field.text.toString())
    }

    @Test
    fun replacesAComposingText() {
        val field = FakeInputConnection(text = "abc", cursor = 3, composing = true)
        field.replaceFieldText("xyz")
        assertEquals("xyz", field.text.toString())
        assertTrue(field.calls.indexOf("finishComposingText") < field.calls.indexOf("deleteSurroundingText"))
    }

    @Test
    fun onlyCommitsWhenTheTextBeforeTheCursorIsUnknown() {
        val field = FakeInputConnection(text = "abc", cursor = 3, readableBefore = false)
        field.replaceFieldText("xyz")
        assertEquals("abcxyz", field.text.toString())
        assertFalse("deleteSurroundingText" in field.calls)
    }

    @Test
    fun onlyCommitsWhenTheTextAfterTheCursorIsUnknown() {
        val field = FakeInputConnection(text = "abc", cursor = 0, readableAfter = false)
        field.replaceFieldText("xyz")
        assertEquals("xyzabc", field.text.toString())
        assertFalse("deleteSurroundingText" in field.calls)
    }

    @Test
    fun editsInOneBatch() {
        val field = FakeInputConnection(text = "abc", cursor = 1)
        field.replaceFieldText("xyz")
        assertEquals("beginBatchEdit", field.calls.first())
        assertEquals("endBatchEdit", field.calls.last())
        assertEquals(1, field.calls.count { it == "beginBatchEdit" })
        assertEquals(1, field.calls.count { it == "endBatchEdit" })
    }

    @Test
    fun replacesAtMostTheReadLimitOnEachSide() {
        val long = "a".repeat(FILL_REPLACE_MAX_LENGTH + 10)
        val field = FakeInputConnection(text = long, cursor = long.length)
        field.replaceFieldText("xyz")
        assertEquals("a".repeat(10) + "xyz", field.text.toString())
    }

    @Test
    fun typesIntoTheSameInputSession() = runTest {
        val field = FakeInputConnection(text = "old", cursor = 3)
        val target = FakeFillTarget(inputSessionId = 7L, connection = field)
        val typed = typeIntoField(target, inputSessionId = 7L, value = "new")
        assertTrue(typed)
        assertEquals("new", field.text.toString())
    }

    @Test
    fun dropsTheFillOfAStaleInputSession() = runTest {
        val field = FakeInputConnection(text = "old", cursor = 3)
        val target = FakeFillTarget(inputSessionId = 8L, connection = field)
        val typed = typeIntoField(target, inputSessionId = 7L, value = "new")
        assertFalse(typed)
        assertEquals("old", field.text.toString())
        assertEquals(emptyList(), field.calls)
    }

    @Test
    fun dropsTheFillWithoutAField() = runTest {
        val target = FakeFillTarget(inputSessionId = 7L, connection = null)
        val typed = typeIntoField(target, inputSessionId = 7L, value = "new")
        assertFalse(typed)
    }

    @Test
    fun typesAgainIntoTheRestartedInputOfTheField() = runTest {
        // The old connection went dead: it drops everything sent to it.
        val old = FakeInputConnection(text = "", cursor = 0, dead = true)
        val restarted = FakeInputConnection(text = "", cursor = 0)
        val target = FakeFillTarget(inputSessionId = 7L, connection = old)
        target.restart = { FakeFillTarget.Restart(inputSessionId = 8L, connection = restarted) }
        val typed = typeIntoField(target, inputSessionId = 7L, value = "new")
        assertTrue(typed)
        // Waits for the fill typed again too.
        assertEquals(listOf(7L, 8L), target.awaitedInputSessionIds)
        assertEquals("new", restarted.text.toString())
    }

    @Test
    fun keepsAFillThatLandedBeforeTheRestart() = runTest {
        // The first fill landed, and the input restarted after it.
        val field = FakeInputConnection(text = "old", cursor = 3)
        val target = FakeFillTarget(inputSessionId = 7L, connection = field)
        target.restart = { FakeFillTarget.Restart(inputSessionId = 8L, connection = field) }
        assertEquals(8L, typeIntoFieldSession(target, inputSessionId = 7L, value = "new"))
        assertEquals("new", field.text.toString())
        // Not typed again.
        assertEquals(listOf(7L), target.awaitedInputSessionIds)
        assertEquals(1, field.calls.count { it.startsWith("commitText") })
    }

    @Test
    fun typesAgainIntoTheSameFieldWhenItsTextIsUnchanged() = runTest {
        // The restart dropped the fill: the restarted input of the field
        // holds its old text.
        val field = FakeInputConnection(text = "old", cursor = 3)
        val restarted = FakeInputConnection(text = "old", cursor = 3)
        val target = FakeFillTarget(inputSessionId = 7L, connection = field)
        target.restart = { FakeFillTarget.Restart(inputSessionId = 8L, connection = restarted) }
        assertEquals(8L, typeIntoFieldSession(target, inputSessionId = 7L, value = "new"))
        assertEquals("new", restarted.text.toString())
        assertEquals(listOf(7L, 8L), target.awaitedInputSessionIds)
    }

    @Test
    fun neverTypesIntoAnotherFieldWithOtherText() = runTest {
        // The page moved the focus to a field of its own text.
        val field = FakeInputConnection(text = "", cursor = 0)
        val other = FakeInputConnection(text = "other", cursor = 5)
        val target = FakeFillTarget(inputSessionId = 7L, connection = field)
        target.restart = { FakeFillTarget.Restart(inputSessionId = 8L, connection = other) }
        assertEquals(7L, typeIntoFieldSession(target, inputSessionId = 7L, value = "new"))
        assertEquals("new", field.text.toString())
        assertEquals("other", other.text.toString())
    }

    @Test
    fun neverTypesAgainIntoAnEmptyFieldAfterTheFocusMovedOn() = runTest {
        // The focus moved to this field, and the page moves it on as soon
        // as the field gets text: an empty field after the edit is the next.
        val field = FakeInputConnection(text = "", cursor = 0)
        val next = FakeInputConnection(text = "", cursor = 0)
        val target = FakeFillTarget(inputSessionId = 7L, connection = field)
        target.restart = { FakeFillTarget.Restart(inputSessionId = 8L, connection = next) }
        assertEquals(7L, typeIntoFieldSession(target, inputSessionId = 7L, value = "1", movedTo = true))
        assertEquals("1", field.text.toString())
        assertEquals("", next.text.toString())
    }

    @Test
    fun dropsTheFillWhenTheInputMovedOnAfterARestart() = runTest {
        val old = FakeInputConnection(text = "", cursor = 0, dead = true)
        val other = FakeInputConnection(text = "other", cursor = 5)
        val target = FakeFillTarget(inputSessionId = 7L, connection = old)
        target.restart = {
            // The field restarted, then the focus moved to another field.
            FakeFillTarget.Restart(inputSessionId = 8L, connection = other, currentInputSessionId = 10L)
        }
        val typed = typeIntoField(target, inputSessionId = 7L, value = "new")
        assertFalse(typed)
        assertEquals("other", other.text.toString())
    }

    @Test
    fun reportsTheInputSessionTheFillLandedIn() = runTest {
        val field = FakeInputConnection(text = "", cursor = 0)
        val target = FakeFillTarget(inputSessionId = 7L, connection = field)
        assertEquals(7L, typeIntoFieldSession(target, inputSessionId = 7L, value = "a"))
        target.restart = { FakeFillTarget.Restart(inputSessionId = 8L, connection = field) }
        assertEquals(8L, typeIntoFieldSession(target, inputSessionId = 7L, value = "b"))
        assertEquals("b", field.text.toString())
        assertEquals(null, typeIntoFieldSession(target, inputSessionId = 7L, value = "c"))
    }
}

/** A field that confirms every fill, unless its input [restart]s. */
private class FakeFillTarget(
    override var inputSessionId: Long,
    override var connection: InputConnection?,
) : AutofillKeyboardFillTarget {
    class Restart(
        val inputSessionId: Long,
        val connection: InputConnection?,
        val currentInputSessionId: Long = inputSessionId,
    )

    var restart: (() -> Restart)? = null

    val awaitedInputSessionIds = mutableListOf<Long>()

    override suspend fun awaitRestart(inputSessionId: Long): Long? {
        awaitedInputSessionIds += inputSessionId
        val restart = restart?.invoke()
            ?: return null
        this.restart = null
        this.inputSessionId = restart.currentInputSessionId
        this.connection = restart.connection
        return restart.inputSessionId
    }
}
