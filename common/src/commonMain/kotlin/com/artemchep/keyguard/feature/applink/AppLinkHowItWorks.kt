package com.artemchep.keyguard.feature.applink

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesInfoSection
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_how_pair_text
import com.artemchep.keyguard.res.app_link_how_pair_title
import com.artemchep.keyguard.res.app_link_how_privacy_text
import com.artemchep.keyguard.res.app_link_how_privacy_title
import com.artemchep.keyguard.res.app_link_how_security_text
import com.artemchep.keyguard.res.app_link_how_security_title
import com.artemchep.keyguard.res.app_link_how_sync_text
import com.artemchep.keyguard.res.app_link_how_sync_title
import com.artemchep.keyguard.res.app_link_relay_how_text
import com.artemchep.keyguard.res.app_link_relay_how_title
import com.artemchep.keyguard.res.app_link_relay_sees_text
import com.artemchep.keyguard.res.app_link_relay_sees_title
import org.jetbrains.compose.resources.StringResource

/** How linked devices work, a title and a text each. */
private val appLinkHowItWorks: List<Pair<StringResource, StringResource>>
    get() = listOf(
        Res.string.app_link_how_pair_title to Res.string.app_link_how_pair_text,
        Res.string.app_link_how_sync_title to Res.string.app_link_how_sync_text,
        Res.string.app_link_how_privacy_title to Res.string.app_link_how_privacy_text,
        Res.string.app_link_how_security_title to Res.string.app_link_how_security_text,
    )

/** How the relay is used, and what it learns, a title and a text each. */
internal val appLinkRelayInfo: List<Pair<StringResource, StringResource>>
    get() = listOf(
        Res.string.app_link_relay_how_title to Res.string.app_link_relay_how_text,
        Res.string.app_link_relay_sees_title to Res.string.app_link_relay_sees_text,
    )

/** How linked devices work, as the info notes of the backups and feedback screens. */
@Composable
internal fun AppLinkHowItWorks() {
    KeyguardDevicesInfoSection(
        notes = appLinkHowItWorks,
    )
}
