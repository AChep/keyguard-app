package com.artemchep.keyguard.ui.wizard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.ui.PasswordFlatTextField
import com.artemchep.keyguard.ui.defaultClearButton
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.verticalPaddingHalf

@Composable
internal fun WizardPasswordFields(
    password: TextFieldModel,
    passwordLabel: String,
    confirmation: TextFieldModel?,
    confirmationLabel: String,
    onContinue: (() -> Unit)?,
    clearButton: Boolean = defaultClearButton(),
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    val confirmationFocus = remember { FocusRequester() }
    val currentOnContinue by rememberUpdatedState(onContinue)
    val fieldPadding = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding)
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.verticalPaddingHalf)) {
        PasswordFlatTextField(
            modifier = fieldPadding,
            fieldModifier = Modifier.semantics {
                contentDescription = passwordLabel
                password.error?.let { error(it) }
            },
            value = password,
            label = passwordLabel,
            shapeState = if (confirmation == null) ShapeState.ALL else ShapeState.START,
            clearButton = clearButton,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = {
                    // Skip the visibility and generator buttons when a confirmation field is present.
                    if (confirmation == null || !confirmationFocus.requestFocus()) {
                        focusManager.moveFocus(FocusDirection.Next)
                    }
                },
            ),
            trailing = trailing,
        )
        if (confirmation != null) {
            PasswordFlatTextField(
                modifier = fieldPadding,
                fieldModifier = Modifier
                    .focusRequester(confirmationFocus)
                    .semantics {
                        contentDescription = confirmationLabel
                        confirmation.error?.let { error(it) }
                    },
                value = confirmation,
                label = confirmationLabel,
                shapeState = ShapeState.END,
                clearButton = clearButton,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        focusManager.clearFocus()
                        currentOnContinue?.invoke()
                    },
                ),
            )
        }
    }
}
