package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LooksOne
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.service.browser.PhoneLogin
import com.artemchep.keyguard.common.service.browser.PhoneReview
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardChoice
import com.artemchep.keyguard.ui.wizard.WizardLoading
import com.artemchep.keyguard.ui.wizard.WizardNote
import com.artemchep.keyguard.ui.wizard.WizardWarning
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PhoneReviewPage(
    review: PhoneReview,
    seconds: () -> Int,
    compact: Boolean,
    end: () -> Unit,
) {
    var login by remember { mutableStateOf<PhoneLogin?>(null) }
    val choice = login
    var timed by remember(choice) { mutableStateOf(false) }
    var scope by remember(choice, timed) { mutableStateOf(setOfNotNull(choice)) }
    val matches = remember(review) { review.logins.filter { it.matches } }
    val suggestions = remember(review) { review.logins.filter { it.suggested } }
    val select: (PhoneLogin) -> Unit = { login = it }
    val account = rememberPhoneAccount(review, choice?.accountId?.takeIf { timed })
    ShareList(
        title = stringResource(Res.string.phone_share_fill),
        adaptiveActions = true,
        action = {
            ShareToolbarAction(
                label = Res.string.phone_share_end_access_button,
                icon = Icons.Outlined.LinkOff,
                onClick = end,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        belowTitle = {
            if (!compact) ReviewCountdown(seconds())
        },
        bottomBar = {
            PhoneReviewActions(review, choice.takeIf { account != null }, timed, scope, compact)
        },
    ) {
        item("request") {
            if (compact) ReviewCountdown(seconds())
            PhoneRequestHeader(review)
            if (compact) {
                Section(divider = false)
                WizardNote(stringResource(Res.string.phone_share_origin_note))
            }
        }
        phoneMatches(Res.string.phone_share_choose_login_title, matches, choice, select)
        phoneMatches(Res.string.autofill_suggested, suggestions, choice, select, review.origin)
        if (choice == null) return@ShareList
        if (review.canExtend) {
            item("duration") {
                PhoneDuration(timed, review.grantMinutes) { timed = it }
            }
            if (timed) {
                if (compact) item("selected") { PhoneSelectionCount(scope.size) }
                if (account == null) {
                    item("loading") { WizardLoading(stringResource(Res.string.loading)) }
                } else {
                    phoneScope(account, choice, scope) { scope = it }
                }
            }
        }
        if (review.password) {
            item("retention") {
                Section(divider = false)
                WizardNote(stringResource(Res.string.phone_share_password_retention_warning))
            }
        }
    }
}

@Composable
private fun PhoneReviewActions(
    review: PhoneReview,
    choice: PhoneLogin?,
    timed: Boolean,
    scope: Set<PhoneLogin>,
    compact: Boolean,
) {
    val approve = if (review.canExtend && !timed) {
        Res.string.phone_share_duration_once
    } else {
        Res.string.phone_share_approve_button
    }
    ShareActionBar(
        text = stringResource(approve),
        wide = true,
        secondary = ShareAction(Res.string.ipc_approval_deny) { review.decide(null, emptyList()) },
        onClick = if (choice != null) {
            { review.decide(choice, if (timed) scope.toList() else emptyList()) }
        } else {
            null
        },
    ) {
        val check = if (compact) Res.string.phone_share_address_warning else Res.string.phone_share_origin_warning
        ShareBarWarning(stringResource(check))
        if (!compact && timed) PhoneSelectionCount(scope.size)
    }
}

@Composable
private fun PhoneSelectionCount(count: Int) {
    ShareBarNote(pluralStringResource(Res.plurals.phone_share_selected_logins_plural, count, count))
}

@Composable
private fun ReviewCountdown(seconds: Int) {
    ShareCountdown(
        seconds = seconds,
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
    )
}

private fun LazyListScope.phoneMatches(
    title: StringResource,
    matches: List<PhoneLogin>,
    choice: PhoneLogin?,
    select: (PhoneLogin) -> Unit,
    suggestedFor: String? = null,
) {
    if (matches.isEmpty()) return
    item { Section(text = stringResource(title)) }
    itemsIndexed(matches) { index, item ->
        ShareRow(
            title = item.title,
            detail = item.account,
            shape = getShapeState(matches, index) { _, _ -> true },
            leading = icon<RowScope>(Icons.Outlined.Key),
            checked = choice == item,
            radio = true,
        ) {
            if (choice != item) select(item)
        }
        if (item == choice && suggestedFor != null) {
            WizardWarning(Res.string.browser_extension_approval_unmatched_note, suggestedFor)
        }
    }
}

/**
 * The website that asks, as the passkey sign-in shows it: the full
 * address left to right, wrapped rather than cut, with a plain globe
 * instead of an icon from the web, and what it asks for.
 */
@Composable
private fun PhoneRequestHeader(review: PhoneReview) {
    val url = review.url.takeUnless { it == review.origin + "/" }
    val largeText = LocalDensity.current.fontScale > SHARE_LARGE_TEXT_SCALE
    FlatItemSimpleExpressive(
        leading = if (largeText) null else icon<RowScope>(Icons.Outlined.Language),
        title = { PhoneRequestOrigin(review.origin) },
        text = {
            val username = stringResource(Res.string.username)
            val password = stringResource(Res.string.password)
            val requested = when {
                review.username && review.password -> stringResource(Res.string.generic_detail_pair, username, password)
                review.username -> username
                review.password -> password
                else -> ""
            }
            Text(requested)
        },
        enabled = true,
        footer = if (url == null) null else ({ PhoneRequestUrl(url) }),
    )
}

@Composable
private fun PhoneRequestOrigin(origin: String) {
    val style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Ltr)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints {
        val width = constraints.maxWidth
        val text = remember(origin, style, width, measurer) {
            measurer.measure(origin, style, softWrap = false).wrapOrigin(width)
        }
        Text(text = text, style = style)
    }
}

/**
 * Fit host labels from the right so the domain and port stay together when possible.
 * Paragraph boundaries leave the address intact for selection and accessibility.
 * A label wider than the entire row can still wrap normally.
 */
private fun TextLayoutResult.wrapOrigin(width: Int): AnnotatedString {
    val origin = layoutInput.text
    if (size.width <= width || lineCount != 1) return origin
    val starts = origin.indices.filter { i ->
        i == 0 || origin[i - 1] == '.' || (origin[i - 1] == '/' && origin[i] != '/')
    }
    val lines = mutableListOf<AnnotatedString.Range<ParagraphStyle>>()
    val style = ParagraphStyle(textDirection = TextDirection.Ltr)
    var end = origin.length
    var previous = end
    for (start in starts.asReversed()) {
        if (previous < end && getHorizontalPosition(end, true) - getHorizontalPosition(start, true) > width) {
            lines += AnnotatedString.Range(style, previous, end)
            end = previous
        }
        previous = start
    }
    return AnnotatedString(origin.text, paragraphStyles = lines.asReversed())
}

@Composable
private fun PhoneRequestUrl(url: String) {
    ShareDisclosure(stringResource(Res.string.phone_share_full_address_label)) {
        Text(
            text = url,
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
            modifier = Modifier.padding(horizontal = Dimens.contentPadding).padding(bottom = 12.dp),
        )
    }
}

@Composable
private fun PhoneDuration(
    timed: Boolean,
    minutes: Int,
    select: (Boolean) -> Unit,
) {
    Column {
        Section(text = stringResource(Res.string.phone_share_duration_title))
        ItemGroup(Modifier.selectableGroup()) {
            item {
                WizardChoice(
                    stringResource(Res.string.phone_share_duration_once),
                    Icons.Outlined.LooksOne,
                    !timed,
                ) {
                    if (timed) select(false)
                }
            }
            item {
                WizardChoice(
                    pluralStringResource(Res.plurals.phone_share_duration_timed_plural, minutes, minutes),
                    Icons.Outlined.AccessTime,
                    timed,
                ) {
                    if (!timed) select(true)
                }
            }
        }
        if (timed) {
            WizardNote(
                text = stringResource(Res.string.phone_share_scope_note),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** The logins of the account of the [choice] that the timed access may fill. The choice is always one. */
private fun LazyListScope.phoneScope(
    account: List<PhoneLogin>,
    choice: PhoneLogin,
    scope: Set<PhoneLogin>,
    select: (Set<PhoneLogin>) -> Unit,
) {
    item("scope") {
        Section(text = stringResource(Res.string.phone_share_scope_title, choice.account))
    }
    if (account.size > 1) {
        item("scope_all") {
            val all = scope.size == account.size
            Column {
                ShareRow(
                    title = stringResource(Res.string.phone_share_select_all_logins),
                    leading = icon<RowScope>(Icons.Outlined.SelectAll),
                    detail = "",
                    checked = all,
                    partial = scope.size > 1,
                ) {
                    select(if (all) setOf(choice) else account.toSet())
                }
                Section(divider = false)
            }
        }
    }
    itemGroup(account) { item ->
        if (item == choice) {
            // This login is part of the request and cannot be removed from the grant.
            FlatItemSimpleExpressive(
                enabled = true,
                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                rowModifier = Modifier.semantics(mergeDescendants = true) {
                    role = Role.Checkbox
                    toggleableState = ToggleableState.On
                    disabled()
                },
                leading = icon<RowScope>(Icons.Outlined.Key),
                title = { Text(item.title) },
                text = { Text(stringResource(Res.string.phone_share_required_login_note)) },
                trailing = { Icon(Icons.Outlined.Lock, null) },
            )
        } else {
            val included = item in scope
            ShareRow(
                title = item.title,
                detail = "",
                leading = icon<RowScope>(Icons.Outlined.Key),
                checked = included,
                onClick = { select(if (included) scope - item else scope + item) },
            )
        }
    }
}
