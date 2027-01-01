package com.artemchep.keyguard.feature.detail

import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import org.koin.core.scope.Scope

data class DetailColors(
    val content: Color = Color.Unspecified,
    val disabled: Color = Color.Unspecified,
)

/** The palette and the settings that decide how the rows of a detail look. */
internal data class DetailDisplay(
    val colors: DetailColors,
    val appIcons: Boolean,
    val websiteIcons: Boolean,
    val markdown: Boolean,
)

internal fun Scope.detailDisplay(colors: Flow<DetailColors>) = detailDisplay(
    colors = colors,
    appIcons = get<GetAppIcons>()(),
    websiteIcons = get<GetWebsiteIcons>()(),
    markdown = get<GetMarkdown>()(),
)

internal fun detailDisplay(
    colors: Flow<DetailColors>,
    appIcons: Flow<Boolean>,
    websiteIcons: Flow<Boolean>,
    markdown: Flow<Boolean>,
): Flow<DetailDisplay> = combine(colors, appIcons, websiteIcons, markdown) { palette, apps, websites, notes ->
    DetailDisplay(
        colors = palette,
        appIcons = apps,
        websiteIcons = websites,
        markdown = notes,
    )
}.distinctUntilChanged()
