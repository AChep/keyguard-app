package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.dialog.DialogContent
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.DialogPopup
import com.artemchep.keyguard.ui.FlatItem
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.ProvideScaffoldLocalValues
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.focus.focusOnDialogOpen
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.stringResource

/**
 * The dialogs of an editor: the discard question, the saving
 * indicator, conflict review and validation summary, in that order of priority.
 */
@Composable
fun EditorDialog(
    editor: EditorState,
    onField: ((String) -> Unit)? = null,
) {
    val answer = editor.answerExit
    EditorDiscardDialog(answer, editor.confirmingReset)
    EditorSavingDialog(
        visible = answer == null && (editor.saving || editor.discardingDraft),
        discarding = editor.discardingDraft,
    )
    val review = editor.review?.dialog?.takeIf { answer == null && !editor.saving }
    EditorReviewDialog(review)
    EditorValidationDialog(
        dialog = editor.validationDialog?.takeIf { answer == null && !editor.saving && review == null },
        onField = onField,
    )
}

@Composable
internal fun EditorDialogPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    maxWidth: Dp = 560.dp,
    content: @Composable () -> Unit,
) {
    DialogPopup(
        onDismissRequest = onDismissRequest,
        expanded = expanded,
        maxWidth = maxWidth,
    ) {
        // The dialog is hosted by the screen; render it with
        // the same local values as a navigation dialog.
        ProvideScaffoldLocalValues(expressive = false) {
            content()
        }
    }
}

@Composable
private fun EditorValidationDialog(
    dialog: EditorState.ValidationDialog?,
    onField: ((String) -> Unit)?,
) {
    val current by rememberUpdatedState(dialog)
    val updatedOnField by rememberUpdatedState(onField)
    fun dismiss() {
        current?.dismiss?.invoke()
    }
    fun select(id: String) {
        val active = current ?: return
        active.dismiss()
        updatedOnField?.invoke(id)
    }
    EditorDialogPopup(
        expanded = dialog != null,
        onDismissRequest = ::dismiss,
    ) {
        // Keep only the visible issues during the exit animation, never the
        // old dialog's callback. The popup releases them when it closes.
        var errors by remember { mutableStateOf(emptyList<ValidationIssue>()) }
        dialog?.let { errors = it.errors }
        val first = errors.firstNotNullOfOrNull { it.fieldId }
            ?.takeIf { onField != null }
        DialogContent(
            title = {
                Text(stringResource(Res.string.editor_validation_title))
            },
            content = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(),
                ) {
                    errors.forEach { issue ->
                        val id = issue.fieldId?.takeIf { onField != null }
                        EditorValidationItem(
                            issue = issue,
                            onClick = id?.let { { select(it) } },
                        )
                    }
                }
            },
            actions = {
                TextButton(
                    modifier = Modifier
                        .focusOnDialogOpen(first == null),
                    onClick = ::dismiss,
                ) {
                    Text(stringResource(Res.string.close))
                }
                if (first != null) {
                    TextButton(
                        modifier = Modifier
                            .focusOnDialogOpen(),
                        onClick = { select(first) },
                    ) {
                        Text(stringResource(Res.string.editor_go_to_first_error))
                    }
                }
            },
        )
    }
}

