package com.artemchep.keyguard.android.autofillkeyboard

import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardEditor
import com.artemchep.keyguard.feature.autofillkeyboard.FieldKind
import com.artemchep.keyguard.feature.autofillkeyboard.ImeAction

/**
 * The field the [info] describes, as plain values, or null if the field
 * takes no text. The input started now, as the
 * [SystemClock.elapsedRealtime] clock tells.
 */
internal fun autofillKeyboardEditorOf(
    info: EditorInfo,
    inputSessionId: Long,
): AutofillKeyboardEditor? = if (info.inputType == InputType.TYPE_NULL) {
    null
} else {
    autofillKeyboardEditorOfText(info, inputSessionId)
}

private fun autofillKeyboardEditorOfText(
    info: EditorInfo,
    inputSessionId: Long,
) = AutofillKeyboardEditor(
    inputSessionId = inputSessionId,
    packageName = info.packageName.orEmpty(),
    startedAtMs = SystemClock.elapsedRealtime(),
    hostViewId = hostViewIdOf(info),
    fieldKind = fieldKindOf(info.inputType),
    imeAction = imeActionOf(info.imeOptions),
    noPersonalizedLearning = noPersonalizedLearningOf(info.imeOptions),
)

/**
 * The view id of the field's host view, or null if the field is a
 * virtual view or the platform doesn't tell.
 */
private fun hostViewIdOf(info: EditorInfo): Int? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        info.autofillId
            ?.takeUnless { it.isVirtual }
            ?.viewId
    } else {
        null
    }

/** What a field of the [inputType] asks for. */
internal fun fieldKindOf(inputType: Int): FieldKind {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> when (variation) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            -> FieldKind.Password

            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            // Plain text, in an app or on a web page.
            InputType.TYPE_TEXT_VARIATION_NORMAL,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            -> FieldKind.Username

            else -> FieldKind.Other
        }

        InputType.TYPE_CLASS_NUMBER -> when (variation) {
            InputType.TYPE_NUMBER_VARIATION_PASSWORD -> FieldKind.Password
            // The state decides if the item has a code to offer.
            else -> FieldKind.Code
        }

        else -> FieldKind.Other
    }
}

/** The action a field with the [imeOptions] offers for its action key. */
internal fun imeActionOf(imeOptions: Int): ImeAction {
    if ((imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) {
        return ImeAction.None
    }
    return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
        EditorInfo.IME_ACTION_GO -> ImeAction.Go
        EditorInfo.IME_ACTION_SEARCH -> ImeAction.Search
        EditorInfo.IME_ACTION_SEND -> ImeAction.Send
        EditorInfo.IME_ACTION_NEXT -> ImeAction.Next
        EditorInfo.IME_ACTION_DONE -> ImeAction.Done
        EditorInfo.IME_ACTION_PREVIOUS -> ImeAction.Previous
        else -> ImeAction.None
    }
}

internal fun noPersonalizedLearningOf(imeOptions: Int): Boolean =
    (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

/** The editor action id to run for the [ImeAction], or null for [ImeAction.None]. */
internal fun ImeAction.toEditorActionId(): Int? = when (this) {
    ImeAction.None -> null
    ImeAction.Go -> EditorInfo.IME_ACTION_GO
    ImeAction.Search -> EditorInfo.IME_ACTION_SEARCH
    ImeAction.Send -> EditorInfo.IME_ACTION_SEND
    ImeAction.Next -> EditorInfo.IME_ACTION_NEXT
    ImeAction.Done -> EditorInfo.IME_ACTION_DONE
    ImeAction.Previous -> EditorInfo.IME_ACTION_PREVIOUS
}
