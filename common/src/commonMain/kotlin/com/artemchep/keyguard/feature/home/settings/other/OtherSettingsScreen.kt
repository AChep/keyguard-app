package com.artemchep.keyguard.feature.home.settings.other

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.home.settings.Setting
import com.artemchep.keyguard.feature.home.settings.SettingPaneContent
import com.artemchep.keyguard.feature.home.settings.SettingPaneItem
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.stringResource

@Composable
fun OtherSettingsScreen() {
    val items = rememberSettingsOtherItems()
    SettingPaneContent(
        title = stringResource(Res.string.settings_other_header_title),
        items = items,
    )
}

@Composable
fun rememberSettingsOtherItems(
): ImmutableList<SettingPaneItem> {
    return remember {
        persistentListOf(
            SettingPaneItem.Group(
                key = "features",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.FEATURES_OVERVIEW),
                ),
            ),
            SettingPaneItem.Group(
                key = "other",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.URL_OVERRIDE),
                    SettingPaneItem.Item(Setting.WEBDAV_TRANSACTIONS),
                    SettingPaneItem.Item(Setting.ATTACHMENTS_OFFLINE_ALL),
                    SettingPaneItem.Item(Setting.ATTACHMENTS_OFFLINE_MAX_SIZE),
                    SettingPaneItem.Item(Setting.ATTACHMENTS_OFFLINE_NETWORK),
                    SettingPaneItem.Item(Setting.NETWORK_PROXY),
                    SettingPaneItem.Item(Setting.AUTOTYPE_SPEED),
                    SettingPaneItem.Item(Setting.KEYBOARD_SHORTCUTS),
                ),
            ),
            SettingPaneItem.Group(
                key = "security",
                list = persistentListOf(
//                    SettingPaneItem.Item(Setting.CRASHLYTICS),
                    SettingPaneItem.Item(Setting.DATA_SAFETY),
                    SettingPaneItem.Item(Setting.PERMISSION_DETAILS),
                    SettingPaneItem.Item(Setting.LOGS),
                ),
            ),
            SettingPaneItem.Group(
                key = "social",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.RATE_APP),
                    SettingPaneItem.Item(Setting.ABOUT_TEAM),
                    SettingPaneItem.Item(Setting.REDDIT),
                    SettingPaneItem.Item(Setting.GITHUB),
                    SettingPaneItem.Item(Setting.CROWDIN),
                    SettingPaneItem.Item(Setting.FEEDBACK_APP),
                    SettingPaneItem.Item(Setting.OPEN_SOURCE_LICENSES),
                    SettingPaneItem.Item(Setting.PRIVACY_POLICY),
                ),
            ),
            SettingPaneItem.Group(
                key = "updates",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.APP_UPDATE_LEVEL),
                    SettingPaneItem.Item(Setting.APP_UPDATE_DELAY),
                ),
            ),
            SettingPaneItem.Item(Setting.ABOUT_APP),
            SettingPaneItem.Item(Setting.ABOUT_APP_BUILD_DATE),
            SettingPaneItem.Item(Setting.ABOUT_APP_BUILD_REF),
            SettingPaneItem.Item(Setting.ABOUT_APP_CHANGELOG),
        )
    }
}
