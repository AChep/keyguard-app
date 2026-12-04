package com.artemchep.keyguard.feature.home.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.icons.KeyguardPremium
import com.artemchep.keyguard.ui.theme.isDark

/**
 * The color of a settings category tile. It does not follow the app's
 * tint, so a category looks the same in every theme. The hues match
 * the native Apple settings list.
 */
enum class SettingsTileColor(
    private val light: Long,
    private val dark: Long,
) {
    BLUE(light = 0xFF2F6FE4, dark = 0xFF4C8DF6),
    GRAY(light = 0xFF7D828C, dark = 0xFF8A909A),
    ORANGE(light = 0xFFE8781A, dark = 0xFFF08F3A),
    RED(light = 0xFFE5484D, dark = 0xFFF0645F),
    GREEN(light = 0xFF2E9E4E, dark = 0xFF3DB463),
    TEAL(light = 0xFF13999E, dark = 0xFF28B2B7),
    PINK(light = 0xFFD9457A, dark = 0xFFEC6394),
    INDIGO(light = 0xFF5856D6, dark = 0xFF7472EE),
    PURPLE(light = 0xFF8E4FD6, dark = 0xFFA876EC),
    BROWN(light = 0xFFA2845E, dark = 0xFFB0916B),
    ;

    @Composable
    fun resolve(): Color = Color(if (MaterialTheme.colorScheme.isDark) dark else light)
}

fun SettingsDestination.tileColor(): SettingsTileColor = when (this) {
    SettingsDestination.SUBSCRIPTION -> SettingsTileColor.PURPLE
    SettingsDestination.AUTOFILL -> SettingsTileColor.BLUE
    SettingsDestination.SECURITY -> SettingsTileColor.GRAY
    SettingsDestination.AUTOMATIC_BACKUPS -> SettingsTileColor.GREEN
    SettingsDestination.APP_LINK -> SettingsTileColor.TEAL
    SettingsDestination.DEVELOPER -> SettingsTileColor.INDIGO
    SettingsDestination.WATCHTOWER -> SettingsTileColor.ORANGE
    SettingsDestination.NOTIFICATIONS -> SettingsTileColor.RED
    SettingsDestination.DISPLAY -> SettingsTileColor.PINK
    SettingsDestination.BEHAVIOR -> SettingsTileColor.GRAY
    SettingsDestination.DEBUG -> SettingsTileColor.BROWN
    SettingsDestination.ABOUT -> SettingsTileColor.BLUE
}

/** The filled icon of a destination's tile; see [icon] for the outlined one. */
fun SettingsDestination.tileIcon(): ImageVector = when (this) {
    SettingsDestination.SUBSCRIPTION -> Icons.Filled.KeyguardPremium
    SettingsDestination.AUTOFILL -> Icons.Filled.AutoAwesome
    SettingsDestination.SECURITY -> Icons.Filled.Lock
    SettingsDestination.AUTOMATIC_BACKUPS -> Icons.Filled.Backup
    SettingsDestination.APP_LINK -> Icons.Filled.Devices
    SettingsDestination.DEVELOPER -> Icons.Filled.Code
    SettingsDestination.WATCHTOWER -> Icons.Filled.Security
    SettingsDestination.NOTIFICATIONS -> Icons.Filled.Notifications
    SettingsDestination.DISPLAY -> Icons.Filled.Palette
    SettingsDestination.BEHAVIOR -> Icons.Filled.Tune
    SettingsDestination.DEBUG -> Icons.Filled.DeveloperBoard
    SettingsDestination.ABOUT -> Icons.Filled.Info
}

/**
 * A white icon on a colored tile. The tile is a rounded
 * square unless the [shape] says otherwise.
 */
@Composable
fun SettingsIconTile(
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = SettingsTileSize,
    // A rounded square if null.
    shape: Shape? = null,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(shape ?: RoundedCornerShape(size * TILE_CORNER_FRACTION))
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            modifier = Modifier
                .size(size * TILE_ICON_FRACTION),
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
        )
    }
}

val SettingsTileSize = 28.dp

private const val TILE_CORNER_FRACTION = 0.25f

private const val TILE_ICON_FRACTION = 0.6f
