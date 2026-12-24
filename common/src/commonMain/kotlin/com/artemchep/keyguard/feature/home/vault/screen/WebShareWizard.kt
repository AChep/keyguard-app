package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.NavAnimation
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebSelection
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.common.usecase.GetNavAnimation
import com.artemchep.keyguard.feature.home.vault.component.SearchTextField
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.navigation.NavigationAnimation
import com.artemchep.keyguard.feature.navigation.NavigationAnimationType
import com.artemchep.keyguard.feature.navigation.transform
import com.artemchep.keyguard.platform.LocalAnimationFactor
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.InfoNote
import com.artemchep.keyguard.ui.InfoParagraph
import com.artemchep.keyguard.ui.focus.FocusRequester2
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardProgress
import com.artemchep.keyguard.ui.wizard.WizardStepTitle
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Search belongs to this wizard, while field selections belong to an individual prompt. */
private class WebPickerState {
    var query by mutableStateOf("")
    val scroll = LazyListState()

    @Composable
    fun matches(view: WebView) = remember(view, query) {
        val term = query.trim()
        view.rows.withIndex().filter { (_, row) ->
            row.label.contains(term, ignoreCase = true) || row.detail.contains(term, ignoreCase = true)
        }
    }
}

@Composable
internal fun WebWizard(
    view: WebView,
    seconds: () -> Int,
    cancel: () -> Unit,
) {
    val picker = remember { WebPickerState() }
    val scale = LocalAnimationFactor
    val animation = if (LocalInspectionMode.current) NavAnimation.DISABLED else koinInject<GetNavAnimation>()().value
    AnimatedContent(
        targetState = view,
        contentKey = { it.stage },
        transitionSpec = {
            val direction = if (targetState.step < initialState.step) {
                NavigationAnimationType.GO_BACKWARD
            } else {
                NavigationAnimationType.GO_FORWARD
            }
            NavigationAnimation.transform(scale, animation, direction)
        },
        label = "WebShareWizard",
    ) { step ->
        key(step) {
            ShareLayout { compact ->
                WebWizardPage(step, picker, seconds, compact, cancel)
            }
        }
    }
}

@Composable
private fun WebWizardPage(
    view: WebView,
    picker: WebPickerState,
    seconds: () -> Int,
    compact: Boolean,
    cancel: () -> Unit,
) {
    val picking = view.stage == WebStage.PICK
    var selected by remember { mutableStateOf(view.selected) }
    val summary = remember(selected, view) {
        view.summary(if (view.stage == WebStage.REVIEW) view.rows else selected.map(view.rows::get))
    }
    val matches = if (picking) picker.matches(view) else emptyList()
    ShareList(
        title = stringResource(Res.string.web_share_title),
        navigationIcon = {
            if (view.back != null) WizardBackButton(view.back)
        },
        action = {
            TextButton(onClick = cancel) { Text(stringResource(Res.string.cancel)) }
        },
        belowTitle = {
            if (!compact) WebStepProgress(view, seconds)
        },
        listState = if (picking) picker.scroll else remember { LazyListState() },
        bottomBar = {
            if (!picking) WebActions(view, summary, selected, compact)
        },
    ) {
        // On short windows the pinned toolbar and action must leave room to review the list.
        if (compact) item("progress") { WebStepProgress(view, seconds) }
        webHeading(view.stage)
        if (picking) {
            webPicker(view, picker, matches)
        } else {
            webContents(view, selected) { index ->
                selected = if (index in selected) selected - index else selected + index
            }
            webGuidance(view.stage, summary, compact)
        }
    }
}

private fun LazyListScope.webGuidance(
    stage: WebStage,
    summary: WebSelection,
    compact: Boolean,
) {
    val selecting = stage == WebStage.SELECT
    if (selecting && compact) {
        item("summary") { WebSummary(summary) }
    }
    if (selecting && !summary.tooMany) {
        item("limit") {
            InfoNote(modifier = Modifier.padding(top = 24.dp, bottom = 12.dp)) {
                InfoParagraph(stringResource(Res.string.web_share_limits_title), summary.limitsNote())
            }
        }
    }
    if (stage == WebStage.REVIEW) {
        item("summary") {
            Column(modifier = Modifier.padding(vertical = 16.dp)) {
                WebSummary(summary)
                if (compact) ShareNote(stringResource(Res.string.web_share_copy_note))
            }
        }
    }
}

@Composable
private fun WebStepProgress(
    view: WebView,
    seconds: () -> Int,
) {
    Column(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WizardProgress(view.step, view.steps) {
            if (view.connected) ShareCountdown(seconds())
        }
    }
}

