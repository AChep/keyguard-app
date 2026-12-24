package com.artemchep.keyguard.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import com.artemchep.keyguard.common.service.keyboard.KeyboardShortcutsService
import com.artemchep.keyguard.feature.navigation.keyboard.toKeyPress
import com.artemchep.keyguard.platform.LocalWindowId
import com.artemchep.keyguard.platform.input.IncognitoInput
import com.artemchep.keyguard.ui.focus.bringIntoView
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.koin.compose.koinInject

/** The input of a text field, without a surface and a label. */
@Composable
fun PlainTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    boxModifier: Modifier = Modifier,
    testTag: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    placeholder: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    incognito: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    // If color is not provided via the text style, use content color as a default
    val textColor = run {
        val color = contentColorFor(backgroundColor = MaterialTheme.colorScheme.background)
        val alpha = if (enabled) DefaultEmphasisAlpha else DisabledEmphasisAlpha
        color.copy(alpha = alpha)
    }
    val mergedTextStyle = textStyle.merge(TextStyle(color = textColor))
    val cursorBrushColor =
        if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

    IncognitoInputIf(
        enabled = incognito || keyboardOptions.isPasswordInput(),
    ) {
        BasicTextField(
            value = value,
            modifier = modifier
                .then(
                    if (testTag != null) {
                        Modifier.testTag(testTag)
                    } else {
                        Modifier
                    },
                )
                .defaultMinSize(
                    minWidth = TextFieldDefaults.MinWidth,
                )
                .bringIntoView(),
            onValueChange = onValueChange,
            enabled = enabled,
            readOnly = readOnly,
            textStyle = mergedTextStyle,
            cursorBrush = SolidColor(cursorBrushColor),
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            interactionSource = interactionSource,
            singleLine = singleLine,
            maxLines = maxLines,
            decorationBox = @Composable { innerTextField ->
                PlainTextFieldDecorationBox(
                    modifier = boxModifier,
                    value = value,
                    innerTextField = innerTextField,
                    placeholder = placeholder,
                    visualTransformation = visualTransformation,
                    interactionSource = interactionSource,
                )
            },
        )
    }
}

@Composable
fun PlainTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    boxModifier: Modifier = Modifier,
    testTag: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    placeholder: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    incognito: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    // If color is not provided via the text style, use content color as a default
    val textColor = run {
        val color = contentColorFor(backgroundColor = MaterialTheme.colorScheme.background)
        val alpha = if (enabled) DefaultEmphasisAlpha else DisabledEmphasisAlpha
        color.copy(alpha = alpha)
    }
    val mergedTextStyle = textStyle.merge(TextStyle(color = textColor))
    val cursorBrushColor =
        if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val keyboardShortcutsService =
        if (LocalInspectionMode.current) null else koinInject<KeyboardShortcutsService>()
    val windowId = LocalWindowId.current

    IncognitoInputIf(
        enabled = incognito || keyboardOptions.isPasswordInput(),
    ) {
        BasicTextField(
            value = value,
            modifier = modifier
                .then(
                    if (testTag != null) {
                        Modifier.testTag(testTag)
                    } else {
                        Modifier
                    },
                )
                // The text field consumes Copy even with nothing selected,
                // which would swallow the app's copy shortcuts.
                .onPreviewKeyEvent { event ->
                    value.selection.collapsed &&
                        event.isCopyKeyDown() &&
                        event.toKeyPress()
                            ?.let { keyboardShortcutsService?.handle(windowId, it) } == true
                }
                .defaultMinSize(
                    minWidth = TextFieldDefaults.MinWidth,
                )
                .bringIntoView(),
            onValueChange = onValueChange,
            enabled = enabled,
            readOnly = readOnly,
            textStyle = mergedTextStyle,
            cursorBrush = SolidColor(cursorBrushColor),
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            interactionSource = interactionSource,
            singleLine = singleLine,
            maxLines = maxLines,
            decorationBox = @Composable { innerTextField ->
                PlainTextFieldDecorationBox(
                    modifier = boxModifier,
                    value = value.text,
                    innerTextField = innerTextField,
                    placeholder = placeholder,
                    visualTransformation = visualTransformation,
                    interactionSource = interactionSource,
                )
            },
        )
    }
}

