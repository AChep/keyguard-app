package com.artemchep.keyguard.android.autofillkeyboard

import android.view.inputmethod.InputConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** The most text around the cursor a fill reads to replace it. */
internal const val FILL_REPLACE_MAX_LENGTH = 4096

/**
 * How long a fill waits for the field to confirm the typed text, or to
 * restart its input.
 */
private const val FILL_RESTART_TIMEOUT_MS = 200L

/** The field a fill types into, as the keyboard service sees it now. */
internal interface AutofillKeyboardFillTarget {
    /** Changes on every input start and finish. */
    val inputSessionId: Long

    val connection: InputConnection?

    /**
     * Waits a short while for the field to confirm what was just sent to
     * the input of the [inputSessionId], or for that input to restart.
     * Returns the input session of the restart, or null if there was none.
     */
    suspend fun awaitRestart(inputSessionId: Long): Long?
}

/** An input that restarted on the same field. */
private data class InputRestart(
    val fromInputSessionId: Long,
    val toInputSessionId: Long,
)

/**
 * Types fills into the field of the keyboard service, and follows the
 * field's input to tell when a fill landed. The service feeds it the
 * input events on the main thread.
 */
internal class AutofillKeyboardTyping(
    private val currentInputSessionId: () -> Long,
    private val currentConnection: () -> InputConnection?,
    private val sendTabKey: () -> Unit,
) : AutofillKeyboardDigitsTarget {
    /** Counts the moves of the selection end, which confirm a typed text. */
    private val selectionEndMoves = MutableStateFlow(0L)

    /** The latest input that restarted on the same field. */
    private val inputRestarts = MutableStateFlow<InputRestart?>(null)

    override val inputStarts = MutableStateFlow<InputStart?>(null)

    override val inputSessionId: Long
        get() = currentInputSessionId()

    override val connection: InputConnection?
        get() = currentConnection()

    fun onStartInput(
        previousInputSessionId: Long,
        inputSessionId: Long,
        packageName: String?,
        textField: Boolean,
        restarting: Boolean,
    ) {
        inputStarts.value = InputStart(
            inputSessionId = inputSessionId,
            packageName = packageName,
            textField = textField,
        )
        if (restarting) {
            inputRestarts.value = InputRestart(
                fromInputSessionId = previousInputSessionId,
                toInputSessionId = inputSessionId,
            )
        }
    }

    fun onUpdateSelection(
        oldSelEnd: Int,
        newSelEnd: Int,
    ) {
        if (newSelEnd != oldSelEnd) {
            selectionEndMoves.value += 1
        }
    }

    /** Types the [value], see [typeIntoField]. */
    suspend fun type(
        value: String,
        inputSessionId: Long,
    ): Boolean = typeIntoField(
        target = this,
        inputSessionId = inputSessionId,
        value = value,
    )

    /** Types the [code] digit by digit, see [typeDigits]. Returns false if it typed none. */
    suspend fun typeDigits(
        code: String,
        inputSessionId: Long,
    ): Boolean = typeDigits(
        target = this,
        inputSessionId = inputSessionId,
        code = code,
    ) > 0

    override fun sendTab() = sendTabKey()

    override suspend fun awaitRestart(inputSessionId: Long): Long? {
        // Nothing ran on the main thread since the text was sent, so the
        // field could not confirm it yet.
        val selectionEndMovesBefore = selectionEndMoves.value
        val restarts = inputRestarts
            .filterNotNull()
            .filter { it.fromInputSessionId == inputSessionId }
            .map<InputRestart, Long?> { it.toInputSessionId }
        val confirmations = selectionEndMoves
            .filter { it != selectionEndMovesBefore }
            .map<Long, Long?> { null }
        return withTimeoutOrNull(FILL_RESTART_TIMEOUT_MS) {
            merge(restarts, confirmations).first()
        }
    }
}

/** The text of a field around its cursor, read before a fill replaces it. */
internal class FieldText(
    val before: CharSequence,
    val after: CharSequence,
    val selected: CharSequence?,
) {
    /** The whole text of the field, as far as it was read. */
    val text: String
        get() = "$before${selected ?: ""}$after"
}

/**
 * Types the [value] into the field of the [target], replacing its text,
 * if the input is still the [inputSessionId] the fill was meant for.
 * Returns false if the fill was dropped: the input changed or there is
 * no field. Returns once the field confirmed the text, or after a short
 * wait, so that the effects after the fill run on the typed text.
 *
 * Chromium may restart the input on the first read or edit after the
 * keyboard shows or the focus moves, which drops what was sent on the old
 * connection. Then the fill is typed again, once, into the restarted
 * input of the same field.
 */
