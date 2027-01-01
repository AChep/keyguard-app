package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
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
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebSelection
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.common.usecase.GetNavAnimation
import com.artemchep.keyguard.feature.home.vault.component.SearchTextField
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.navigation.NavigationAnimation
import com.artemchep.keyguard.feature.navigation.NavigationAnimationType
import com.artemchep.keyguard.feature.navigation.transform
import com.artemchep.keyguard.platform.LocalAnimationFactor
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.focus.FocusRequester2
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardHeading
import com.artemchep.keyguard.ui.wizard.WizardLayout
import com.artemchep.keyguard.ui.wizard.WizardLoading
import com.artemchep.keyguard.ui.wizard.WizardNote
import com.artemchep.keyguard.ui.wizard.WizardProgress
import com.artemchep.keyguard.ui.wizard.WizardWarning
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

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
            WizardLayout { compact ->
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
    val stepTitle = view.stage.stepTitle()
    ShareList(
        title = stringResource(if (compact) stepTitle else Res.string.item_share_title),
        adaptiveActions = view.stage == WebStage.REVIEW || view.stage == WebStage.SELECT,
        navigationIcon = {
            if (view.back != null) WizardBackButton(view.back)
        },
        action = {
            ShareToolbarAction(Res.string.cancel, Icons.Outlined.Close, cancel)
        },
        belowTitle = {
            if (!compact) WebStepProgress(view, seconds)
        },
        // A loading row must not clamp the saved picker position on the way back.
        listState = if (picking && matches != null) picker.scroll else remember { LazyListState() },
        bottomBar = {
            if (!picking) WebActions(view, summary, selected, compact)
        },
    ) {
        webStepHeading(view, seconds, compact)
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

private fun WebStage.stepTitle() = when (this) {
    WebStage.PICK -> Res.string.cipher_field_picker_items_title
    WebStage.SELECT -> Res.string.web_share_select_title
    WebStage.UNLOCK -> Res.string.item_share_unlock_title
    else -> Res.string.web_share_review_title
}

private fun LazyListScope.webStepHeading(
    view: WebView,
    seconds: () -> Int,
    compact: Boolean,
) {
    val picking = view.stage == WebStage.PICK
    if (compact) item("progress") { WebStepProgress(view, seconds) }
    if (!compact || picking) {
        item("step") {
            Column(Modifier.padding(bottom = 8.dp)) {
                WizardHeading(
                    title = if (compact) null else stringResource(view.stage.stepTitle()),
                    text = if (picking) stringResource(Res.string.web_share_pick_text) else null,
                )
            }
        }
    }
}

private fun LazyListScope.webGuidance(
    stage: WebStage,
    summary: WebSelection,
    compact: Boolean,
) {
    val selecting = stage == WebStage.SELECT
    val hasSelection = summary.canReview || summary.tooMany
    if (selecting && compact && hasSelection) {
        item("summary") { WebSummary(summary) }
    }
    if (selecting && !summary.tooMany) {
        item("limit") {
            ShareGuidance(
                Icons.Outlined.Info,
                stringResource(Res.string.web_share_limits_title),
                summary.limitsNote(),
                modifier = Modifier.padding(top = 20.dp, bottom = 12.dp),
                subtle = true,
            )
        }
    }
    if (stage == WebStage.REVIEW) {
        item("summary") {
            Column(modifier = Modifier.padding(vertical = 16.dp)) {
                WebSummary(summary)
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

private fun LazyListScope.webPicker(
    view: WebView,
    picker: WebPickerState,
    matches: List<IndexedValue<WebRow>>?,
) {
    stickyHeader("search") {
        SearchTextField(
            modifier = Modifier.background(LocalSurfaceColor.current),
            text = picker.query,
            placeholder = stringResource(Res.string.web_share_search_placeholder),
            focusRequester = remember { FocusRequester2() },
            focusFlow = null,
            count = matches?.size,
            leading = {},
            trailing = {},
            onTextChange = {
                picker.query = it
                picker.scroll.requestScrollToItem(0)
            },
        )
    }
    if (matches == null) {
        item("loading") { WizardLoading(stringResource(Res.string.loading)) }
        return
    }
    if (matches.isEmpty()) item("empty") { ShareNoMatches() }
    itemGroup(matches, key = { it.index }) { (original, row) ->
        ShareRow(
            title = row.label,
            detail = row.detail,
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
        item("unlock") { WizardNote(stringResource(Res.string.web_share_unlock_text)) }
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
                    Res.string.item_share_connect_button
                } else {
                    Res.string.web_share_review_title
                },
            ),
            wide = true,
            onClick = if (summary.canReview) ({ view.submit(indices = selected.sorted()) }) else null,
        ) {
            when {
                !compact -> WebSummary(summary)
                summary.tooMany -> ShareBarWarning(summary.limitWarning())
                !summary.canReview -> ShareBarNote(stringResource(Res.string.web_share_empty_note))
            }
        }
    } else if (view.stage == WebStage.REVIEW) {
        ShareActionBar(
            text = stringResource(Res.string.web_share_send_button),
            icon = Icons.AutoMirrored.Outlined.Send,
            wide = true,
            onClick = { view.submit() },
        ) {
            ShareBarWarning(stringResource(Res.string.item_share_review_warning))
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
    itemGroup(rows, key = { it.index }) { (original, row) ->
        ShareRow(
            title = row.labelPreview ?: row.label,
            detail = row.sizeLabel ?: row.detail,
            leading = if (row.bytes != null) icon<RowScope>(Icons.Outlined.KeyguardAttachment) else null,
            field = row.bytes == null,
            checked = if (toggle == null) null else original in selected,
            onClick = toggle?.let { { it(original) } },
        )
        if (row.labelPreview != null) {
            ShareFullFieldName(original, row.label)
        }
    }
}

/** What the selection sends, or why it can not be reviewed yet. */
@Composable
private fun WebSummary(summary: WebSelection) {
    when {
        summary.tooMany -> WizardWarning(summary.limitsNote(), Modifier.padding(bottom = 8.dp))

        !summary.canReview -> ShareBarNote(stringResource(Res.string.web_share_empty_note))

        else -> {
            val count = summary.selectionSummary()
            val estimate = stringResource(Res.string.web_share_size_estimate, summary.size)
            ShareBarNote(if (summary.files > 0) count + "\n" + estimate else count)
            if (summary.overEstimate) {
                WizardWarning(
                    message = stringResource(Res.string.web_share_size_warning, summary.sizeLimit),
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
    }
}
