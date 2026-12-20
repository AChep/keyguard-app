package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun RestoredDraftNotice(draft: EditorState.RestoredDraft) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .padding(horizontal = Dimens.horizontalPadding, vertical = 4.dp)
            .fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.primaryContainer.copy(alpha = 0.45f),
        contentColor = colors.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RestoredDraftHeading(
                    draft = draft,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                TextButton(
                    modifier = Modifier.align(Alignment.CenterVertically),
                    enabled = draft.discard != null,
                    onClick = { draft.discard?.invoke() },
                    colors = ButtonDefaults.textButtonColors(containerColor = colors.surface),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(stringResource(Res.string.editor_draft_discard))
                }
            }
            if (draft.reselectFiles) {
                Row(
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.AttachFile, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(
                        text = stringResource(Res.string.editor_draft_reselect_files),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun RestoredDraftHeading(
    draft: EditorState.RestoredDraft,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(end = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.History,
            contentDescription = null,
            modifier = Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column {
            Text(
                text = stringResource(Res.string.editor_draft_title),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(
                    Res.string.editor_draft_updated,
                    rememberLocalizedRelativeTime(draft.updatedAt),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
