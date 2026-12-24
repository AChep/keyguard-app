package com.artemchep.keyguard.feature.home.vault.screen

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
import androidx.compose.material.icons.outlined.LooksOne
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.service.browser.PhoneLogin
import com.artemchep.keyguard.common.service.browser.PhoneReview
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.icons.ExpandableIcon
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardChoice
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private const val EXPANDED_ROTATION = 180f

@Composable
internal fun PhoneReviewPage(
    review: PhoneReview,
    seconds: Int,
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
    val account = remember(choice, timed) {
        if (!timed) return@remember emptyList()
        review.logins.filter { it.accountId == choice?.accountId }.sortedBy { it.title.lowercase() }
    }
    ShareList(
        title = stringResource(Res.string.phone_share_fill),
        action = {
            TextButton(onClick = end) {
                Text(stringResource(Res.string.phone_share_end_access_button), color = MaterialTheme.colorScheme.error)
            }
        },
        belowTitle = {
            if (!compact) ReviewCountdown(seconds)
        },
        bottomBar = {
            PhoneReviewActions(review, choice, timed, scope, compact)
        },
    ) {
        item("request") {
            if (compact) ReviewCountdown(seconds)
            PhoneRequestHeader(review)
            if (compact) ShareWarning(Res.string.phone_share_origin_warning)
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
                phoneScope(account, choice, scope) { scope = it }
            }
        }
        if (review.password) {
            item("retention") {
                Section(expressive = true)
                ShareWarning(Res.string.phone_share_password_retention_warning)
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
        onClick = if (choice != null) {
            { review.decide(choice, if (timed) scope.toList() else emptyList()) }
        } else {
            null
        },
    ) {
        if (!compact) {
            ShareBarWarning(stringResource(Res.string.phone_share_origin_warning))
            if (timed) PhoneSelectionCount(scope.size)
        }
        ShareDecline(Res.string.ipc_approval_deny) {
            review.decide(null, emptyList())
        }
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
            ShareWarning(Res.string.browser_extension_approval_unmatched_note, suggestedFor)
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
    Column {
        FlatItemLayoutExpressive(
            leading = icon<RowScope>(Icons.Outlined.Language),
            content = {
                FlatItemTextContent(
                    title = {
                        Text(
                            text = review.origin,
                            style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Ltr),
                        )
                    },
                    text = {
                        val username = stringResource(Res.string.username)
                        val password = stringResource(Res.string.password)
                        Text(
                            listOfNotNull(
                                username.takeIf { review.username },
                                password.takeIf { review.password },
                            ).joinToString(" · "),
                        )
                    },
                )
            },
            // A static row, not a disabled one.
            enabled = true,
        )
        review.url.takeUnless { it == review.origin + "/" }?.let { url ->
            var expanded by remember(review) { mutableStateOf(false) }
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
            ) {
                Text(stringResource(Res.string.url))
                ExpandableIcon(Modifier.rotate(if (expanded) EXPANDED_ROTATION else 0f))
            }
            if (expanded) {
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                    modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
                )
            }
        }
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
        Column(Modifier.selectableGroup()) {
            WizardChoice(
                stringResource(Res.string.phone_share_duration_once),
                Icons.Outlined.LooksOne,
                !timed,
                ShapeState.START,
            ) {
                if (timed) select(false)
            }
            WizardChoice(
                pluralStringResource(Res.plurals.phone_share_duration_timed_plural, minutes, minutes),
                Icons.Outlined.AccessTime,
                timed,
                ShapeState.END,
            ) {
                if (!timed) select(true)
            }
        }
        if (timed) {
            ShareNote(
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
    item("scope") { Section(text = choice.account) }
    if (account.size > 1) {
        item("scope_all") {
            val all = scope.size == account.size
            Column {
                ShareRow(
                    title = stringResource(Res.string.phone_share_select_all_logins),
                    detail = "",
                    shape = ShapeState.ALL,
                    checked = all,
                    partial = scope.size > 1,
                ) {
                    select(if (all) setOf(choice) else account.toSet())
                }
                Section(expressive = true)
            }
        }
    }
    itemsIndexed(account) { index, item ->
        val included = item in scope
        ShareRow(
            title = item.title,
            detail = item.account,
            shape = getShapeState(account, index) { _, _ -> true },
            leading = icon<RowScope>(Icons.Outlined.Key),
            checked = included,
            onClick = if (item == choice) {
                null
            } else {
                { select(if (included) scope - item else scope + item) }
            },
        )
    }
}
