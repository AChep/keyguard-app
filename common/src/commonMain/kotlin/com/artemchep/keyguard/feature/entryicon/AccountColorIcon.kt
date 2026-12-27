package com.artemchep.keyguard.feature.entryicon

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.feature.home.vault.component.rememberSecretAccentColor

@Composable
internal fun AccountColorIcon(
    icons: AccountIcons,
    colors: AccentColors,
    modifier: Modifier = Modifier.size(24.dp),
) {
    val bitmap = icons.effective?.let { rememberEntryImageBitmap(it) }
    if (bitmap != null) {
        EntryImageView(bitmap, modifier.clip(CircleShape))
    } else {
        val color = rememberSecretAccentColor(colors.light, colors.dark)
        Box(modifier.background(color, CircleShape))
    }
}
