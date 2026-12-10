package com.artemchep.keyguard.feature.auth.keepass

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

/**
 * The key file of a KeePass database, below its password field: the picked
 * file, then the buttons to pick, replace or clear it. The password field
 * takes [ShapeState.START] while a file is picked, so that the two join.
 */
@Composable
internal fun KeePassKeyFileContent(
    state: KeePassLoginState.FileItem,
) {
    ExpandedIfNotEmpty(state.file) { file ->
        KeePassKeyFileRow(
            file = file,
        )
    }
    FlowRow(
        modifier = Modifier
            .padding(top = 8.dp)
            .padding(horizontal = Dimens.buttonHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val text = if (state.file != null) {
            stringResource(Res.string.replace_key_file)
        } else {
            stringResource(Res.string.select_key_file)
        }
        KeePassKeyFileButton(
            icon = Icons.Outlined.Key,
            secondaryIcon = Icons.Outlined.FileOpen,
            text = text,
            onClick = state.onClick,
        )
        val onClear = state.onClear
        if (state.file != null && onClear != null) {
            KeePassKeyFileButton(
                icon = Icons.Outlined.Clear,
                text = stringResource(Res.string.clear_file),
                onClick = onClear,
            )
        }
    }
}

@Composable
private fun KeePassKeyFileRow(
    file: KeePassLoginState.FileItem.File,
) {
    FlatSurfaceExpressive(
        modifier = Modifier
            .padding(
                top = 2.dp,
            ),
        shapeState = ShapeState.END,
    ) {
        Row(
            modifier = Modifier
                .padding(
                    horizontal = Dimens.contentPadding,
                    vertical = 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                modifier = Modifier
                    .weight(1f),
                text = file.name.orEmpty(),
                fontFamily = FontFamily.Monospace,
            )
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
            val size = remember(file.size) {
                file.size
                    ?.let(::humanReadableByteCountSI)
            }
            Text(
                text = size.orEmpty(),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelMedium,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun KeePassKeyFileButton(
    icon: ImageVector,
    secondaryIcon: ImageVector? = null,
    text: String,
    onClick: () -> Unit,
) {
    val updatedOnClick by rememberUpdatedState(onClick)
    Button(
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.outlinedButtonColors(),
        border = ButtonDefaults.outlinedButtonBorder(),
        onClick = {
            updatedOnClick()
        },
    ) {
        IconBox(
            main = icon,
            secondary = secondaryIcon,
        )
        Spacer(
            modifier = Modifier
                .width(Dimens.buttonIconPadding),
        )
        Text(
            modifier = Modifier
                .animateContentSize(),
            text = text,
        )
    }
}
