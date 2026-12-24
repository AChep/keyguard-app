package com.artemchep.keyguard.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.util.HorizontalDivider

val BiFlatValueHeightMin = 32.dp

/** Two inputs on one surface: a small [label] above the [value], such as a custom field of an item. */
@Composable
fun BiFlatTextField(
    modifier: Modifier = Modifier,
    label: TextFieldModel,
    value: TextFieldModel,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    valueVisualTransformation: VisualTransformation = VisualTransformation.None,
    valueIncognito: Boolean = false,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val labelInteractionSource = remember { MutableInteractionSource() }
    val valueInteractionSource = remember { MutableInteractionSource() }

    val labelBuffer = rememberFieldBuffer(
        text = label.text,
        textRevision = label.textRevision,
    )
    val valueBuffer = rememberFieldBuffer(
        text = value.text,
        textRevision = value.textRevision,
    )

    val isError = kotlin.run {
        val error = value.error != null || label.error != null
        rememberUpdatedState(error)
    }
    val hasFocusState = remember {
        mutableStateOf(false)
    }

    val isEmpty = remember(
        valueBuffer,
        labelBuffer,
    ) {
        derivedStateOf {
            valueBuffer.value.text.isBlank() || labelBuffer.value.text.isBlank()
        }
    }

    BiFlatContainer(
        modifier = modifier
            .onFocusChanged { state ->
                hasFocusState.value = state.hasFocus
            },
        isError = isError,
        isFocused = hasFocusState,
        isEmpty = isEmpty,
        shapeState = shapeState,
        expressive = expressive,
        label = {
            BiFlatTextFieldLabel(
                label = label,
                buffer = labelBuffer,
                interactionSource = labelInteractionSource,
            )
        },
        content = {
            BiFlatTextFieldValue(
                value = value,
                buffer = valueBuffer,
                interactionSource = valueInteractionSource,
                visualTransformation = valueVisualTransformation,
                incognito = valueIncognito,
            )
        },
        leading = leading,
        trailing = trailing,
    )
}

@Composable
fun ColumnScope.BiFlatTextFieldLabel(
    label: TextFieldModel,
    buffer: MutableState<TextFieldValue> = rememberFieldBuffer(
        text = label.text,
        textRevision = label.textRevision,
    ),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val updatedOnChange by rememberUpdatedState(label.onChange)
    ProvideTextStyle(value = MaterialTheme.typography.bodySmall) {
        PlainTextField(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp)
                .alpha(HighEmphasisAlpha),
            placeholder = label.hint?.let { hintText ->
                // composable
                {
                    Text(
                        text = hintText,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
            },
            value = buffer.value,
            enabled = label.onChange != null,
            isError = label.error != null,
            interactionSource = interactionSource,
            onValueChange = { next ->
                buffer.value = next
                updatedOnChange?.invoke(next.text)
            },
        )
    }
    ExpandedIfNotEmpty(
        valueOrNull = label.error,
    ) { error ->
        FlatTextFieldBadgeLegacy(
            error = error,
        )
    }
}

@Composable
fun ColumnScope.BiFlatTextFieldValue(
    value: TextFieldModel,
    buffer: MutableState<TextFieldValue> = rememberFieldBuffer(
        text = value.text,
        textRevision = value.textRevision,
    ),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    visualTransformation: VisualTransformation = VisualTransformation.None,
    incognito: Boolean = false,
) {
    val updatedOnChange by rememberUpdatedState(value.onChange)
    PlainTextField(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = BiFlatValueHeightMin),
        placeholder = value.hint?.let { hintText ->
            // composable
            {
                Text(
                    text = hintText,
                    maxLines = 1,
                )
            }
        },
        visualTransformation = visualTransformation,
        value = buffer.value,
        enabled = value.onChange != null,
        isError = value.error != null,
        interactionSource = interactionSource,
        incognito = incognito,
        onValueChange = { next ->
            buffer.value = next
            updatedOnChange?.invoke(next.text)
        },
    )
    ExpandedIfNotEmpty(
        valueOrNull = value.error,
    ) { error ->
        FlatTextFieldBadgeLegacy(
            error = error,
        )
    }
}

@Composable
fun BiFlatContainer(
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    isError: State<Boolean>,
    isFocused: State<Boolean>,
    isEmpty: State<Boolean>,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    label: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    FlatTextFieldSurface(
        modifier = modifier,
        isError = isError.value,
        isFocused = isFocused.value,
        shapeState = shapeState,
        expressive = expressive,
    ) {
        Row(
            modifier = contentModifier
                .padding(
                    // A leading icon button brings its own padding.
                    start = if (leading != null) 4.dp else 16.dp,
                    end = 8.dp,
                    top = 8.dp,
                    bottom = 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(
                    modifier = Modifier
                        .width(4.dp),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                label()

                // Divider that pops up if we need to highlight that there are
                // two fields a user can edit.
                Box {
                    val showDivider by remember(
                        isError,
                        isFocused,
                        isEmpty,
                    ) {
                        derivedStateOf {
                            isError.value || isFocused.value || isEmpty.value
                        }
                    }

                    val padding by kotlin.run {
                        val target = if (showDivider) 8.dp else 0.dp
                        animateDpAsState(targetValue = target)
                    }
                    val alpha by kotlin.run {
                        val target = if (showDivider) 1f else 0f
                        animateFloatAsState(targetValue = target)
                    }
                    HorizontalDivider(
                        modifier = Modifier
                            .padding(vertical = padding)
                            .alpha(alpha = alpha),
                    )
                }

                content()
            }
            if (trailing != null) {
                Spacer(
                    modifier = Modifier
                        .width(8.dp),
                )
                trailing()
            }
        }
    }
}
