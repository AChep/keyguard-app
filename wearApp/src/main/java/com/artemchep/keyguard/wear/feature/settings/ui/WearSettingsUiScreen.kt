package com.artemchep.keyguard.wear.feature.settings.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.home.settings.behavior.rememberSettingsBehaviorItems
import com.artemchep.keyguard.feature.home.settings.display.rememberSettingsUiItems
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.settings_appearance_header_title
import com.artemchep.keyguard.wear.feature.settings.WearSettingsPaneScaffold
import org.jetbrains.compose.resources.stringResource

@Composable
fun WearSettingsUiScreen() {
    val uiItems = rememberSettingsUiItems()
    // A watch has no Behavior category, so its options stay here.
    val behaviorItems = rememberSettingsBehaviorItems()
    val items = remember(uiItems, behaviorItems) {
        uiItems + behaviorItems
    }
    WearSettingsPaneScaffold(
        title = stringResource(Res.string.settings_appearance_header_title),
        items = items,
    )
}
