package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.SwitchExpressive

// In all three rows the row itself is the control: it reports the role and the
// state to a screen reader, and is the only click and focus target. The switch,
// the box or the circle only draws the state, and the press, hover and focus of
// the row. A row without a callback is dimmed and still reports its state.

/**
 * A row that turns something on or off at once, such as a setting. If
 * [onCheckedChange] is `null`, then the row cannot be changed.
 */
@Composable
fun SwitchItem(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
) {
    val interactionSource = remember { MutableInteractionSource() }
    FlatItemSimpleExpressive(
        modifier = modifier,
        elevation = elevation,
        rowModifier = Modifier
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
            },
        interactionSource = interactionSource,
        title = title,
        text = text,
        footer = footer,
        leading = leading,
        trailing = {
            SwitchExpressive(
                checked = checked,
                enabled = onCheckedChange != null,
                onCheckedChange = null,
                interactionSource = interactionSource,
            )
        },
        onClick = onCheckedChange?.let { onChange ->
            // lambda
            {
                onChange(!checked)
            }
        },
    )
}

/**
 * A row to check, such as an option of a form. If [onCheckedChange] is `null`,
 * then the row cannot be changed.
 *
 * The box is at the start, in the place of [leading]. With [boxAtEnd] it is in
 * the place of [trailing] and a checked row is highlighted, like a [RadioItem]:
 * use it to pick a few of several choices. A row with a [leading] icon has its
 * box at the end by default.
 *
 * @param indeterminate the row stands for several boxes and some of them are
 * checked. It has no effect if the row is [checked].
 */
@Composable
fun CheckboxItem(
    modifier: Modifier = Modifier,
    shapeState: Int = LocalItemShapeState.current,
    padding: PaddingValues? = null,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    boxAtEnd: Boolean = leading != null,
    checked: Boolean,
    indeterminate: Boolean = false,
    onCheckedChange: ((Boolean) -> Unit)?,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val state = if (indeterminate && !checked) {
        ToggleableState.Indeterminate
    } else {
        ToggleableState(checked)
    }
    val box: @Composable RowScope.() -> Unit = {
        TriStateCheckbox(
            modifier = Modifier
                .rowIndication(interactionSource),
            state = state,
            enabled = onCheckedChange != null,
            onClick = null,
        )
    }
    FlatItemSimpleExpressive(
        modifier = modifier,
        backgroundColor = selectedBackground(checked && boxAtEnd),
        shapeState = shapeState,
        padding = padding,
        rowModifier = Modifier
            .semantics {
                role = Role.Checkbox
                toggleableState = state
            },
        interactionSource = interactionSource,
        title = title,
        text = text,
        footer = footer,
        leading = if (boxAtEnd) leading else box,
        trailing = if (boxAtEnd) box else trailing,
        onClick = onCheckedChange?.let { onChange ->
            // lambda
            {
                onChange(!checked)
            }
        },
    )
}

/**
 * One option of a single choice. Put the options of a choice in an
 * `ItemGroup(Modifier.selectableGroup())`. If [onClick] is `null`, then the
 * option cannot be picked.
 */
@Composable
fun RadioItem(
    modifier: Modifier = Modifier,
    shapeState: Int = LocalItemShapeState.current,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    selected: Boolean,
    onClick: (() -> Unit)?,
) {
    val interactionSource = remember { MutableInteractionSource() }
    FlatItemSimpleExpressive(
        modifier = modifier,
        backgroundColor = selectedBackground(selected),
        shapeState = shapeState,
        rowModifier = Modifier
            .semantics {
                role = Role.RadioButton
                this.selected = selected
            },
        interactionSource = interactionSource,
        title = title,
        text = text,
        leading = leading,
        trailing = {
            RadioButton(
                modifier = Modifier
                    .rowIndication(interactionSource),
                selected = selected,
                enabled = onClick != null,
                onClick = null,
            )
        },
        onClick = onClick,
    )
}

/** The background of a selected or checked option. */
@Composable
private fun selectedBackground(selected: Boolean): Color =
    if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Unspecified

/**
 * Draws the press, hover and focus of the row around its box or circle. A
 * [SwitchExpressive] does it on its own, these two only if they take the clicks.
 */
private fun Modifier.rowIndication(interactionSource: InteractionSource): Modifier = indication(
    interactionSource = interactionSource,
    indication = ripple(
        bounded = false,
        radius = controlStateLayerRadius,
    ),
)

/** As large as in the Material checkbox and radio button. */
private val controlStateLayerRadius = 20.dp
