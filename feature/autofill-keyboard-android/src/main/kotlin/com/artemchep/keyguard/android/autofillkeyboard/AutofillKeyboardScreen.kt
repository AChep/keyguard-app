package com.artemchep.keyguard.android.autofillkeyboard

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardState
import com.artemchep.keyguard.feature.autofillkeyboard.FieldRef
import com.artemchep.keyguard.feature.autofillkeyboard.ItemRef
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.autofill_keyboard_blocked
import com.artemchep.keyguard.res.autofill_keyboard_site_unknown
import com.artemchep.keyguard.res.autofill_keyboard_site_unknown_autofill_off
import com.artemchep.keyguard.res.autofill_keyboard_switch_action
import com.artemchep.keyguard.res.autofill_keyboard_switch_away
import com.artemchep.keyguard.res.autofill_no_matching_logins
import com.artemchep.keyguard.res.autofill_open_keyguard
import com.artemchep.keyguard.res.autofill_unlock_keyguard
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.ShapedIcon
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val PanelPadding = 8.dp

/**
 * Fixed, so that the panel keeps one height in every state and the
 * app above it never resizes: 248 dp with the padding, header and
 * utility row, plus the navigation bar.
 */
private val BodyHeight = 144.dp

private val LockedIconSize = 48.dp

/** The fill panel: a context header, the body of the state, and the utility row. */
@Composable
internal fun AutofillKeyboardScreen(
    state: AutofillKeyboardState,
    visuals: Map<ItemRef, AutofillKeyboardItemVisuals>,
    fieldPreviews: Map<FieldRef, String>,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    val onKeyTap = rememberKeyTap(onKey)
    Column(
        modifier = Modifier
            .testTag(state.testTag)
            .fillMaxWidth()
            .windowInsetsPadding(
                // With gesture navigation, the system draws its own keyboard
                // row (hide and switch keyboard) at the bottom of the panel:
                // the navigation bar inset covers only the gesture handle,
                // the tappable element inset covers the whole row.
                WindowInsets.navigationBars
                    .union(WindowInsets.tappableElement)
                    .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            )
            .padding(PanelPadding),
    ) {
        ContextHeader(
            state = state,
            onKey = onKeyTap,
        )
        Body(
            state = state,
            visuals = visuals,
            fieldPreviews = fieldPreviews,
            onKey = onKeyTap,
        )
        UtilityRow(
            state = state,
            onKey = onKeyTap,
        )
    }
}

/** Tells tests which state the panel shows, see the autofill-sites harness. */
private val AutofillKeyboardState.testTag: String
    get() = "kb:state:" + when (this) {
        is AutofillKeyboardState.Items -> "items"
        is AutofillKeyboardState.Fields -> "fields"
        is AutofillKeyboardState.SiteUnknown -> "site-unknown"
        is AutofillKeyboardState.Empty -> "empty"
        is AutofillKeyboardState.Locked -> "locked"
        is AutofillKeyboardState.Blocked -> "blocked"
        is AutofillKeyboardState.Loading -> "loading"
        is AutofillKeyboardState.SwitchAway -> "switch-away"
    }

/**
 * The [onKey] of the panel's keys, after the haptic feedback of a key
 * tap. A long press of the switch key gives its own feedback.
 */
