package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_sending_empty
import com.artemchep.keyguard.res.native_sync_changes_plural
import com.artemchep.keyguard.res.native_sync_oldest
import com.artemchep.keyguard.res.native_sync_oldest_just_now
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.theme.selectedContainer
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeTransferRow(
    icon: ImageVector,
    title: String,
    detail: String? = null,
    chosen: Boolean? = null,
    onClick: (() -> Unit)? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    val large = LocalDensity.current.fontScale > 1.4f
    FlatItemSimpleExpressive(
        rowModifier = Modifier.semantics(mergeDescendants = true) {
            if (chosen != null) selected = chosen
        },
        backgroundColor = if (chosen == true) MaterialTheme.colorScheme.selectedContainer else Color.Unspecified,
        leading = if (large) {
            null
        } else {
            { Icon(icon, contentDescription = null) }
        },
        title = { Text(title, style = LocalTextStyle.current.withContentDirection()) },
        text = if (detail != null || extra != null) {
            {
                if (detail != null) {
                    Text(
                        text = detail,
                        style = LocalTextStyle.current.withContentDirection(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                extra?.invoke()
            }
        } else {
            null
        },
        trailing = onClick?.let { { ChevronIcon() } },
        enabled = true,
        onClick = onClick,
    )
}

@Composable
internal fun changeCount(count: Int): String =
    pluralStringResource(Res.plurals.native_sync_changes_plural, count, count)

@Composable
internal fun NativeTransferState.Summary.label(): String {
    if (count == 0) return stringResource(Res.string.native_sending_empty)
    val changes = changeCount(count)
    return oldest?.let { time ->
        val age = rememberLocalizedRelativeTime(
            instant = time,
            format = Res.string.native_sync_oldest,
            justNow = Res.string.native_sync_oldest_just_now,
        )
        stringResource(Res.string.generic_detail_pair, changes, age)
    } ?: changes
}
