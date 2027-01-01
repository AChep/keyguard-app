package com.artemchep.keyguard.wear.feature.vault.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDirection
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.wear.ui.WearListCard

@Composable
internal fun WearVaultViewStatusItem(
    modifier: Modifier = Modifier,
    item: VaultViewItem.Status,
    transformation: SurfaceTransformation? = null,
) {
    WearListCard(
        modifier = modifier.fillMaxWidth(),
        text = {
            Text(
                text = item.text,
                color = if (item.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
            )
            item.action?.let { action ->
                Text(
                    text = action.title,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        },
        onClick = item.action?.onClick,
        transformation = transformation,
    )
}
