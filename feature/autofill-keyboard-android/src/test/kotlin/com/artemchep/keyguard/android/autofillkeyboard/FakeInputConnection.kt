package com.artemchep.keyguard.android.autofillkeyboard

import android.os.Bundle
import android.os.Handler
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo

/**
 * A text field behind an input connection, as the platform's base input
 * connection edits it. Records the name of every edit call.
 */
internal class FakeInputConnection(
    text: String,
    cursor: Int = text.length,
    selectionStart: Int = cursor,
    selectionEnd: Int = cursor,
    composing: Boolean = false,
    private val readableBefore: Boolean = true,
    private val readableAfter: Boolean = true,
    /** Like a connection the app replaced: reads fail and edits are dropped. */
    private val dead: Boolean = false,
) : InputConnection {
    val text = StringBuilder(text)

    var selectionStart = selectionStart
        private set

    var selectionEnd = selectionEnd
        private set

    private var composingRange: IntRange? = if (composing) 0 until text.length else null

    val calls = mutableListOf<String>()

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? = if (readableBefore && !dead) {
        text.substring((selectionStart - n).coerceAtLeast(0), selectionStart)
    } else {
        null
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? = if (readableAfter && !dead) {
        text.substring(selectionEnd, (selectionEnd + n).coerceAtMost(text.length))
    } else {
        null
    }

    override fun getSelectedText(flags: Int): CharSequence? = if (dead) {
        null
    } else {
        text.substring(selectionStart, selectionEnd).takeIf { it.isNotEmpty() }
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        calls += "deleteSurroundingText"
        if (dead) return true
        // Excludes the selection, as the platform does.
        val afterEnd = (selectionEnd + afterLength).coerceAtMost(text.length)
        text.delete(selectionEnd, afterEnd)
        val beforeStart = (selectionStart - beforeLength).coerceAtLeast(0)
        text.delete(beforeStart, selectionStart)
        val removed = selectionStart - beforeStart
        selectionStart -= removed
        selectionEnd -= removed
        return true
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        calls += "commitText"
        if (dead) return true
        val range = composingRange
        val start = range?.first ?: selectionStart
        val end = range?.let { it.last + 1 } ?: selectionEnd
        this.text.replace(start, end, text.toString())
        selectionStart = start + text.length
        selectionEnd = selectionStart
        composingRange = null
        return true
    }

    override fun finishComposingText(): Boolean {
        calls += "finishComposingText"
        composingRange = null
        return true
    }

    override fun beginBatchEdit(): Boolean {
        calls += "beginBatchEdit"
        return true
    }

    override fun endBatchEdit(): Boolean {
        calls += "endBatchEdit"
        return false
    }

    override fun getCursorCapsMode(reqModes: Int): Int = 0

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        unexpected("deleteSurroundingTextInCodePoints")

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
        unexpected("setComposingText")

    override fun setComposingRegion(start: Int, end: Int): Boolean = unexpected("setComposingRegion")

    override fun commitCompletion(text: CompletionInfo?): Boolean = unexpected("commitCompletion")

    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = unexpected("commitCorrection")

    override fun setSelection(start: Int, end: Int): Boolean = unexpected("setSelection")

    override fun performEditorAction(editorAction: Int): Boolean = unexpected("performEditorAction")

    override fun performContextMenuAction(id: Int): Boolean = unexpected("performContextMenuAction")

    override fun sendKeyEvent(event: KeyEvent?): Boolean = unexpected("sendKeyEvent")

    override fun clearMetaKeyStates(states: Int): Boolean = unexpected("clearMetaKeyStates")

    override fun reportFullscreenMode(enabled: Boolean): Boolean = unexpected("reportFullscreenMode")

    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean =
        unexpected("performPrivateCommand")

    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = unexpected("requestCursorUpdates")

    override fun getHandler(): Handler? = null

    override fun closeConnection() = Unit

    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean =
        unexpected("commitContent")

    private fun unexpected(name: String): Boolean {
        calls += name
        error("A fill must not call $name.")
    }
}