internal suspend fun typeIntoField(
    target: AutofillKeyboardFillTarget,
    inputSessionId: Long,
    value: String,
): Boolean = typeIntoFieldSession(
    target = target,
    inputSessionId = inputSessionId,
    value = value,
) != null

/**
 * Types the [value] as [typeIntoField] does. Returns the input session
 * the value landed in: the [inputSessionId], or the restarted input of
 * the same field. Returns null if the fill was dropped.
 *
 * An input that restarts before the field confirmed the text is the same
 * field if its text is the [value], as the edit landed, or the text from
 * before the edit, as the restart dropped it. A page that moves the focus
 * on as soon as a field gets text restarts the input in the next field
 * before the field confirms it, so for a field the focus was just
 * [movedTo] an unchanged text means the next field: the edit landed.
 */
internal suspend fun typeIntoFieldSession(
    target: AutofillKeyboardFillTarget,
    inputSessionId: Long,
    value: String,
    movedTo: Boolean = false,
): Long? {
    val connection = target.connectionOf(inputSessionId)
        ?: return null
    val textBefore = connection.readFieldText()
    connection.replaceFieldText(value, textBefore)
    val restartedInputSessionId = target.awaitRestart(inputSessionId)
    return if (restartedInputSessionId != null) {
        target.landedAfterRestart(
            inputSessionId = inputSessionId,
            restartedInputSessionId = restartedInputSessionId,
            value = value,
            textBefore = textBefore,
            movedTo = movedTo,
        )
    } else {
        inputSessionId
    }
}

/**
 * The input session the [value] landed in, once the input [inputSessionId]
 * restarted as [restartedInputSessionId] before the field confirmed it,
 * see [typeIntoFieldSession]. Types the [value] again into a field whose
 * text the restart left as it was [textBefore] the edit. Returns null if
 * the input moved on after the restart.
 */
private suspend fun AutofillKeyboardFillTarget.landedAfterRestart(
    inputSessionId: Long,
    restartedInputSessionId: Long,
    value: String,
    textBefore: FieldText?,
    movedTo: Boolean,
): Long? {
    val restartedConnection = connectionOf(restartedInputSessionId)
    val textNow = restartedConnection?.readFieldText()
    // Unknown texts count as unchanged.
    val unchanged = textNow == null || textBefore == null || textNow.text == textBefore.text
    return when {
        restartedConnection == null -> null
        // The edit landed, then the input restarted.
        textNow?.text == value -> restartedInputSessionId
        // The restart dropped the edit.
        unchanged && !movedTo -> {
            restartedConnection.replaceFieldText(value, textNow)
            awaitRestart(restartedInputSessionId)
            restartedInputSessionId
        }

        else -> inputSessionId
    }
}

/** The connection of the field, if its input is still the [inputSessionId]. */
private fun AutofillKeyboardFillTarget.connectionOf(inputSessionId: Long): InputConnection? =
    connection?.takeIf { this.inputSessionId == inputSessionId }

/** Replaces the text of the field with the [value], see [replaceFieldText]. */
internal fun InputConnection.replaceFieldText(value: String) {
    replaceFieldText(
        value = value,
        text = readFieldText(),
    )
}

/** The text of the field of the [target]'s input [inputSessionId], if it is still that input. */
internal fun AutofillKeyboardFillTarget.fieldTextOf(inputSessionId: Long): String? =
    connectionOf(inputSessionId)
        ?.readFieldText()
        ?.text

/**
 * Reads at most [FILL_REPLACE_MAX_LENGTH] characters on each side of the
 * cursor, or returns null if the field refuses to tell.
 */
internal fun InputConnection.readFieldText(): FieldText? {
    val before = getTextBeforeCursor(FILL_REPLACE_MAX_LENGTH, 0)
    val after = getTextAfterCursor(FILL_REPLACE_MAX_LENGTH, 0)
    return if (before != null && after != null) {
        FieldText(
            before = before,
            after = after,
            selected = getSelectedText(0),
        )
    } else {
        null
    }
}

/**
 * Replaces the [text] of the field with the [value] in one batch edit, as
 * autofill does. Without the [text], only commits the [value].
 */
internal fun InputConnection.replaceFieldText(
    value: String,
    text: FieldText?,
) {
    beginBatchEdit()
    try {
        finishComposingText()
        if (text != null) {
            // The text around the cursor leaves the selection out.
            if (!text.selected.isNullOrEmpty()) {
                commitText("", 1)
            }
            deleteSurroundingText(text.before.length, text.after.length)
        }
        commitText(value, 1)
    } finally {
        endBatchEdit()
    }
}
