package com.artemchep.keyguard.android.autofillkeyboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

private const val APP = "com.example.app"

@OptIn(ExperimentalCoroutinesApi::class)
class AutofillKeyboardDigitsTest {
    @Test
    fun typesEachDigitIntoTheFieldTheAppMovesTo() = runTest {
        val target = fakeTarget(fieldCount = 6, autoAdvanceMs = 50L)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123456")
        assertEquals(6, typed)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), target.texts)
        assertEquals(emptyList(), target.tabTimes)
        // Waits only as long as the app takes to move on.
        assertEquals(5 * 50L, currentTime)
    }

    @Test
    fun pressesTabWhenTheFocusStays() = runTest {
        val target = fakeTarget(fieldCount = 6)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123456")
        assertEquals(6, typed)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), target.texts)
        // After each digit but the last, once the app didn't move on.
        assertEquals(listOf(300L, 600L, 900L, 1200L, 1500L), target.tabTimes)
    }

    @Test
    fun waitsForTheAppUpToTheTimeout() = runTest {
        val target = fakeTarget(fieldCount = 2, autoAdvanceMs = DIGIT_FOCUS_TIMEOUT_MS - 1L)
        assertEquals(2, typeDigits(target, inputSessionId = target.inputSessionId, code = "12"))
        assertEquals(listOf("1", "2"), target.texts)
        assertEquals(emptyList(), target.tabTimes)
    }

    @Test
    fun typesTheRestIntoAFieldThatKeepsTheFocus() = runTest {
        // Tab does nothing here.
        val target = fakeTarget(fieldCount = 1, tabMovesFocus = false)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123456")
        assertEquals(6, typed)
        assertEquals(listOf("123456"), target.texts)
        assertEquals(5, target.tabTimes.size)
    }

    @Test
    fun replacesTheTextOfEachField() = runTest {
        val target = fakeTarget(fieldCount = 3, autoAdvanceMs = 10L, initialText = "9")
        assertEquals(3, typeDigits(target, inputSessionId = target.inputSessionId, code = "123"))
        assertEquals(listOf("1", "2", "3"), target.texts)
    }

    @Test
    fun skipsWhitespaceInTheCode() = runTest {
        val target = fakeTarget(fieldCount = 6, autoAdvanceMs = 10L)
        assertEquals(6, typeDigits(target, inputSessionId = target.inputSessionId, code = "123 456"))
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), target.texts)
    }

    @Test
    fun stopsWhenTheInputFinishesForGood() = runTest {
        // Tab from the last field moves the focus to a button.
        val target = fakeTarget(fieldCount = 2)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123456")
        assertEquals(2, typed)
        assertEquals(listOf("1", "2"), target.texts)
    }

    @Test
    fun stopsWhenTheFocusLeavesTheApp() = runTest {
        val target = fakeTarget(fieldCount = 3, autoAdvanceMs = 10L, nextPackageName = "com.example.other")
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123")
        assertEquals(1, typed)
        assertEquals(listOf("1", "", ""), target.texts)
    }

    @Test
    fun typesNothingIntoAStaleInput() = runTest {
        val target = fakeTarget(fieldCount = 2)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId - 1L, code = "12")
        assertEquals(0, typed)
        assertEquals(listOf("", ""), target.texts)
        assertEquals(emptyList(), target.tabTimes)
    }

    @Test
    fun typesIntoTheLatestFieldTheAppMovedTo() = runTest {
        // The app moves the focus twice in a row: the second field is
        // skipped, and the digit goes to the latest one.
        val target = fakeTarget(fieldCount = 3, autoAdvanceMs = 10L, advanceSteps = 2)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "12")
        assertEquals(2, typed)
        assertEquals(listOf("1", "", "2"), target.texts)
    }

    @Test
    fun followsARestartOfTheSameFieldAfterTheDigitLanded() = runTest {
        // As Chromium does: the field confirms the digit, then restarts.
        val target = fakeTarget(fieldCount = 3, restartAfterEditMs = 50L)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123")
        assertEquals(3, typed)
        assertEquals(listOf("1", "2", "3"), target.texts)
        // The restart is not the next field: Tab still moves on.
        assertEquals(listOf(300L, 600L), target.tabTimes)
    }

    @Test
    fun keepsTheDigitsOfAFieldThatRestartsAndKeepsTheFocus() = runTest {
        val target = fakeTarget(fieldCount = 1, tabMovesFocus = false, restartAfterEditMs = 50L)
        assertEquals(3, typeDigits(target, inputSessionId = target.inputSessionId, code = "123"))
        assertEquals(listOf("123"), target.texts)
    }

    @Test
    fun typesEachDigitOnceWhenTheAppMovesTheFocusBeforeTheFieldConfirms() = runTest {
        // As Brave does: the first edit after the keyboard shows restarts
        // the input of the field the user picked, which drops the digit.
        // Then the page moves the focus as soon as a field takes a digit,
        // before the field confirms it, and the input restarts in the next
        // field.
        val target = fakeTarget(fieldCount = 6, movesFocusBeforeConfirming = true, dropsFirstEdit = true)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123456")
        assertEquals(6, typed)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), target.texts)
        assertEquals(emptyList(), target.tabTimes)
    }

    @Test
    fun stopsAtAnInputThatTakesNoText() = runTest {
        // Tab from the last field moves the focus to a button.
        val target = fakeTarget(fieldCount = 2, buttonAfterLastField = true)
        val typed = typeDigits(target, inputSessionId = target.inputSessionId, code = "123456")
        assertEquals(2, typed)
        assertEquals(listOf("1", "2"), target.texts)
        assertEquals("", target.buttonText)
    }

    private fun TestScope.fakeTarget(
        fieldCount: Int,
        autoAdvanceMs: Long? = null,
        tabMovesFocus: Boolean = true,
        initialText: String = "",
        nextPackageName: String = APP,
        advanceSteps: Int = 1,
        restartAfterEditMs: Long? = null,
        buttonAfterLastField: Boolean = false,
        movesFocusBeforeConfirming: Boolean = false,
        dropsFirstEdit: Boolean = false,
    ) = FakeDigitsTarget(
        scope = backgroundScope,
        clock = { currentTime },
        fieldCount = fieldCount,
        autoAdvanceMs = autoAdvanceMs,
        tabMovesFocus = tabMovesFocus,
        initialText = initialText,
        nextPackageName = nextPackageName,
        advanceSteps = advanceSteps,
        restartAfterEditMs = restartAfterEditMs,
        buttonAfterLastField = buttonAfterLastField,
        movesFocusBeforeConfirming = movesFocusBeforeConfirming,
        dropsFirstEdit = dropsFirstEdit,
    )
}

