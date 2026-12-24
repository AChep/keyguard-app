package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorActionIcon
import com.artemchep.keyguard.presentation.editor.EditorDecoration
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.Stub
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.collections.immutable.toImmutableList

internal fun EditorTextPurpose.keyboardOptions() = when (this) {
    EditorTextPurpose.Text -> KeyboardOptions.Default

    EditorTextPurpose.Code -> KeyboardOptions(autoCorrectEnabled = false)

    EditorTextPurpose.Digits, EditorTextPurpose.CardNumber ->
        KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Number)

    EditorTextPurpose.Email -> KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email)

    EditorTextPurpose.Phone -> KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Phone)
}

internal fun EditorTextPurpose.transformation(): VisualTransformation =
    if (this == EditorTextPurpose.CardNumber) CardNumberTransformation else VisualTransformation.None

internal fun EditorDecoration.leading(): @Composable RowScope.() -> Unit = when (this) {
    EditorDecoration.Terminal -> icon<RowScope>(Icons.Outlined.Terminal)
    EditorDecoration.Visibility -> icon<RowScope>(Icons.Outlined.Visibility)
    EditorDecoration.Deletion -> icon<RowScope>(Icons.Outlined.AutoDelete)
    EditorDecoration.Expiration -> icon<RowScope>(Icons.Outlined.AccessTime)
}

private fun EditorAction.leadingContent(): (@Composable () -> Unit)? = when {
    indicator == EditorAction.Indicator.Radio -> { -> RadioButton(selected = selected, onClick = null) }

    icon == EditorActionIcon.Visibility -> { ->
        val image = if (selected) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility
        Crossfade(targetState = image) { IconBox(main = it) }
    }

    icon == EditorActionIcon.Link -> icon(Icons.Outlined.Link)

    icon == EditorActionIcon.Apps -> icon(Icons.Outlined.Apps)

    icon == EditorActionIcon.Placeholder -> icon(Icons.Stub)

    icon == EditorActionIcon.Reprompt -> icon(Icons.Outlined.Password)

    else -> null
}

private fun EditorAction.trailingContent(): (@Composable () -> Unit)? = when {
    onToggle != null -> { -> SwitchExpressive(checked = selected, onCheckedChange = onToggle) }
    indicator == EditorAction.Indicator.Chevron -> { -> ChevronIcon() }
    indicator == EditorAction.Indicator.Checkbox -> { -> Checkbox(checked = selected, onCheckedChange = null) }
    else -> null
}

fun EditorAction.asFlatAction() = FlatItemAction(
    id = id,
    title = TextHolder.Value(title),
    text = text?.let { TextHolder.Value(it) },
    icon = when (icon) {
        EditorActionIcon.MoveUp -> Icons.Outlined.ArrowUpward
        EditorActionIcon.MoveDown -> Icons.Outlined.ArrowDownward
        EditorActionIcon.Remove -> Icons.Outlined.DeleteForever
        else -> null
    },
    leading = leadingContent(),
    trailing = trailingContent(),
    selected = selected && indicator == null && onToggle == null,
    danger = danger,
    onClick = onClick,
)

fun List<EditorAction>.asContextItems() = buildList<ContextItem> {
    for (action in this@asContextItems) {
        if (action.startsSection && isNotEmpty()) add(ContextItem.Section())
        add(action.asFlatAction())
    }
}.toImmutableList()

private object CardNumberTransformation : VisualTransformation {
    private val offsetMapping = object : OffsetMapping {
        override fun originalToTransformed(offset: Int): Int = offset + offset.minus(1).div(4)

        override fun transformedToOriginal(offset: Int): Int = when (offset) {
            in 0..4 -> offset
            else -> offset - offset.div(5)
        }
    }

    override fun filter(text: AnnotatedString): TransformedText {
        val formatted = text.text
            .chunked(4)
            .joinToString(" ")
        return TransformedText(
            text = AnnotatedString(text = formatted),
            offsetMapping,
        )
    }
}