private fun LazyListScope.webHeading(stage: WebStage) {
    val title = when (stage) {
        WebStage.PICK -> Res.string.cipher_field_picker_items_title
        WebStage.SELECT -> Res.string.web_share_select_title
        WebStage.UNLOCK -> Res.string.unlock_button_unlock
        else -> Res.string.web_share_review_title
    }
    item("step") {
        Column(
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 12.dp),
        ) {
            WizardStepTitle(
                stringResource(title),
                if (stage == WebStage.PICK) stringResource(Res.string.web_share_pick_text) else null,
            )
        }
    }
}

private fun LazyListScope.webPicker(
    view: WebView,
    picker: WebPickerState,
    matches: List<IndexedValue<WebRow>>,
) {
    stickyHeader("search") {
        SearchTextField(
            modifier = Modifier.background(LocalSurfaceColor.current),
            text = picker.query,
            placeholder = stringResource(Res.string.web_share_search_placeholder),
            focusRequester = remember { FocusRequester2() },
            focusFlow = null,
            count = matches.size,
            leading = {},
            trailing = {},
            onTextChange = {
                picker.query = it
                picker.scroll.requestScrollToItem(0)
            },
        )
    }
    if (matches.isEmpty()) item("empty") { ShareNoMatches() }
    itemsIndexed(matches, key = { _, row -> row.index }) { index, (original, row) ->
        ShareRow(
            title = row.label,
            detail = row.detail,
            shape = getShapeState(matches, index) { _, _ -> true },
            leading = { WebItemAvatar(row, picker = true) },
        ) {
            view.submit(indices = listOf(original))
        }
    }
}

private fun LazyListScope.webContents(
    view: WebView,
    selected: Set<Int>,
    onToggle: (Int) -> Unit,
) {
    item("item") { WebItemHeader(view) }
    if (view.stage == WebStage.UNLOCK) {
        item("unlock") { ShareNote(stringResource(Res.string.web_share_unlock_text)) }
        return
    }
    val (fields, attachments) = view.rows.withIndex().partition { it.value.bytes == null }
    val toggle = onToggle.takeIf { view.stage == WebStage.SELECT }
    webParts("fields", Res.string.autofill_keyboard_fields, fields, selected, toggle)
    webParts("attachments", Res.string.attachments, attachments, selected, toggle)
}

@Composable
private fun WebActions(
    view: WebView,
    summary: WebSelection,
    selected: Set<Int>,
    compact: Boolean,
) {
    if (view.stage == WebStage.SELECT) {
        ShareActionBar(
            text = stringResource(
                if (view.itemFirst && !view.connected) {
                    Res.string.web_share_connect_button
                } else {
                    Res.string.web_share_review_title
                },
            ),
            onClick = if (summary.canReview) ({ view.submit(indices = selected.sorted()) }) else null,
        ) {
            if (!compact) WebSummary(summary)
        }
    } else if (view.stage == WebStage.REVIEW) {
        ShareActionBar(
            text = stringResource(Res.string.web_share_send_button),
            onClick = { view.submit() },
        ) {
            val address = stringResource(Res.string.web_share_review_warning, webReceiverAddress())
            if (compact) {
                ShareBarWarning(address)
            } else {
                InfoNote(modifier = Modifier.padding(bottom = 8.dp), warning = true) {
                    InfoParagraph(address, stringResource(Res.string.web_share_copy_note))
                }
            }
        }
    }
}

private fun LazyListScope.webParts(
    key: String,
    heading: StringResource,
    rows: List<IndexedValue<WebRow>>,
    selected: Set<Int>,
    toggle: ((Int) -> Unit)?,
) {
    if (rows.isEmpty()) return
    item(key) { Section(text = stringResource(heading)) }
    itemsIndexed(rows, key = { _, row -> row.index }) { index, (original, row) ->
        ShareRow(
            title = row.label,
            detail = row.sizeLabel ?: row.detail,
            shape = getShapeState(rows, index) { _, _ -> true },
            leading = if (row.bytes != null) icon<RowScope>(Icons.Outlined.KeyguardAttachment) else null,
            checked = if (toggle == null) null else original in selected,
            onClick = toggle?.let { { it(original) } },
        )
    }
}

/** What the selection sends, or why it can not be reviewed yet. */
@Composable
private fun WebSummary(summary: WebSelection) {
    when {
        summary.tooMany -> Box(Modifier.padding(bottom = 8.dp)) { ShareWarning(summary.limitsNote()) }

        !summary.canReview -> ShareBarNote(stringResource(Res.string.web_share_empty_note))

        else -> {
            val count = summary.selectionSummary()
            val estimate = stringResource(Res.string.web_share_size_estimate, summary.size)
            ShareBarNote(if (summary.files > 0) count + "\n" + estimate else count)
            if (summary.overEstimate) {
                Box(Modifier.padding(bottom = 8.dp)) {
                    ShareWarning(Res.string.web_share_size_warning, summary.sizeLimit)
                }
            }
        }
    }
}