/**
 * A form of [fieldCount] fields that each confirm a fill right away. The
 * app moves the focus to the next field [autoAdvanceMs] after a digit
 * lands, if set, and on Tab if [tabMovesFocus]. Past the last field the
 * input finishes, or moves to a button that takes no text.
 */
private class FakeDigitsTarget(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    fieldCount: Int,
    private val autoAdvanceMs: Long?,
    private val tabMovesFocus: Boolean,
    private val initialText: String,
    /** The app of the fields after the first. */
    private val nextPackageName: String,
    /** How many fields the app moves the focus by at once. */
    private val advanceSteps: Int,
    /** The field restarts its input this long after it confirms a digit, if set. */
    private val restartAfterEditMs: Long?,
    private val buttonAfterLastField: Boolean,
    /**
     * The app moves the focus as soon as a field takes a digit, and the
     * field never confirms it: the input restarts in the next field.
     */
    private val movesFocusBeforeConfirming: Boolean,
    /** The first edit is dropped, and the input of its field restarts. */
    private val dropsFirstEdit: Boolean,
) : AutofillKeyboardDigitsTarget {
    private var droppedFirstEdit = false

    private val fields = List(fieldCount) { FakeInputConnection(text = initialText) }

    /** The input of a focused button: anything sent to it goes nowhere. */
    private val button = FakeInputConnection(text = "")

    private var buttonFocused = false

    private var focused: Int? = 0

    override var inputSessionId = 1L
        private set

    override val inputStarts = MutableStateFlow<InputStart?>(InputStart(inputSessionId, APP))

    override val connection get() = if (buttonFocused) button else focused?.let(fields::getOrNull)

    val texts get() = fields.map { it.text.toString() }

    val buttonText get() = button.text.toString()

    val tabTimes = mutableListOf<Long>()

    override suspend fun awaitRestart(inputSessionId: Long): Long? = when {
        dropsFirstEdit && !droppedFirstEdit -> {
            droppedFirstEdit = true
            focused?.let { index -> fields[index].replaceFieldText(initialText) }
            restartSameField()
            this.inputSessionId
        }

        movesFocusBeforeConfirming -> {
            moveFocus()
            // Past the last field the input finishes: no restart.
            this.inputSessionId.takeIf { focused != null }
        }

        else -> awaitConfirmation()
    }

    /** The field confirms the fill; the app may move the focus or restart the input later. */
    private fun awaitConfirmation(): Long? {
        if (autoAdvanceMs != null) {
            scope.launch {
                delay(autoAdvanceMs)
                repeat(advanceSteps) { moveFocus() }
            }
        }
        if (restartAfterEditMs != null) {
            val restartedField = focused
            scope.launch {
                delay(restartAfterEditMs)
                if (focused == restartedField) {
                    restartSameField()
                }
            }
        }
        // The field confirmed the fill.
        return null
    }

    override fun sendTab() {
        tabTimes += clock()
        if (tabMovesFocus) {
            moveFocus()
        }
    }

    /** Starts the input of the focused field again, as Chromium does after an edit. */
    private fun restartSameField() {
        inputSessionId += 1
        inputStarts.value = InputStart(inputSessionId, APP)
    }

    /** Finishes the input of the field, then starts the next one, if any. */
    private fun moveFocus() {
        val index = focused
            ?: return
        inputSessionId += 1
        val next = index + 1
        if (next < fields.size) {
            focused = next
            inputSessionId += 1
            inputStarts.value = InputStart(inputSessionId, nextPackageName)
        } else {
            focused = null
            if (buttonAfterLastField) {
                buttonFocused = true
                inputSessionId += 1
                inputStarts.value = InputStart(inputSessionId, nextPackageName, textField = false)
            }
        }
    }
}
