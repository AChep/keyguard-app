package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.feature.auth.common.VisibilityState
import com.artemchep.keyguard.feature.auth.common.VisibilityToggle
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AutofillButton
import com.artemchep.keyguard.ui.BiFlatContainer
import com.artemchep.keyguard.ui.BiFlatTextField
import com.artemchep.keyguard.ui.BiFlatTextFieldLabel
import com.artemchep.keyguard.ui.BiFlatValueHeightMin
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.ExpandedIfNotEmptyForRow
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.rememberFieldBuffer
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.stringResource
import com.artemchep.keyguard.ui.tags.TagsField as TagsInput

@Composable
context(editorScope: EditorScreenScope)
internal fun EditorTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Text,
    shapeState: Int,
) = Column(modifier = modifier) {
    val state by item.state.collectAsState()
    val field = state.value
    FlatTextField(
        modifier = Modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        leading = item.decoration?.leading(),
        shapeState = shapeState,
        label = state.label,
        value = field,
        singleLine = state.singleLine,
        keyboardOptions = state.purpose.keyboardOptions(),
        visualTransformation = state.purpose.transformation(),
    )
    if (item.note != null) {
        Text(
            modifier = Modifier
                .padding(horizontal = Dimens.textHorizontalPadding)
                .padding(
                    top = Dimens.topPaddingCaption,
                    bottom = Dimens.topPaddingCaption,
                ),
            style = MaterialTheme.typography.bodyMedium,
            text = item.note,
            color = LocalContentColor.current
                .combineAlpha(alpha = MediumEmphasisAlpha),
        )
    }
}

@Composable
context(editorScope: EditorScreenScope)
internal fun TagsField(
    modifier: Modifier = Modifier,
    item: EditorItem.Tags,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    TagsInput(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        value = state,
        shapeState = shapeState,
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun CustomFieldContent(
    modifier: Modifier = Modifier,
    item: EditorItem.CustomField,
    shapeState: Int,
) = Column(modifier = modifier) {
    val state by item.state.collectAsState()
    val actions = remember(
        state.options,
        item.options,
    ) {
        buildContextItems(
            state.options.asContextItems(),
            item.options.asContextItems(),
        ) {
            // Do nothing.
        }
    }
    when (val s = state) {
        is EditorItem.CustomField.State.Text -> {
            CustomTextField(
                state = s,
                actions = actions,
                shapeState = shapeState,
            )
        }

        is EditorItem.CustomField.State.Switch -> {
            CustomBooleanField(
                state = s,
                actions = actions,
                shapeState = shapeState,
            )
        }

        is EditorItem.CustomField.State.LinkedId -> {
            CustomLinkedField(
                state = s,
                actions = actions,
                shapeState = shapeState,
            )
        }
    }
}

@Composable
context(editorScope: EditorScreenScope)
private fun CustomTextField(
    modifier: Modifier = Modifier,
    state: EditorItem.CustomField.State.Text,
    actions: ImmutableList<ContextItem>,
    shapeState: Int,
) {
    val visibilityState = remember(state.hidden) {
        VisibilityState(
            isVisible = !state.hidden,
        )
    }
    BiFlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        label = state.label,
        shapeState = shapeState,
        value = state.text,
        valueVisualTransformation = if (visibilityState.isVisible || !state.hidden) {
            VisualTransformation.None
        } else {
            PasswordVisualTransformation()
        },
        valueIncognito = state.hidden,
        trailing = {
            ExpandedIfNotEmptyForRow(
                valueOrNull = Unit.takeIf { state.hidden },
            ) {
                VisibilityToggle(
                    visibilityState = visibilityState,
                )
            }
            AutofillButton(
                key = "field",
                username = true,
                password = true,
                provideUris = {
                    editorScope
                        .obtainUriContext()
                },
                onValueChange = state.text.onSetText,
            )
            OptionsButton(
                actions = actions,
            )
        },
    )
}

@Composable
context(editorScope: EditorScreenScope)
private fun CustomBooleanField(
    modifier: Modifier = Modifier,
    state: EditorItem.CustomField.State.Switch,
    actions: ImmutableList<ContextItem>,
    shapeState: Int,
) {
    FlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        shapeState = shapeState,
        value = state.label,
        trailing = {
            Checkbox(
                checked = state.checked,
                onCheckedChange = state.onCheckedChange,
            )
            OptionsButton(
                actions = actions,
            )
        },
    )
}

@Composable
context(editorScope: EditorScreenScope)
private fun CustomLinkedField(
    modifier: Modifier = Modifier,
    state: EditorItem.CustomField.State.LinkedId,
    actions: ImmutableList<ContextItem>,
    shapeState: Int,
) {
    val label = state.label
    val labelBuffer = rememberFieldBuffer(
        text = label.text,
        textRevision = label.textRevision,
    )

    val labelInteractionSource = remember { MutableInteractionSource() }
    val valueInteractionSource = remember { MutableInteractionSource() }

    val isError = kotlin.run {
        val error = label.error != null
        rememberUpdatedState(error)
    }

    val hasFocusState = remember {
        mutableStateOf(false)
    }

    val isEmpty = remember(
        labelBuffer,
    ) {
        derivedStateOf {
            labelBuffer.value.text.isBlank()
        }
    }

    val dropdownShownState = remember { mutableStateOf(false) }
    if (state.actions.isEmpty()) {
        dropdownShownState.value = false
    }

    // Inject the dropdown popup to the bottom of the
    // content.
    val onDismissRequest = remember(dropdownShownState) {
        // lambda
        {
            dropdownShownState.value = false
        }
    }

    BiFlatContainer(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding)
            .onFocusChanged { state ->
                hasFocusState.value = state.hasFocus
            },
        contentModifier = Modifier
            .clickable(
                indication = LocalIndication.current,
                interactionSource = valueInteractionSource,
                role = Role.Button,
            ) {
                dropdownShownState.value = true
            },
        shapeState = shapeState,
        isError = isError,
        isFocused = hasFocusState,
        isEmpty = isEmpty,
        label = {
            BiFlatTextFieldLabel(
                label = label,
                buffer = labelBuffer,
                interactionSource = labelInteractionSource,
            )
        },
        content = {
            Row {
                val textColor =
                    if (state.value != null) {
                        LocalContentColor.current
                    } else {
                        LocalContentColor.current
                            .combineAlpha(MediumEmphasisAlpha)
                    }
                Text(
                    modifier = Modifier
                        .heightIn(min = BiFlatValueHeightMin)
                        .weight(1f, fill = false),
                    text = (state.value?.titleH() ?: Res.string.select_linked_type)
                        .let { stringResource(it) },
                    color = textColor,
                )
                Spacer(
                    modifier = Modifier
                        .width(4.dp),
                )
                Icon(
                    modifier = Modifier
                        .alpha(MediumEmphasisAlpha),
                    imageVector = Icons.Outlined.ArrowDropDown,
                    contentDescription = null,
                )
            }

            KeyguardDropdownMenu(
                expanded = dropdownShownState.value,
                onDismissRequest = onDismissRequest,
            ) {
                state.actions.forEachIndexed { index, action ->
                    DropdownMenuItemFlat(
                        action = action.asFlatAction(),
                    )
                }
            }
        },
        trailing = {
            OptionsButton(
                actions = actions,
            )
        },
    )
}
