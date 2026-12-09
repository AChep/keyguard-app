package com.artemchep.keyguard.android.autofillkeyboard

import android.app.KeyguardManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.getSystemService
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardSurface
import com.artemchep.keyguard.feature.autofillkeyboard.ImeAction

/** The package of the device lock screen. */
private const val SYSTEM_UI_PACKAGE_NAME = "com.android.systemui"

/** Where the field of the [info] is: one of Keyguard's own, the lock screen or else. */
internal fun InputMethodService.surfaceOf(info: EditorInfo): AutofillKeyboardSurface {
    val packageName = info.packageName
    val deviceLocked = getSystemService<KeyguardManager>()?.isKeyguardLocked == true
    return when {
        packageName == this.packageName -> AutofillKeyboardSurface.OwnApp
        deviceLocked || packageName == SYSTEM_UI_PACKAGE_NAME -> AutofillKeyboardSurface.DeviceLocked
        else -> AutofillKeyboardSurface.Normal
    }
}

/** Switches to the previous keyboard. Returns false if the system refused. */
internal fun InputMethodService.switchToPreviousKeyboard(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        switchToPreviousInputMethod()
    } else {
        val token = window.window?.attributes?.token
        val inputMethodManager = getSystemService<InputMethodManager>()
        if (token != null && inputMethodManager != null) {
            @Suppress("DEPRECATION")
            inputMethodManager.switchToLastInputMethod(token)
        } else {
            false
        }
    }

internal fun InputMethodService.showInputMethodPicker() {
    getSystemService<InputMethodManager>()?.showInputMethodPicker()
}

/**
 * Deletes the character before the cursor, or the selection. A key event
 * lets the field handle selections and surrogate pairs itself, and split
 * code boxes move back to the previous box on it.
 */
internal fun InputMethodService.deleteBackward() {
    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
}

/** Presses Tab in the field. Most apps move the focus to the next field on it. */
internal fun InputMethodService.sendTab() {
    sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB)
}

internal fun InputMethodService.performEditorAction(action: ImeAction) {
    val actionId = action.toEditorActionId()
        ?: return
    currentInputConnection?.performEditorAction(actionId)
}
