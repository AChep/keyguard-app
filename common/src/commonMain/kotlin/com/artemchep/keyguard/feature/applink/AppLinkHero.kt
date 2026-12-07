package com.artemchep.keyguard.feature.applink

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesAloneHero
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_hero_text
import com.artemchep.keyguard.res.app_link_hero_title
import org.jetbrains.compose.resources.stringResource

/** This device, waiting for another one, and what linking devices does. */
@Composable
internal fun AppLinkUnlinkedHero() {
    KeyguardDevicesAloneHero(
        title = stringResource(Res.string.app_link_hero_title),
        text = stringResource(Res.string.app_link_hero_text),
    )
}
