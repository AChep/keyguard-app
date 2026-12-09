package com.artemchep.keyguard.android.autofillkeyboard

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardActions
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardContext
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardState
import com.artemchep.keyguard.feature.autofillkeyboard.ContextSource
import com.artemchep.keyguard.feature.favicon.AppIconUrl
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.autofill_keyboard_matched_by_app
import com.artemchep.keyguard.res.autofill_keyboard_matched_by_website
import com.artemchep.keyguard.res.autofill_keyboard_picked_in_keyguard
import com.artemchep.keyguard.res.vault_action_lock_vault_title
import com.artemchep.keyguard.res.vault_main_search_placeholder
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.ui.theme.combineAlpha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private val HeaderHeight = 40.dp

private val ContextIconSize = 24.dp

/**
 * The app or website of the field, and the Search and Lock keys. The
 * Fields view shows a back key and the item's title instead of the
 * context, which leaves its list the whole body.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ContextHeader(
    state: AutofillKeyboardState,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Grows with large fonts instead of clipping
            // the match reason.
            .heightIn(min = HeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val motionScheme = MaterialTheme.motionScheme
        AnimatedContent(
            modifier = Modifier
                .weight(1f),
            targetState = state,
            // Changes with the body, which fades between the Fields view and the rest.
            contentKey = { it is AutofillKeyboardState.Fields },
            contentAlignment = Alignment.CenterStart,
            transitionSpec = {
                fadeIn(motionScheme.defaultEffectsSpec()) togetherWith
                    fadeOut(motionScheme.fastEffectsSpec())
            },
            label = "autofill_keyboard_header",
        ) { s ->
            HeaderTitle(
                state = s,
                onKey = onKey,
            )
        }
        // Each key shows only where it does something.
        if (AutofillKeyboardActions.onSearch(state).isNotEmpty()) {
            IconButton(
                modifier = Modifier
                    .testTag("kb:search"),
                onClick = {
                    onKey(AutofillKeyboardKey.Search)
                },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = stringResource(Res.string.vault_main_search_placeholder),
                )
            }
        }
        if (AutofillKeyboardActions.onLock(state).isNotEmpty()) {
            IconButton(
                onClick = {
                    onKey(AutofillKeyboardKey.Lock)
                },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = stringResource(Res.string.vault_action_lock_vault_title),
                )
            }
        }
    }
}

@Composable
private fun HeaderTitle(
    state: AutofillKeyboardState,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    if (state is AutofillKeyboardState.Fields) {
        FieldsTitle(
            modifier = Modifier
                .fillMaxWidth(),
            title = state.item.title,
            onBack = { onKey(AutofillKeyboardKey.FieldsBack) },
        )
        return
    }

    val context = state.contextOrNull()
    if (context != null) {
        ContextTitle(
            modifier = Modifier
                .fillMaxWidth(),
            context = context,
            // Only items are matched; the other states have none.
            matched = state is AutofillKeyboardState.Items,
        )
    }
}

@Composable
private fun ContextTitle(
    context: AutofillKeyboardContext,
    matched: Boolean,
    modifier: Modifier = Modifier,
) {
    val domain = context.webDomain
    Row(
        modifier = modifier
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FaviconIcon(
            modifier = Modifier
                .size(ContextIconSize),
            imageModel = {
                if (domain != null) {
                    FaviconUrl(url = "https://$domain")
                } else {
                    AppIconUrl(context.packageName)
                }
            },
        )
        Spacer(
            modifier = Modifier
                .width(12.dp),
        )
        Column {
            Text(
                text = domain ?: rememberAppLabel(context.packageName),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (matched) {
                val reason = when {
                    context.source == ContextSource.Manual ->
                        Res.string.autofill_keyboard_picked_in_keyguard

                    domain != null -> Res.string.autofill_keyboard_matched_by_website
                    else -> Res.string.autofill_keyboard_matched_by_app
                }
                Text(
                    text = stringResource(reason),
                    style = MaterialTheme.typography.labelSmall,
                    color = LocalContentColor.current
                        .combineAlpha(MediumEmphasisAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The app's name, or its package name until it loads or if it has none. */
@Composable
internal fun rememberAppLabel(packageName: String): String {
    val packageManager = LocalContext.current.packageManager
    val label by produceState(packageName, packageName) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val info = packageManager.getApplicationInfo(packageName, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrNull()
        } ?: packageName
    }
    return label
}

/** The app or website of the field, if the state shows one. */
private fun AutofillKeyboardState.contextOrNull(): AutofillKeyboardContext? = when (this) {
    is AutofillKeyboardState.Items -> context
    is AutofillKeyboardState.Fields -> context
    is AutofillKeyboardState.Empty -> context
    is AutofillKeyboardState.Blocked -> context
    is AutofillKeyboardState.Locked -> context
    is AutofillKeyboardState.Loading,
    is AutofillKeyboardState.SiteUnknown,
    is AutofillKeyboardState.SwitchAway,
    -> null
}
