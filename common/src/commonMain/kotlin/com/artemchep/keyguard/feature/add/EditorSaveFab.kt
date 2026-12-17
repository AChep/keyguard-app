package com.artemchep.keyguard.feature.add

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.feature.add.keyboard.editorSaveShortcut
import com.artemchep.keyguard.res.Res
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
internal fun FabScope.EditorSaveFab() {
    ShortcutTooltip(editorSaveShortcut) {
        DefaultFab(
            icon = {
                Icon(
                    imageVector = Icons.Outlined.Save,
                    contentDescription = null,
                )
            },
            text = {
                Text(stringResource(Res.string.save))
            },
        )
    }
}