@Composable
private fun EditorValidationItem(
    issue: ValidationIssue,
    onClick: (() -> Unit)?,
) {
    FlatItem(
        leading = {
            // The dialog lists errors only; warnings stay next to their fields.
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        title = {
            Text(issue.label)
        },
        text = {
            Text(issue.message)
        },
        trailing = if (onClick != null) {
            // composable
            {
                ChevronIcon()
            }
        } else {
            null
        },
        // Form-level issues need the same contrast, even without a destination.
        enabled = true,
        onClick = onClick,
    )
}

/**
 * Blocks the form while a write is in progress. It cannot be
 * dismissed: the editor waits for the write before it exits.
 */
@Composable
private fun EditorSavingDialog(
    visible: Boolean,
    discarding: Boolean,
) {
    EditorDialogPopup(
        expanded = visible,
        onDismissRequest = {},
        maxWidth = 280.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyguardLoadingIndicator(
                modifier = Modifier
                    .size(48.dp),
            )
            Text(
                text = stringResource(if (discarding) Res.string.editor_draft_discarding else Res.string.editor_saving),
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/**
 * Asks before closing the editor or resetting a recovered draft. Cancel
 * keeps editing and takes the initial focus.
 */
@Composable
internal fun EditorDiscardDialog(
    answer: ((Boolean) -> Unit)?,
    reset: Boolean = false,
) {
    val current by rememberUpdatedState(answer)
    EditorDialogPopup(
        expanded = answer != null,
        onDismissRequest = { current?.invoke(false) },
    ) {
        val (titleRes, messageRes, actionRes) = if (reset) {
            Triple(
                Res.string.editor_draft_discard_title,
                Res.string.editor_draft_discard_message,
                Res.string.editor_draft_discard,
            )
        } else {
            Triple(
                Res.string.editor_discard_title,
                Res.string.editor_discard_message,
                Res.string.editor_discard_action,
            )
        }
        val title = stringResource(titleRes)
        val message = stringResource(messageRes)
        val action = stringResource(actionRes)
        BoxWithConstraints {
            if (maxHeight < 220.dp) {
                // On a watch, stacked actions can consume the whole viewport.
                // Keep the question and its actions in the same scrollable area.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                    Text(message, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                    FlowRow(horizontalArrangement = Arrangement.Center) {
                        EditorDiscardActions(action) { current?.invoke(it) }
                    }
                }
            } else {
                DialogContent(
                    title = { Text(title) },
                    content = {
                        Text(
                            modifier = Modifier.padding(horizontal = Dimens.horizontalPadding),
                            text = message,
                        )
                    },
                    actions = { EditorDiscardActions(action) { current?.invoke(it) } },
                )
            }
        }
    }
}

@Composable
private fun EditorDiscardActions(
    action: String,
    answer: (Boolean) -> Unit,
) {
    TextButton(
        modifier = Modifier.focusOnDialogOpen(),
        onClick = { answer(false) },
    ) {
        Text(stringResource(Res.string.cancel))
    }
    TextButton(
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        onClick = { answer(true) },
    ) {
        Text(action)
    }
}

internal fun LazyListScope.editorNotice(editor: EditorState) {
    editor.restoredDraft?.let { draft ->
        item("editor.draft") { RestoredDraftNotice(draft) }
    }
    val review = editor.review
    val retry = editor.retry
    val hasMessage = editor.unavailable || editor.deleted != null || editor.saveFeedback != null
    if (!hasMessage && review == null && retry == null) return
    item("editor.notice") {
        when {
            retry != null -> FlatSimpleNote(
                type = SimpleNote.Type.ERROR,
                text = stringResource(Res.string.editor_read_error),
                content = {
                    EditorNoticeActions {
                        TextButton(onClick = retry) { Text(stringResource(Res.string.retry)) }
                    }
                },
            )

            review != null -> FlatSimpleNote(
                type = SimpleNote.Type.WARNING,
                text = stringResource(Res.string.editor_changed),
                content = {
                    EditorNoticeActions {
                        TextButton(onClick = review.open) {
                            Text(stringResource(Res.string.editor_review_count, review.fieldIds.size))
                        }
                    }
                },
            )

            editor.deleted != null -> FlatSimpleNote(
                type = SimpleNote.Type.WARNING,
                text = stringResource(Res.string.editor_deleted),
            )

            editor.saveFeedback != null -> FlatSimpleNote(
                type = SimpleNote.Type.INFO,
                text = stringResource(
                    if (editor.saveFeedback == EditorState.SaveFeedback.SaveAgain) {
                        Res.string.editor_save_interrupted
                    } else {
                        Res.string.editor_already_current
                    },
                ),
            )

            else -> FlatSimpleNote(
                type = SimpleNote.Type.INFO,
                text = stringResource(Res.string.editor_unavailable),
            )
        }
    }
}

@Composable
private fun EditorNoticeActions(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

internal fun RememberStateFlowScope.confirmRowRemoval(
    confirmationRouteFactory: ConfirmationRouteFactory,
    remove: () -> Unit,
) = onClick {
    val intent = createConfirmationDialogIntent(
        confirmationRouteFactory = confirmationRouteFactory,
        icon = icon(Icons.Outlined.DeleteForever),
        title = translate(Res.string.list_remove_confirmation_title),
    ) { remove() }
    navigate(intent)
}
