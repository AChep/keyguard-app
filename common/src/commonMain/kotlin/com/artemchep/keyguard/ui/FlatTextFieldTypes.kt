package com.artemchep.keyguard.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.VisibilityState
import com.artemchep.keyguard.feature.auth.common.VisibilityToggle
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardWebsite
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.monoFontFamily
import org.jetbrains.compose.resources.stringResource

const val PLACEHOLDER_EMAIL = "username@example.com"

@Composable
fun UrlFlatTextField(
    modifier: Modifier = Modifier,
    testTag: String? = null,
    label: String? = null,
    placeholder: String? = null,
    value: TextFieldModel,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    clearButton: Boolean = defaultClearButton(),
    leading: (@Composable RowScope.() -> Unit)? = if (defaultLeading()) {
        // composable
        {
            IconBox(
                main = Icons.Outlined.KeyguardWebsite,
            )
        }
    } else {
        null
    },
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    FlatTextField(
        modifier = modifier,
        testTag = testTag,
        label = label
            ?: stringResource(Res.string.url),
        placeholder = placeholder,
        value = value,
        shapeState = shapeState,
        expressive = expressive,
        keyboardOptions = keyboardOptions.copy(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
        ),
        keyboardActions = keyboardActions,
        singleLine = true,
        maxLines = 1,
        clearButton = clearButton,
        leading = leading,
        trailing = trailing,
        content = content,
    )
}

@Composable
fun EmailFlatTextField(
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    boxModifier: Modifier = Modifier,
    testTag: String? = null,
    label: String? = null,
    placeholder: String? = PLACEHOLDER_EMAIL,
    value: TextFieldModel,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    clearButton: Boolean = defaultClearButton(),
    leading: (@Composable RowScope.() -> Unit)? = if (defaultLeading()) {
        // composable
        {
            IconBox(
                main = Icons.Outlined.Email,
            )
        }
    } else {
        null
    },
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    FlatTextField(
        modifier = modifier,
        fieldModifier = fieldModifier,
        boxModifier = boxModifier,
        testTag = testTag,
        label = label
            ?: stringResource(Res.string.email),
        placeholder = placeholder,
        value = value,
        shapeState = shapeState,
        expressive = expressive,
        keyboardOptions = keyboardOptions.copy(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
        ),
        keyboardActions = keyboardActions,
        singleLine = true,
        maxLines = 1,
        clearButton = clearButton,
        leading = leading,
        trailing = trailing,
        content = content,
    )
}

@Composable
fun PasswordFlatTextField(
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    boxModifier: Modifier = Modifier,
    testTag: String? = null,
    label: String? = null,
    placeholder: String? = null,
    value: TextFieldModel,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    clearButton: Boolean = defaultClearButton(),
    leading: (@Composable RowScope.() -> Unit)? = if (defaultLeading()) {
        // composable
        {
            IconBox(
                main = Icons.Outlined.Password,
            )
        }
    } else {
        null
    },
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    ConcealedFlatTextField(
        modifier = modifier,
        fieldModifier = fieldModifier,
        boxModifier = boxModifier,
        testTag = testTag,
        label = label
            ?: stringResource(Res.string.password),
        placeholder = placeholder,
        value = value,
        shapeState = shapeState,
        expressive = expressive,
        keyboardOptions = keyboardOptions.copy(
            autoCorrectEnabled = false,
            keyboardType = keyboardOptions.keyboardType
                .takeIf { it != KeyboardType.Unspecified }
                ?: KeyboardType.Password,
        ),
        keyboardActions = keyboardActions,
        singleLine = true,
        maxLines = 1,
        clearButton = clearButton,
        leading = leading,
        trailing = trailing,
        content = content,
    )
}

/** A [FlatTextField] for a secret. It hides the text, and has a button to show it. */
@Composable
fun ConcealedFlatTextField(
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    boxModifier: Modifier = Modifier,
    testTag: String? = null,
    label: String? = null,
    placeholder: String? = null,
    value: TextFieldModel,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    clearButton: Boolean = defaultClearButton(),
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val visibilityState = remember {
        VisibilityState()
    }
    val passwordVisualTransformation = remember {
        PasswordVisualTransformation()
    }
    FlatTextField(
        modifier = modifier,
        fieldModifier = fieldModifier,
        boxModifier = boxModifier,
        testTag = testTag,
        label = label,
        placeholder = placeholder,
        value = value,
        textStyle = LocalTextStyle.current.copy(
            fontFamily = monoFontFamily,
        ),
        visualTransformation = if (visibilityState.isVisible) {
            VisualTransformation.None
        } else {
            passwordVisualTransformation
        },
        shapeState = shapeState,
        expressive = expressive,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        interactionSource = interactionSource,
        clearButton = clearButton,
        leading = leading,
        trailing = {
            VisibilityToggle(
                visibilityState = visibilityState,
            )
            if (trailing != null) {
                trailing()
            }
        },
        content = content,
        incognito = true,
    )
}

private fun defaultLeading(): Boolean = !CurrentPlatform.hasWatch()