@Composable
private fun rememberKeyTap(
    onKey: (AutofillKeyboardKey) -> Unit,
): (AutofillKeyboardKey) -> Unit {
    val haptic = LocalHapticFeedback.current
    val updatedOnKey by rememberUpdatedState(onKey)
    return remember(haptic) {
        { key ->
            if (key != AutofillKeyboardKey.SwitchLongPress) {
                haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
            }
            updatedOnKey(key)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Body(
    state: AutofillKeyboardState,
    visuals: Map<ItemRef, AutofillKeyboardItemVisuals>,
    fieldPreviews: Map<FieldRef, String>,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    val motionScheme = MaterialTheme.motionScheme
    AnimatedContent(
        modifier = Modifier
            .fillMaxWidth()
            .height(BodyHeight),
        // The previews go with their state, so that the Fields view
        // keeps them while it fades out.
        targetState = state to fieldPreviews,
        contentKey = { (s, _) -> s::class },
        contentAlignment = Alignment.Center,
        transitionSpec = {
            fadeIn(motionScheme.defaultEffectsSpec()) togetherWith
                fadeOut(motionScheme.fastEffectsSpec())
        },
        label = "autofill_keyboard_body",
    ) { (s, previews) ->
        BodyContent(
            state = s,
            visuals = visuals,
            fieldPreviews = previews,
            onKey = onKey,
        )
    }
}

/** The content of the [state], below the header and above the utility row. */
@Composable
private fun BodyContent(
    state: AutofillKeyboardState,
    visuals: Map<ItemRef, AutofillKeyboardItemVisuals>,
    fieldPreviews: Map<FieldRef, String>,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    when (state) {
        is AutofillKeyboardState.Loading -> LoadingBody()

        is AutofillKeyboardState.Locked -> LockedBody(
            onUnlock = { onKey(AutofillKeyboardKey.Unlock) },
        )

        is AutofillKeyboardState.Empty -> MessageBody(
            text = Res.string.autofill_no_matching_logins,
        ) {
            MessageButton(
                text = Res.string.autofill_open_keyguard,
                onClick = { onKey(AutofillKeyboardKey.Search) },
            )
        }

        is AutofillKeyboardState.SiteUnknown -> MessageBody(
            text = Res.string.autofill_keyboard_site_unknown,
            supportingText = Res.string.autofill_keyboard_site_unknown_autofill_off
                .takeUnless { state.autofillServiceEnabled },
        ) {
            MessageButton(
                text = Res.string.autofill_open_keyguard,
                onClick = { onKey(AutofillKeyboardKey.Search) },
            )
        }

        is AutofillKeyboardState.Blocked -> MessageBody(
            text = Res.string.autofill_keyboard_blocked,
        )

        is AutofillKeyboardState.SwitchAway -> MessageBody(
            text = Res.string.autofill_keyboard_switch_away,
        ) {
            MessageButton(
                text = Res.string.autofill_keyboard_switch_action,
                onClick = { onKey(AutofillKeyboardKey.Switch) },
                filled = true,
            )
        }

        is AutofillKeyboardState.Items -> ItemsBody(
            state = state,
            visuals = visuals,
            onKey = onKey,
        )

        is AutofillKeyboardState.Fields -> FieldsBody(
            state = state,
            previews = fieldPreviews,
            totpToken = visuals[state.item.ref]?.totpToken,
            onKey = onKey,
        )
    }
}

@Composable
private fun LoadingBody() {
    Box(
        modifier = Modifier
            .fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        KeyguardLoadingIndicator()
    }
}

@Composable
private fun LockedBody(
    onUnlock: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        ShapedIcon(
            icon = Icons.Outlined.Lock,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            size = LockedIconSize,
        )
        MessageButton(
            text = Res.string.autofill_unlock_keyguard,
            onClick = onUnlock,
            filled = true,
        )
    }
}

/** A message, an optional supporting line, and an optional button. */
@Composable
private fun MessageBody(
    text: StringResource,
    supportingText: StringResource? = null,
    action: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
        )
        if (supportingText != null) {
            Spacer(
                modifier = Modifier
                    .height(4.dp),
            )
            Text(
                text = stringResource(supportingText),
                style = MaterialTheme.typography.bodySmall,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(
                modifier = Modifier
                    .height(12.dp),
            )
            action()
        }
    }
}

/** The button of a message: tonal, or filled for the only way on. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MessageButton(
    text: StringResource,
    onClick: () -> Unit,
    filled: Boolean = false,
) {
    if (filled) {
        Button(
            onClick = onClick,
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(stringResource(text))
        }
    } else {
        FilledTonalButton(
            onClick = onClick,
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(stringResource(text))
        }
    }
}
