package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.vault_view_protected_uris_title
import com.artemchep.keyguard.res.vault_view_reveal_protected_uris_action
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun VaultViewStatusItem(
    modifier: Modifier = Modifier,
    item: VaultViewItem.Status,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val density = LocalDensity.current
    val largeText = density.fontScale >= 1.6f
    val style = if (largeText) typography.bodyLarge else typography.bodyMedium
    // Keep the row steady when a two-line message changes to a loading label.
    val minHeight = if (largeText) with(density) { style.lineHeight.toDp() * 2 } else 0.dp
    FlatItemLayoutExpressive(
        modifier = modifier,
        rowModifier = if (item.action != null) Modifier.semantics { role = Role.Button } else Modifier,
        shapeState = item.shapeState,
        enabled = true,
        onClick = item.action?.onClick,
        content = {
            Box(Modifier.heightIn(min = minHeight), contentAlignment = Alignment.CenterStart) {
                Text(
                    text = item.text,
                    style = style.copy(textDirection = TextDirection.Content),
                    color = if (item.error) colors.error else colors.onSurfaceVariant,
                )
            }
        },
        trailing = item.action?.let { action ->
            {
                Text(
                    modifier = Modifier.widthIn(max = 144.dp),
                    text = action.title,
                    style = typography.labelLarge,
                    color = colors.primary,
                )
            }
        },
    )
}

@Preview
@Composable
private fun ProtectedLinksPreview() {
    WizardPreview {
        VaultViewStatusItem(
            item = VaultViewItem.Status(
                id = "link.reveal",
                text = stringResource(Res.string.vault_view_protected_uris_title),
                action = VaultViewItem.Status.Action(
                    title = stringResource(Res.string.vault_view_reveal_protected_uris_action),
                    onClick = {},
                ),
            ),
        )
    }
}
