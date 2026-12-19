package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.dialog.DialogContent
import com.artemchep.keyguard.feature.editor.EditorReview
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.focus.focusOnDialogOpen
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun EditorReviewMarker(
    editor: EditorState,
    id: String,
) {
    val review = editor.review ?: return
    if (id !in review.rowIds) return
    TextButton(onClick = review.open, modifier = Modifier.padding(horizontal = 16.dp)) {
        Text(stringResource(Res.string.editor_review))
    }
}

@Composable
internal fun EditorReviewDialog(dialog: EditorReview.Dialog?) {
    val current by rememberUpdatedState(dialog)
    fun cancel() {
        current?.cancel?.invoke()
    }
    EditorDialogPopup(expanded = dialog != null, onDismissRequest = ::cancel) {
        // Clear previews immediately on lock, permission loss or dismissal.
        val active = dialog ?: return@EditorDialogPopup
        DialogContent(
            title = { Text(stringResource(Res.string.editor_review)) },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(Res.string.editor_review_hint), Modifier.padding(horizontal = 24.dp))
                    active.items.forEach { item ->
                        key(item.id) {
                            ReviewField(item) { active.choose(item.id, it) }
                        }
                    }
                }
            },
            actions = {
                TextButton(onClick = ::cancel, modifier = Modifier.focusOnDialogOpen()) {
                    Text(stringResource(Res.string.cancel))
                }
                TextButton(enabled = active.apply != null, onClick = { active.apply?.invoke() }) {
                    Text(stringResource(Res.string.editor_apply_choices))
                }
            },
        )
    }
}

@Composable
private fun ReviewField(
    item: EditorReview.Item,
    choose: (ConflictChoice) -> Unit,
) {
    Column(Modifier.selectableGroup()) {
        Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            if (item.changed) {
                Text(
                    stringResource(Res.string.editor_review_updated),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            item.explanation?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
        if (item.canKeep) {
            ReviewOption(item, ConflictChoice.KeepMine, choose)
        }
        ReviewOption(item, ConflictChoice.UseLatest, choose)
    }
}

@Composable
private fun ReviewOption(
    item: EditorReview.Item,
    choice: ConflictChoice,
    choose: (ConflictChoice) -> Unit,
) {
    val mine = choice == ConflictChoice.KeepMine
    val selected = item.selected == choice
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = { choose(choice) })
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(stringResource(if (mine) Res.string.editor_keep_mine else Res.string.editor_use_latest))
            if (item.canKeep) {
                Text(
                    (if (mine) item.mine else item.saved) ?: stringResource(Res.string.editor_review_hidden),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
