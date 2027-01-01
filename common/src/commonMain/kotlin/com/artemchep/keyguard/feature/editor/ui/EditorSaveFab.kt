package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RateReview
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.feature.editor.keyboard.editorSaveShortcut
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.editor_review
import com.artemchep.keyguard.res.editor_save_again
import com.artemchep.keyguard.res.editor_save_as_new
import com.artemchep.keyguard.res.save
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.shortcut.ShortcutTooltip
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun rememberSaveFabState(
    onSave: (() -> Unit)?,
    visible: Boolean = onSave != null,
): State<FabState?> = rememberUpdatedState(
    if (visible) FabState(onClick = onSave, model = null) else null,
)

@Composable
internal fun FabScope.EditorSaveFab(editor: EditorState? = null) {
    val review = editor?.review != null
    val labelRes = when {
        review -> Res.string.editor_review
        editor?.deleted != null -> Res.string.editor_save_as_new
        editor?.saveFeedback == EditorState.SaveFeedback.SaveAgain -> Res.string.editor_save_again
        else -> Res.string.save
    }
    val label = stringResource(labelRes)
    ShortcutTooltip(editorSaveShortcut) {
        DefaultFab(
            icon = {
                Icon(
                    imageVector = if (review) Icons.Outlined.RateReview else Icons.Outlined.Save,
                    // The extended FAB excludes its animated text from accessibility semantics.
                    contentDescription = label,
                )
            },
            text = { Text(label) },
        )
    }
}
