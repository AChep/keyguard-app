package com.artemchep.keyguard.feature.home.settings.autofill

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.home.settings.Setting
import com.artemchep.keyguard.feature.home.settings.SettingPaneContent
import com.artemchep.keyguard.feature.home.settings.SettingPaneItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.stringResource

@Composable
fun AutofillSettingsScreen() {
    val items = rememberSettingsAutofillItems()
    SettingPaneContent(
        title = stringResource(Res.string.settings_autofill_header_title),
        items = items,
    )
}

@Composable
fun rememberSettingsAutofillItems(
): ImmutableList<SettingPaneItem> {
    return remember {
        val credential = SettingPaneItem.Group(
            key = "credential",
            list = persistentListOf(
                SettingPaneItem.Item(Setting.CREDENTIAL_PROVIDER),
            ),
        )
        // Desktop fills through the browser extension, plus the passkey
        // provider on Windows; the other options configure Android services.
        if (CurrentPlatform is Platform.Desktop) {
            return@remember desktopAutofillItems(credential)
        }
        persistentListOf(
            credential,
            SettingPaneItem.Group(
                key = "autofill",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.AUTOFILL),
                ),
            ),
            SettingPaneItem.Group(
                key = "general",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.AUTOFILL_DEFAULT_MATCH_DETECTION),
                    SettingPaneItem.Item(Setting.AUTOFILL_INLINE_SUGGESTIONS),
                    SettingPaneItem.Item(Setting.AUTOFILL_MANUAL_SELECTION),
                    SettingPaneItem.Item(Setting.AUTOFILL_RESPECT_AUTOFILL_OFF),
                ),
            ),
            SettingPaneItem.Group(
                key = "totp",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.AUTOFILL_COPY_TOTP),
                    SettingPaneItem.Item(Setting.CLIPBOARD_AUTO_REFRESH),
                    SettingPaneItem.Item(Setting.CLIPBOARD_NOTIFICATION_SETTINGS),
                ),
            ),
            SettingPaneItem.Group(
                key = "save",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.AUTOFILL_SAVE_REQUEST),
                    SettingPaneItem.Item(Setting.AUTOFILL_SAVE_URI),
                ),
            ),
            SettingPaneItem.Group(
                key = "other",
                list = persistentListOf(
                    SettingPaneItem.Item(Setting.AUTOFILL_BLOCK_URI),
                    SettingPaneItem.Item(Setting.AUTOFILL_PRIVILEGED_APPS),
                    SettingPaneItem.Item(Setting.AUTOFILL_PASSKEYS),
                    SettingPaneItem.Item(Setting.AUTOFILL_PASSWORDS),
                ),
            ),
            autofillKeyboardGroup(),
        )
    }
}

/** Keyguard's fill keyboard, an Android input method. */
private fun autofillKeyboardGroup() = SettingPaneItem.Group(
    key = "autofill_keyboard",
    title = TextHolder.Res(Res.string.pref_item_autofill_keyboard_title),
    list = persistentListOf(
        SettingPaneItem.Item(Setting.AUTOFILL_KEYBOARD),
        SettingPaneItem.Item(Setting.AUTOFILL_KEYBOARD_MOVE_TO_NEXT_FIELD),
        SettingPaneItem.Item(Setting.AUTOFILL_KEYBOARD_SWITCH_BACK),
    ),
)

private fun desktopAutofillItems(
    credential: SettingPaneItem.Group,
): ImmutableList<SettingPaneItem> = persistentListOf(
    credential,
    SettingPaneItem.Group(
        key = "browser_extension",
        list = persistentListOf(
            SettingPaneItem.Item(Setting.BROWSER_EXTENSION_SETTINGS),
        ),
    ),
    SettingPaneItem.Group(
        key = "general",
        list = persistentListOf(
            SettingPaneItem.Item(Setting.AUTOFILL_DEFAULT_MATCH_DETECTION),
        ),
    ),
    SettingPaneItem.Group(
        key = "totp",
        list = persistentListOf(
            SettingPaneItem.Item(Setting.AUTOFILL_COPY_TOTP),
        ),
    ),
    SettingPaneItem.Group(
        key = "other",
        list = persistentListOf(
            SettingPaneItem.Item(Setting.AUTOFILL_BLOCK_URI),
        ),
    ),
)
