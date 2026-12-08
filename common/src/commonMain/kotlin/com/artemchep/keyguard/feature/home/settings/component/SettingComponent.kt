package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.settings.KgAction
import com.artemchep.keyguard.feature.home.settings.KgPicker
import com.artemchep.keyguard.feature.home.settings.LocalSettingItemShape
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.pref_item_color_scheme_title
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.theme.Dimens
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.stringResource
import kotlin.reflect.KClass

typealias SettingComponent = Flow<SettingIi?>

data class SettingIi(
    val platformClasses: List<KClass<out Platform>> = emptyList(),
    val search: Search? = null,
    val content: @Composable () -> Unit,
) {
    data class Search(
        val group: String,
        val tokens: List<String>,
    )
}

/**
 * Search consumes the setting providers directly, without the pane's
 * platform filter, so check the platform before resolving the service.
 */
internal inline fun platformSettingProvider(
    platformClasses: List<KClass<out Platform>>,
    provider: () -> SettingComponent,
): SettingComponent {
    if (!platformClasses.includesCurrentPlatform()) return flowOf(null)
    return provider()
}

internal fun List<KClass<out Platform>>.includesCurrentPlatform(): Boolean =
    any { it.isInstance(CurrentPlatform) }

@Composable
fun getSettingsButtonStartPadding(): Dp {
    return Dimens.contentPadding + 28.dp
}

@Composable
fun getSettingsTextStartPadding(): Dp {
    return Dimens.contentPadding + 40.dp
}

@Composable
fun SettingListItem(
    title: String,
    text: String? = null,
) {
    LocalSettingPaneComponents.current.KgAction(
        icon = null,
        title = title,
        text = text,
    )
}
