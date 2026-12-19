package com.artemchep.keyguard.android.autofillkeyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.artemchep.keyguard.feature.autofillkeyboard.FieldKind
import com.artemchep.keyguard.feature.autofillkeyboard.ImeAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditorInfoKindTest {
    @Test
    fun passwordVariationsArePasswords() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        ).forEach { inputType ->
            assertEquals(FieldKind.Password, fieldKindOf(inputType), "0x${inputType.toString(16)}")
        }
    }

    @Test
    fun emailAndPlainTextAreUsernames() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
        ).forEach { inputType ->
            assertEquals(FieldKind.Username, fieldKindOf(inputType), "0x${inputType.toString(16)}")
        }
    }

    @Test
    fun flagsDoNotChangeTheKind() {
        val inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertEquals(FieldKind.Password, fieldKindOf(inputType))
    }

    @Test
    fun numbersThatAreNotPasswordsAreCodes() {
        listOf(
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED,
        ).forEach { inputType ->
            assertEquals(FieldKind.Code, fieldKindOf(inputType), "0x${inputType.toString(16)}")
        }
    }

    @Test
    fun otherClassesAndTextVariationsAreOther() {
        listOf(
            InputType.TYPE_NULL,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER,
        ).forEach { inputType ->
            assertEquals(FieldKind.Other, fieldKindOf(inputType), "0x${inputType.toString(16)}")
        }
    }

    @Test
    fun actionsMapFromTheActionMask() {
        mapOf(
            EditorInfo.IME_ACTION_UNSPECIFIED to ImeAction.None,
            EditorInfo.IME_ACTION_NONE to ImeAction.None,
            EditorInfo.IME_ACTION_GO to ImeAction.Go,
            EditorInfo.IME_ACTION_SEARCH to ImeAction.Search,
            EditorInfo.IME_ACTION_SEND to ImeAction.Send,
            EditorInfo.IME_ACTION_NEXT to ImeAction.Next,
            EditorInfo.IME_ACTION_DONE to ImeAction.Done,
            EditorInfo.IME_ACTION_PREVIOUS to ImeAction.Previous,
        ).forEach { (imeOptions, action) ->
            assertEquals(action, imeActionOf(imeOptions), "imeOptions=$imeOptions")
            // Flags outside of the mask don't change the action.
            assertEquals(action, imeActionOf(imeOptions or EditorInfo.IME_FLAG_NO_FULLSCREEN))
        }
    }

    @Test
    fun noEnterActionHidesTheAction() {
        val imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        assertEquals(ImeAction.None, imeActionOf(imeOptions))
    }

    @Test
    fun noPersonalizedLearningComesFromItsFlag() {
        assertTrue(
            noPersonalizedLearningOf(
                EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            ),
        )
        assertFalse(noPersonalizedLearningOf(EditorInfo.IME_ACTION_GO))
    }

    @Test
    fun actionsRoundTripToEditorActionIds() {
        ImeAction.entries
            .filter { it != ImeAction.None }
            .forEach { action ->
                val id = action.toEditorActionId()
                assertEquals(action, id?.let(::imeActionOf), "action=$action")
            }
        assertNull(ImeAction.None.toEditorActionId())
    }
}
