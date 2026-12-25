package com.artemchep.keyguard.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.feature.home.vault.component.surfaceShape
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.focus.FocusRequester2
import com.artemchep.keyguard.ui.focus.focusRequester2
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.util.DividerColor
import com.artemchep.keyguard.ui.util.VerticalDivider
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

@Composable
fun FlatTextField(
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    boxModifier: Modifier = Modifier,
    focusRequester: FocusRequester2? = null,
    testTag: String? = null,
    label: String? = null,
    placeholder: String? = null,
    value: TextFieldModel,
    textStyle: TextStyle = LocalTextStyle.current,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    incognito: Boolean = false,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    clearButton: Boolean = defaultClearButton(),
    showErrorBadge: Boolean = true,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val enabled = value.onChange != null
    val fieldBuffer = rememberFieldBuffer(
        text = value.text,
        textRevision = value.textRevision,
    )
    val updatedOnChange by rememberUpdatedState(value.onChange)

    fun updateFieldValue(next: TextFieldValue) {
        fieldBuffer.value = next
        updatedOnChange?.invoke(next.text)
    }

    val isError = value.error != null
    var hasFocus by remember {
        mutableStateOf(false)
    }

    val fieldFocusRequester = focusRequester ?: remember {
        FocusRequester2()
    }

    FlatTextFieldSurface(
        modifier = modifier
            .onFocusChanged { state ->
                hasFocus = state.hasFocus
            },
        isError = isError,
        isFocused = hasFocus,
        shapeState = shapeState,
        expressive = expressive,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .padding(
                        start = 16.dp,
                        end = 8.dp,
                        top = 8.dp,
                        bottom = 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val disabledAlphaTarget = if (value.onChange != null) 1f else DisabledEmphasisAlpha
                val disabledAlphaState = animateFloatAsState(disabledAlphaTarget)

                if (leading != null) {
                    Row(
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = disabledAlphaState.value
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        leading()
                    }
                    Spacer(
                        modifier = Modifier
                            .width(16.dp),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f),
                ) {
                    val focused = hasFocus || fieldBuffer.value.text.isNotEmpty()
                    TextFieldLabelLayout(
                        modifier = Modifier
                            .heightIn(min = 50.dp),
                        expanded = focused,
                    ) {
                        if (label != null) {
                            TextFieldLabel(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize()
                                    .graphicsLayer {
                                        alpha = disabledAlphaState.value
                                    },
                                text = label,
                                expanded = focused,
                                hasFocus = hasFocus,
                                hasError = isError,
                            )
                        }

                        val finalPlaceholder = placeholder ?: value.hint
                        PlainTextField(
                            modifier = fieldModifier
                                .fillMaxWidth()
                                .focusRequester2(fieldFocusRequester),
                            boxModifier = boxModifier,
                            placeholder = if (finalPlaceholder != null) {
                                // composable
                                {
                                    val ff by animateFloatAsState(
                                        targetValue = if (focused || label == null) 1f else 0f,
                                    )
                                    Text(
                                        modifier = Modifier
                                            .alpha(ff),
                                        text = finalPlaceholder,
                                        maxLines = 1,
                                    )
                                }
                            } else {
                                null
                            },
                            textStyle = textStyle,
                            visualTransformation = visualTransformation,
                            keyboardOptions = keyboardOptions,
                            keyboardActions = keyboardActions,
                            singleLine = singleLine,
                            maxLines = maxLines,
                            value = fieldBuffer.value,
                            testTag = testTag,
                            enabled = enabled,
                            isError = value.error != null,
                            interactionSource = interactionSource,
                            incognito = incognito,
                            onValueChange = ::updateFieldValue,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .padding(
                                end = 8.dp,
                            ),
                    ) {
                        ExpandedIfNotEmpty(
                            valueOrNull = if (showErrorBadge) value.error ?: value.vl else value.vl,
                        ) {
                            val error = it as? String
                            val badge = it as? TextFieldModel.Vl
                            FlatTextFieldBadgeLegacy(
                                error = error,
                                badge = badge,
                            )
                        }
                        if (content != null) {
                            content()
                        }
                    }
                }
                val keyboardHint = keyboardOptions.hasKeyboardHint()
                if (trailing != null || keyboardHint) {
                    Spacer(
                        modifier = Modifier
                            .width(8.dp),
                    )
                    Row(
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = disabledAlphaState.value
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (keyboardHint) {
                            PasswordKeyboardHint(
                                focused = hasFocus,
                            )
                        }
                        trailing?.invoke(this)
                    }
                }
                val isNotEmpty = fieldBuffer.value.text.isNotEmpty()
                ExpandedIfNotEmptyForRow(
                    valueOrNull = Unit.takeIf { isNotEmpty && hasFocus && clearButton },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(
                            modifier = Modifier
                                .width(8.dp),
                        )
                        VerticalDivider(
                            modifier = Modifier
                                .height(24.dp),
                        )
                        Spacer(
                            modifier = Modifier
                                .width(8.dp),
                        )
                        IconButton(
                            enabled = value.onChange != null,
                            onClick = {
                                updateFieldValue(TextFieldValue(""))
                                // After clearing the text field we want to focus
                                // it, so the focus doesn't get reset to start of
                                // the page.
                                fieldFocusRequester.requestFocus()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Clear,
                                contentDescription = stringResource(Res.string.text_clear_action),
                            )
                        }
                    }
                }
            }

            val optionsText = rememberUpdatedState(fieldBuffer.value.text)
            val optionsList = rememberUpdatedState(value.autocompleteOptions)
            if (optionsList.value.isEmpty()) {
                return@Column
            }

            val options by remember {
                val valueFlow = snapshotFlow { optionsText.value }
                    .debounce(80L)
                    .distinctUntilChanged()
                val optionsFlow = snapshotFlow { optionsList.value }
                combine(
                    valueFlow,
                    optionsFlow,
                ) { v, options ->
                    val filteredOptions = options
                        .asSequence()
                        .filter { it.contains(v, ignoreCase = true) }
                        .take(3)
                        .toImmutableList()
                    // If the only option is the exact match of the value,
                    // then we do not show any suggestion.
                    if (filteredOptions.size == 1) {
                        val option = filteredOptions.first()
                        if (option == v) {
                            return@combine persistentListOf()
                        }
                    }

                    filteredOptions
                }
                    .map { options ->
                        Afh(
                            options = options,
                            createdAt = Clock.System.now(),
                        )
                    }
                    .flowOn(Dispatchers.Default)
            }.collectAsState(
                initial = Afh(
                    options = persistentListOf(),
                    createdAt = Clock.System.now(),
                ),
            )
            ExpandedIfNotEmpty(
                Unit.takeIf { hasFocus && options.options.isNotEmpty() },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(
                            bottom = 8.dp,
                            start = 8.dp,
                            end = 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(
                        modifier = Modifier
                            .width(8.dp),
                    )
                    Icon(
                        modifier = Modifier
                            .size(18.dp),
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                    )
                    Spacer(
                        modifier = Modifier
                            .width(8.dp),
                    )
                    options.options.forEachIndexed { index, text ->
                        if (index > 0) {
                            Spacer(
                                modifier = Modifier
                                    .width(8.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(MaterialTheme.shapes.small)
                                .border(Dp.Hairline, DividerColor, MaterialTheme.shapes.small)
                                .clickable {
                                    updateFieldValue(
                                        TextFieldValue(
                                            text = text,
                                            selection = TextRange(text.length),
                                        ),
                                    )
                                }
                                .padding(
                                    horizontal = 8.dp,
                                    vertical = 4.dp,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Looks like a [FlatTextField], but runs [onClick] instead of taking input. It
 * shows the [value] if [onClear] is set.
 */
@Composable
fun FakeFlatTextField(
    modifier: Modifier = Modifier,
    label: String? = null,
    error: String? = null,
    value: @Composable () -> Unit,
    onClick: (() -> Unit)?,
    onClear: (() -> Unit)?,
    textStyle: TextStyle = LocalTextStyle.current,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val isError = error != null
    var hasFocus by remember {
        mutableStateOf(false)
    }

    val updatedOnClick by rememberUpdatedState(onClick)
    FlatTextFieldSurface(
        modifier = modifier
            .onFocusChanged { state ->
                hasFocus = state.hasFocus
            },
        isError = isError,
        isFocused = hasFocus,
        shapeState = shapeState,
        expressive = expressive,
    ) {
        Column(
            modifier = Modifier
                .clickable(
                    indication = LocalIndication.current,
                    enabled = onClick != null,
                    interactionSource = remember {
                        MutableInteractionSource()
                    },
                    role = Role.Button,
                ) {
                    updatedOnClick?.invoke()
                },
        ) {
            Row(
                modifier = Modifier
                    .padding(
                        start = 16.dp,
                        end = 8.dp,
                        top = 8.dp,
                        bottom = 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val disabledAlphaTarget = if (onClick != null) 1f else DisabledEmphasisAlpha
                val disabledAlphaState = animateFloatAsState(disabledAlphaTarget)

                if (leading != null) {
                    Row(
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = disabledAlphaState.value
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        leading()
                    }
                    Spacer(
                        modifier = Modifier
                            .width(16.dp),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f),
                ) {
                    val expanded = onClear != null
                    TextFieldLabelLayout(
                        modifier = Modifier
                            .heightIn(min = 50.dp),
                        expanded = onClear != null,
                    ) {
                        if (label != null) {
                            TextFieldLabel(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize()
                                    .graphicsLayer {
                                        alpha = disabledAlphaState.value
                                    },
                                text = label,
                                expanded = expanded,
                                hasFocus = hasFocus,
                                hasError = isError,
                            )
                        }

                        Box {
                            androidx.compose.animation.AnimatedVisibility(
                                modifier = Modifier
                                    .fillMaxWidth(),
                                enter = fadeIn(),
                                exit = fadeOut(),
                                visible = expanded,
                            ) {
                                // If color is not provided via the text style, use content color as a default
                                val textColor = run {
                                    val color =
                                        contentColorFor(backgroundColor = MaterialTheme.colorScheme.background)
                                    val alpha =
                                        if (onClick != null) DefaultEmphasisAlpha else DisabledEmphasisAlpha
                                    color.copy(alpha = alpha)
                                }
                                val mergedTextStyle = textStyle.merge(TextStyle(color = textColor))
                                ProvideTextStyle(mergedTextStyle) {
                                    value()
                                }
                            }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .padding(
                                end = 8.dp,
                            ),
                    ) {
                        ExpandedIfNotEmpty(
                            valueOrNull = error,
                        ) { text ->
                            FlatTextFieldBadgeLegacy(
                                error = text,
                                badge = null,
                            )
                        }
                        if (content != null) {
                            content()
                        }
                    }
                }
                if (trailing != null) {
                    Spacer(
                        modifier = Modifier
                            .width(8.dp),
                    )
                    Row(
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = disabledAlphaState.value
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        trailing()
                    }
                }
                ExpandedIfNotEmptyForRow(
                    valueOrNull = onClear,
                ) { lambda ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(
                            modifier = Modifier
                                .width(8.dp),
                        )
                        VerticalDivider(
                            modifier = Modifier
                                .height(24.dp),
                        )
                        Spacer(
                            modifier = Modifier
                                .width(8.dp),
                        )
                        IconButton(
                            onClick = lambda,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Clear,
                                contentDescription = stringResource(Res.string.text_clear_action),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Owns the local edit buffer of a text field. Typing binds synchronously
 * to the returned state; the buffer adopts [text] only when
 * [textRevision] changes (a programmatic write — clear, prefill,
 * generated value), placing the caret at the end. Echoes of the user's
 * own keystrokes keep the revision and never touch the buffer.
 */
@Composable
fun rememberFieldBuffer(
    text: String,
    textRevision: Int,
): MutableState<TextFieldValue> {
    val buffer = remember {
        mutableStateOf(
            TextFieldValue(
                text = text,
                selection = TextRange(text.length),
            ),
        )
    }
    LaunchedEffect(textRevision) {
        // No-op on the initial run (the buffer seeds from the model);
        // adopts on every revision bump afterwards.
        if (text != buffer.value.text) {
            buffer.value = TextFieldValue(
                text = text,
                selection = TextRange(text.length),
            )
        }
    }
    return buffer
}

private data class Afh(
    val options: ImmutableList<String>,
    val createdAt: Instant,
)

@Composable
private fun TextFieldLabel(
    modifier: Modifier = Modifier,
    text: String,
    expanded: Boolean,
    hasFocus: Boolean,
    hasError: Boolean,
) {
    val expandedTextSize = MaterialTheme.typography.bodySmall.fontSize.value
    val normalTextSize = LocalTextStyle.current.fontSize.value
    val textSize by animateFloatAsState(
        targetValue = if (expanded) expandedTextSize else normalTextSize,
    )

    val expandedTextColor = when {
        hasError -> MaterialTheme.colorScheme.error
        hasFocus -> MaterialTheme.colorScheme.primary
        else -> LocalContentColor.current
    }
    val normalTextColor = LocalContentColor.current
        .combineAlpha(HighEmphasisAlpha)
    val textColor by animateColorAsState(
        targetValue = if (expanded) expandedTextColor else normalTextColor,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )

    Text(
        modifier = modifier,
        text = text,
        fontSize = textSize.sp,
        maxLines = 1,
        color = textColor,
    )
}

@Composable
private fun TextFieldLabelLayout(
    modifier: Modifier = Modifier,
    expanded: Boolean,
    content: @Composable () -> Unit,
) {
    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
    )
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Layout(
            content = content,
        ) { measurables, constraints ->
            val itemConstraints = constraints.copy(
                minHeight = 0,
            )
            val placeables = measurables
                .map { measurable ->
                    measurable.measure(itemConstraints)
                }

            val width = constraints.maxWidth
            val height = kotlin.run {
                val maxHeight = placeables
                    .maxOf { it.height }
                if (placeables.size == 2) {
                    val (label, field) = placeables
                    val height = (label.height * progress).roundToInt() + field.height
                    max(height, maxHeight)
                } else {
                    maxHeight
                }
            }
            layout(width, height) {
                if (placeables.size == 2) {
                    val (label, field) = placeables
                    label.placeRelative(0, 0)
                    field.placeRelative(0, (label.height * progress).roundToInt())
                } else {
                    placeables.first()
                        .placeRelative(0, 0)
                }
            }
        }
    }
}

@Composable
internal fun FlatTextFieldSurface(
    modifier: Modifier = Modifier,
    isError: Boolean,
    isFocused: Boolean,
    shapeState: Int = LocalItemShapeState.current,
    expressive: Boolean = LocalExpressive.current,
    content: @Composable () -> Unit,
) {
    val borderColorTargetBaseColor = when {
        isError -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }
    val borderColorTarget = when {
        isError || isFocused -> borderColorTargetBaseColor

        else ->
            LocalContentColor.current
                .combineAlpha(0.1f)
                .compositeOver(MaterialTheme.colorScheme.surfaceVariant)
    }
    val borderColor by animateColorAsState(
        targetValue = borderColorTarget,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    val shape = surfaceShape(
        shapeState = shapeState,
        expressive = expressive,
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, shape),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        CompositionLocalProvider(
            LocalItemShapeState provides ShapeState.ALL,
            content = content,
        )
    }
}

internal fun defaultClearButton(): Boolean = !CurrentPlatform.hasWatch()

// Caps Lock and the keyboard language do not change PIN digits.
private fun KeyboardOptions.hasKeyboardHint(): Boolean = keyboardType == KeyboardType.Password &&
    !CurrentPlatform.hasWatch()
