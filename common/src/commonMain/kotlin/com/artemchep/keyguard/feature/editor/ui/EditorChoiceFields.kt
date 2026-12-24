package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemTextContent2
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FakeFlatTextField
import com.artemchep.keyguard.ui.FlatTextFieldBadge
import com.artemchep.keyguard.ui.icons.Stub
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

@Composable
context(editorScope: EditorScreenScope)
internal fun SwitchField(
    modifier: Modifier = Modifier,
    item: EditorItem.Switch,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    val onClick: () -> Unit = remember(item.state) {
        // lambda
        {
            val field = item.state.value
            field.onChange?.invoke(!field.checked)
        }
    }
    FlatItemSimpleExpressive(
        modifier = modifier,
        shapeState = shapeState,
        leading = {
            Checkbox(
                checked = state.checked,
                enabled = state.onChange != null,
                onCheckedChange = null,
            )
        },
        title = {
            Text(
                text = item.title,
            )
        },
        text = if (item.text != null) {
            // composable
            {
                Text(
                    text = item.text,
                )
            }
        } else {
            null
        },
        onClick = onClick,
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun DateMonthYearField(
    modifier: Modifier = Modifier,
    item: EditorItem.DateMonthYear,
) {
    val state by item.state.collectAsState()
    val isEmpty = state.month.text.isEmpty() &&
        state.year.text.isEmpty()
    val onClear: () -> Unit = remember {
        // lambda
        {
            state.month.onSetText?.invoke("")
            state.year.onSetText?.invoke("")
        }
    }
    FakeFlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        label = item.label,
        value = {
            Row(
                modifier = Modifier,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val month = state.month.text.ifBlank { "--" }
                val year = state.year.text.ifBlank { "----" }
                Text(
                    text = month,
                )
                Text(
                    text = "/",
                    color = LocalContentColor.current
                        .combineAlpha(DisabledEmphasisAlpha),
                )
                Text(
                    text = year,
                )
            }
        },
        onClick = state.onClick,
        onClear = onClear.takeIf { !isEmpty },
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun DateField(
    modifier: Modifier = Modifier,
    item: EditorItem.Date,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    FakeFlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        label = item.label,
        value = {
            Text(
                text = state.text,
            )
        },
        onClick = state.onClick,
        onClear = state.onClear,
        shapeState = shapeState,
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun DateTimeField(
    modifier: Modifier = Modifier,
    item: EditorItem.DateTime,
) = Column(modifier = modifier) {
    val state by item.state.collectAsState()
    Row(
        modifier = Modifier,
    ) {
        FlatItemLayoutExpressive(
            modifier = Modifier
                .weight(1.5f),
            content = {
                FlatItemTextContent2(
                    title = {
                        Text(
                            text = stringResource(Res.string.date),
                        )
                    },
                    text = {
                        val text = state.date
                        Text(text)
                    },
                )
            },
            leading = {
                Icon(
                    imageVector = Icons.Stub,
                    contentDescription = null,
                )
            },
            onClick = state.onSelectDate,
        )
        FlatItemLayoutExpressive(
            modifier = Modifier
                .weight(1f),
            content = {
                FlatItemTextContent2(
                    title = {
                        Text(
                            text = stringResource(Res.string.time),
                        )
                    },
                    text = {
                        val text = state.time
                        Text(text)
                    },
                )
            },
            onClick = state.onSelectTime,
        )
    }
    ExpandedIfNotEmpty(state.badge) { badge ->
        FlatTextFieldBadge(
            modifier = Modifier
                .padding(
                    start = 56.dp,
                    top = 0.dp,
                ),
            type = badge.type,
            text = badge.text,
        )
    }
}

@Composable
context(editorScope: EditorScreenScope)
internal fun EnumItem(
    modifier: Modifier = Modifier,
    item: EditorItem.Enum,
) {
    val state by item.state.collectAsState()
    FlatDropdownSimpleExpressive(
        modifier = modifier,
        leading = item.decoration?.leading(),
        content = {
            FlatItemTextContent2(
                title = {
                    Text(item.label)
                },
                text = {
                    Text(state.value)
                },
            )
        },
        dropdown = state.dropdown.asContextItems(),
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun SectionItem(
    modifier: Modifier = Modifier,
    item: EditorItem.Section,
) {
    Section(
        modifier = modifier,
        text = item.text,
        expressive = true,
    )
}
