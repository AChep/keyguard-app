package com.artemchep.keyguard.android.autofillkeyboard

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How long typing a code digit by digit waits for the app to move the
 * focus after a digit, and again after pressing Tab.
 */
internal const val DIGIT_FOCUS_TIMEOUT_MS = 300L

/** An input that started, as the keyboard service saw it. */
internal data class InputStart(
    val inputSessionId: Long,
    val packageName: String?,
    /** The input takes text. A browser starts one that doesn't for a focused button. */
    val textField: Boolean = true,
)

/** The fields that typing a code digit by digit moves through. */
internal interface AutofillKeyboardDigitsTarget : AutofillKeyboardFillTarget {
    /** The latest input that started, or null before the first. */
    val inputStarts: StateFlow<InputStart?>

    /** Presses Tab in the field. Most apps move the focus to the next field on it. */
    fun sendTab()
}

/** The field the next digit goes to, and the digits typed into it so far. */
private data class DigitField(
    val inputSessionId: Long,
    val text: String,
    /** The focus just moved to the field, see [typeIntoFieldSession]. */
    val movedTo: Boolean = false,
)

/**
 * The [field] after waiting for the focus to leave it, with the input of
 * its latest restart, and the input that [started] after it, if any.
 */
private class FocusWait(
    val field: DigitField,
    val started: InputStart?,
)

/**
 * Types the [code] one digit at a time, for a code split into one field
 * per digit, starting in the input [inputSessionId].
 *
 * After each digit, waits up to [DIGIT_FOCUS_TIMEOUT_MS] for the app to
 * move the focus itself: a new input that starts in the same app takes
 * the next digit. If the focus stays, presses Tab and waits again; if it
 * still stays, the field takes the next digit too. Each digit replaces
 * the text of its field with the digits typed into that field so far, as
 * a fill does. Stops when the focus leaves the app or moves to something
 * that takes no text, or the input finishes and no other starts.
 *
 * Chromium restarts the input of a field after an edit, sometimes after
 * the field confirmed it. A new input whose field holds exactly the digits
 * typed into the previous one is that restart, not the next field. A
 * restart before the field confirmed a digit is told apart as a fill does.
 *
 * Returns how many digits it typed.
 */
internal suspend fun typeDigits(
    target: AutofillKeyboardDigitsTarget,
    inputSessionId: Long,
    code: String,
): Int {
    val digits = code.filterNot(Char::isWhitespace)
    val packageName = target.inputStarts.value
        ?.takeIf { it.inputSessionId == inputSessionId }
        ?.packageName
    var field = if (packageName != null) {
        DigitField(
            inputSessionId = inputSessionId,
            text = "",
        )
    } else {
        null
    }
    var typed = 0
    while (field != null && typed < digits.length) {
        val value = field.text + digits[typed]
        val landedInputSessionId = typeIntoFieldSession(
            target = target,
            inputSessionId = field.inputSessionId,
            value = value,
            movedTo = field.movedTo,
        )
        if (landedInputSessionId != null) {
            typed += 1
        }
        field = if (landedInputSessionId != null && typed < digits.length) {
            val landed = DigitField(
                inputSessionId = landedInputSessionId,
                text = value,
            )
            target.awaitNextDigitField(landed, packageName)
        } else {
            null
        }
    }
    return typed
}

/**
 * Waits for the field of the next digit, after the digits landed in the
 * [field]. Returns null if there is none.
 */
private suspend fun AutofillKeyboardDigitsTarget.awaitNextDigitField(
    field: DigitField,
    packageName: String?,
): DigitField? {
    val firstWait = awaitFocusMove(field)
    val wait = if (firstWait.started != null) {
        firstWait
    } else {
        sendTab()
        awaitFocusMove(firstWait.field)
    }
    val started = wait.started
    return when {
        // The field keeps the focus and takes the next digit too.
        started == null -> wait.field
            .copy(movedTo = false)
            .takeIf {
                // Otherwise the input finished, and no other started.
                inputSessionId == it.inputSessionId
            }

        // The focus left the app, or moved to a button.
        started.packageName != packageName || !started.textField -> null
        else -> DigitField(
            inputSessionId = started.inputSessionId,
            text = "",
            movedTo = true,
        )
    }
}

/**
 * Waits up to [DIGIT_FOCUS_TIMEOUT_MS] for an input other than the
 * [field] to start. Follows the restarts of the field meanwhile.
 */
private suspend fun AutofillKeyboardDigitsTarget.awaitFocusMove(
    field: DigitField,
): FocusWait {
    var current = field
    val started = withTimeoutOrNull(DIGIT_FOCUS_TIMEOUT_MS) {
        var start: InputStart
        do {
            start = awaitInputStartAfter(current.inputSessionId)
            val restart = isRestartOf(start, current)
            if (restart) {
                current = current.copy(inputSessionId = start.inputSessionId)
            }
        } while (restart)
        start
    }
    return FocusWait(
        field = current,
        started = started,
    )
}

/** The input [start] is a restart of the [field]: its field holds exactly the field's digits. */
private fun AutofillKeyboardDigitsTarget.isRestartOf(
    start: InputStart,
    field: DigitField,
): Boolean = start.textField &&
    fieldTextOf(start.inputSessionId) == field.text

/** The latest input that started after the input [inputSessionId]. */
private suspend fun AutofillKeyboardDigitsTarget.awaitInputStartAfter(
    inputSessionId: Long,
): InputStart {
    inputStarts.first { start ->
        start != null && start.inputSessionId > inputSessionId
    }
    // Another input may have started on top of it since.
    return requireNotNull(inputStarts.value)
}
