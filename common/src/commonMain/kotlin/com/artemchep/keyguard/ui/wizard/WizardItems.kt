package com.artemchep.keyguard.ui.wizard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.feature.home.vault.component.RadioItem
import com.artemchep.keyguard.ui.theme.onWarningContainer

/**
 * One option of a single choice. Put the options of
 * a choice in an `ItemGroup(Modifier.selectableGroup())`.
 * A step that opens focuses its selected option.
 */
@Composable
fun WizardChoice(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    shapeState: Int = LocalItemShapeState.current,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    if (selected) {
        WizardSelectedChoiceEffect(focusRequester)
    }
    RadioItem(
        modifier = Modifier
            .focusRequester(focusRequester),
        shapeState = shapeState,
        leading = { Icon(icon, contentDescription = null) },
        title = {
            Text(title, style = MaterialTheme.typography.titleMedium)
        },
        selected = selected,
        onClick = onClick.takeIf { enabled },
    )
}

/** Tells the step that the choice of the [focusRequester] is selected. */
@Composable
private fun WizardSelectedChoiceEffect(focusRequester: FocusRequester) {
    val stepFocus = LocalWizardStepFocus.current
    DisposableEffect(stepFocus, focusRequester) {
        stepFocus?.selectedChoice = focusRequester
        onDispose {
            if (stepFocus != null && stepFocus.selectedChoice === focusRequester) {
                stepFocus.selectedChoice = null
            }
        }
    }
}

/** Keep each label with its value in the review, including in the accessibility tree. */
@Composable
fun WizardSummaryRow(
    icon: ImageVector,
    title: String,
    value: String?,
    warning: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    FlatItemLayoutExpressive(
        rowModifier = Modifier.semantics(mergeDescendants = true) {},
        enabled = true,
        leadingSpacing = 12.dp,
        leading = {
            val labelHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
            Box(
                modifier = Modifier.align(Alignment.Top).width(28.dp).heightIn(min = labelHeight),
                contentAlignment = Alignment.Center,
            ) {
                if (warning) {
                    WizardWarningIcon()
                } else {
                    Icon(icon, contentDescription = null, tint = colors.onSurfaceVariant)
                }
            }
        },
        content = {
            WizardSummaryText(title, value.orEmpty(), warning)
        },
    )
}

/** Wrap within equal columns, unless enlarged text leaves too little room for a word. */
@Composable
private fun WizardSummaryText(title: String, value: String, warning: Boolean) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = wizardStartAlignment(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content),
                textAlign = wizardStartAlignment(),
                color = if (warning) MaterialTheme.colorScheme.onWarningContainer else LocalContentColor.current,
            )
        },
    ) { (label, content), constraints ->
        val width = constraints.maxWidth
        val columnWidth = (width - 16.dp.roundToPx()) / 2
        val stacked = columnWidth < 96.dp.roundToPx() * fontScale
        val cellWidth = if (stacked) width else columnWidth
        val cell = constraints.copy(minWidth = cellWidth, maxWidth = cellWidth)
        val a = label.measure(cell)
        val b = content.measure(cell)
        if (stacked) {
            val gap = 2.dp.roundToPx()
            layout(width, a.height + b.height + gap) {
                a.placeRelative(0, 0)
                b.placeRelative(0, a.height + gap)
            }
        } else {
            val baseline = maxOf(a[FirstBaseline], b[FirstBaseline])
            val topA = baseline - a[FirstBaseline]
            val topB = baseline - b[FirstBaseline]
            layout(width, maxOf(topA + a.height, topB + b.height)) {
                a.placeRelative(0, topA)
                b.placeRelative(width - b.width, topB)
            }
        }
    }
}
