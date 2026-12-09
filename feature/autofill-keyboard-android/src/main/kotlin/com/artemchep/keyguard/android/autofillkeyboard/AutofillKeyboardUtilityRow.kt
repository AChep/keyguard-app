package com.artemchep.keyguard.android.autofillkeyboard

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardActions
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardState
import com.artemchep.keyguard.feature.autofillkeyboard.ImeAction
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.autofill_keyboard_action_go
import com.artemchep.keyguard.res.autofill_keyboard_action_next
import com.artemchep.keyguard.res.autofill_keyboard_action_previous
import com.artemchep.keyguard.res.autofill_keyboard_action_search
import com.artemchep.keyguard.res.autofill_keyboard_choose_keyboard
import com.artemchep.keyguard.res.autofill_keyboard_fields
import com.artemchep.keyguard.res.autofill_keyboard_switch_keyboard
import com.artemchep.keyguard.res.delete
import com.artemchep.keyguard.res.done
import com.artemchep.keyguard.res.send
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val UtilityRowHeight = 48.dp

/** The first delay of a held backspace; it shortens with every repeat. */
private const val BACKSPACE_REPEAT_INITIAL_DELAY_MS = 400L

private const val BACKSPACE_REPEAT_MIN_DELAY_MS = 50L

/** Switch keyboard and Fields, then backspace and the field's action key. */
@Composable
internal fun UtilityRow(
    state: AutofillKeyboardState,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(UtilityRowHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SwitchKey(onKey)
        val fieldsOpen = state is AutofillKeyboardState.Fields
        if (fieldsOpen || (state as? AutofillKeyboardState.Items)?.fieldsKey == true) {
            FieldsKey(
                checked = fieldsOpen,
                onKey = onKey,
            )
        }
        Spacer(
            modifier = Modifier
                .weight(1f),
        )
        if (AutofillKeyboardActions.onBackspace(state).isNotEmpty()) {
            BackspaceKey(onKey)
        }
        if (AutofillKeyboardActions.onAction(state).isNotEmpty()) {
            ActionKey(
                action = state.imeAction,
                onClick = { onKey(AutofillKeyboardKey.Action) },
            )
        }
    }
}

/** Tap: switches to the previous keyboard. Long press: lists the keyboards. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SwitchKey(
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val chooseKeyboardLabel = stringResource(Res.string.autofill_keyboard_choose_keyboard)
    IconButton(
        modifier = Modifier
            .testTag("kb:switch")
            .semantics {
                onLongClick(label = chooseKeyboardLabel) {
                    onKey(AutofillKeyboardKey.SwitchLongPress)
                    true
                }
            }
            .onHold {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onKey(AutofillKeyboardKey.SwitchLongPress)
            },
        onClick = {
            onKey(AutofillKeyboardKey.Switch)
        },
        shapes = IconButtonDefaults.shapes(),
    ) {
        Icon(
            imageVector = Icons.Outlined.Keyboard,
            contentDescription = stringResource(Res.string.autofill_keyboard_switch_keyboard),
        )
    }
}

/** Opens the Fields view of the selected item, or closes it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FieldsKey(
    checked: Boolean,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    FilledTonalToggleButton(
        modifier = Modifier
            .testTag("kb:fields"),
        checked = checked,
        onCheckedChange = { open ->
            onKey(if (open) AutofillKeyboardKey.Fields else AutofillKeyboardKey.FieldsBack)
        },
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        Icon(
            modifier = Modifier
                .size(ButtonDefaults.IconSize),
            imageVector = Icons.AutoMirrored.Outlined.List,
            contentDescription = null,
        )
        Spacer(
            modifier = Modifier
                .width(ButtonDefaults.IconSpacing),
        )
        Text(stringResource(Res.string.autofill_keyboard_fields))
    }
}

/** Deletes one character per tap, and repeats while held, faster and faster. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BackspaceKey(
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    val onDelete = {
        onKey(AutofillKeyboardKey.Backspace)
    }
    IconButton(
        modifier = Modifier
            .onHold {
                var repeat = 0
                while (true) {
                    onDelete()
                    val delayMs = BACKSPACE_REPEAT_INITIAL_DELAY_MS / (1 + repeat)
                    delay(delayMs.coerceAtLeast(BACKSPACE_REPEAT_MIN_DELAY_MS))
                    repeat += 1
                }
            },
        onClick = onDelete,
        shapes = IconButtonDefaults.shapes(),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.Backspace,
            contentDescription = stringResource(Res.string.delete),
        )
    }
}

/** Runs the field's action, such as Next or Go. Only when the user taps it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ActionKey(
    action: ImeAction,
    onClick: () -> Unit,
) {
    val (icon, label) = imeActionVisuals(action)
        ?: return
    FilledTonalButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        Icon(
            modifier = Modifier
                .size(ButtonDefaults.IconSize),
            imageVector = icon,
            contentDescription = null,
        )
        Spacer(
            modifier = Modifier
                .width(ButtonDefaults.IconSpacing),
        )
        Text(stringResource(label))
    }
}

private fun imeActionVisuals(action: ImeAction): Pair<ImageVector, StringResource>? = when (action) {
    ImeAction.None -> null
    ImeAction.Go -> Icons.AutoMirrored.Outlined.ArrowForward to Res.string.autofill_keyboard_action_go
    ImeAction.Search -> Icons.Outlined.Search to Res.string.autofill_keyboard_action_search
    ImeAction.Send -> Icons.AutoMirrored.Outlined.Send to Res.string.send
    ImeAction.Next -> Icons.AutoMirrored.Outlined.ArrowForward to Res.string.autofill_keyboard_action_next
    ImeAction.Done -> Icons.Outlined.Check to Res.string.done
    ImeAction.Previous -> Icons.AutoMirrored.Outlined.ArrowBack to Res.string.autofill_keyboard_action_previous
}

/**
 * Runs [onHold] once the key is held for the long press timeout, and
 * cancels it on release. The rest of the gesture is consumed before the
 * key sees it, so a hold never ends in a tap as well.
 */
private fun Modifier.onHold(
    onHold: suspend CoroutineScope.() -> Unit,
): Modifier = pointerInput(onHold) {
    val holdTimeoutMs = viewConfiguration.longPressTimeoutMillis
    coroutineScope {
        awaitEachGesture {
            awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            val releasedEarly = withTimeoutOrNull(holdTimeoutMs) {
                waitForUpOrCancellation(PointerEventPass.Initial)
                true
            } == true
            if (releasedEarly) {
                return@awaitEachGesture
            }

            val job = launch(block = onHold)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            } finally {
                job.cancel()
            }
        }
    }
}