@Composable
private fun IncognitoInputIf(
    enabled: Boolean,
    content: @Composable () -> Unit,
) {
    if (enabled) {
        IncognitoInput(content)
    } else {
        content()
    }
}

private fun KeyEvent.isCopyKeyDown() = type == KeyEventType.KeyDown &&
    key == Key.C &&
    (isCtrlPressed || isMetaPressed)

private fun KeyboardOptions.isPasswordInput(): Boolean = keyboardType == KeyboardType.Password ||
    keyboardType == KeyboardType.NumberPassword

@Composable
private fun PlainTextFieldDecorationBox(
    modifier: Modifier,
    value: String,
    innerTextField: @Composable () -> Unit,
    placeholder: @Composable (() -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val transformedText = remember(value, visualTransformation) {
        visualTransformation.filter(AnnotatedString(value))
    }.text.text

    val isFocused = interactionSource.collectIsFocusedAsState().value
    val inputState = when {
        isFocused -> InputPhase.Focused
        transformedText.isEmpty() -> InputPhase.UnfocusedEmpty
        else -> InputPhase.UnfocusedNotEmpty
    }
    // Transitions from/to InputPhase.Focused are the most critical in the transition below.
    // UnfocusedEmpty <-> UnfocusedNotEmpty are needed when a single state is used to control
    // multiple text fields.
    val transition = updateTransition(inputState, label = "TextFieldInputState")

    val placeholderOpacity by transition.animateFloat(
        label = "PlaceholderOpacity",
        transitionSpec = {
            if (InputPhase.Focused isTransitioningTo InputPhase.UnfocusedEmpty) {
                tween(
                    durationMillis = PLACEHOLDER_ANIMATION_DELAY_OR_DURATION,
                    easing = LinearEasing,
                )
            } else if (InputPhase.UnfocusedEmpty isTransitioningTo InputPhase.Focused ||
                InputPhase.UnfocusedNotEmpty isTransitioningTo InputPhase.UnfocusedEmpty
            ) {
                tween(
                    durationMillis = PLACEHOLDER_ANIMATION_DURATION,
                    delayMillis = PLACEHOLDER_ANIMATION_DELAY_OR_DURATION,
                    easing = LinearEasing,
                )
            } else {
                spring()
            }
        },
    ) {
        val showLabel = false // we do not support displaying a label
        when (it) {
            InputPhase.Focused -> 1f
            InputPhase.UnfocusedEmpty -> if (showLabel) 0f else 1f
            InputPhase.UnfocusedNotEmpty -> 0f
        }
    }

    val decoratedPlaceholder: @Composable ((Modifier) -> Unit)? =
        if (placeholder != null && transformedText.isEmpty()) {
            @Composable { modifier ->
                Box(
                    modifier = modifier
                        .alpha(placeholderOpacity),
                ) {
                    Decoration(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            .combineAlpha(HighEmphasisAlpha),
                        typography = MaterialTheme.typography.bodyLarge,
                        content = placeholder,
                    )
                }
            }
        } else {
            null
        }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.CenterStart,
    ) {
        if (decoratedPlaceholder != null) {
            decoratedPlaceholder(
                Modifier,
            )
        }
        Box(
            propagateMinConstraints = true,
        ) {
            innerTextField()
        }
    }
}

/**
 * Set content color, typography and emphasis for [content] composable
 */
@Composable
private fun Decoration(
    contentColor: Color,
    typography: TextStyle? = null,
    content: @Composable () -> Unit,
) {
    val contentWithColor: @Composable () -> Unit = @Composable {
        CompositionLocalProvider(
            LocalContentColor provides contentColor,
            content = content,
        )
    }
    if (typography != null) ProvideTextStyle(typography, contentWithColor) else contentWithColor()
}

/**
 * An internal state used to animate a label and an indicator.
 */
private enum class InputPhase {
    // Text field is focused
    Focused,

    // Text field is not focused and input text is empty
    UnfocusedEmpty,

    // Text field is not focused but input text is not empty
    UnfocusedNotEmpty,
}

private const val PLACEHOLDER_ANIMATION_DURATION = 83
private const val PLACEHOLDER_ANIMATION_DELAY_OR_DURATION = 67
