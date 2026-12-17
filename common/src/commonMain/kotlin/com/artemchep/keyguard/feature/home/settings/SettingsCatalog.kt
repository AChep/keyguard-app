package com.artemchep.keyguard.feature.home.settings

import com.artemchep.keyguard.common.service.flavor.FlavorConfig
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.platform.util.hasAutofill
import com.artemchep.keyguard.platform.util.hasSubscription
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.platform.util.hasWebPurchase
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.browser_extension_autofill_windows_text
import com.artemchep.keyguard.res.browser_extension_title
import com.artemchep.keyguard.res.pref_item_app_link_text
import com.artemchep.keyguard.res.pref_item_app_link_title
import com.artemchep.keyguard.res.pref_item_appearance_text
import com.artemchep.keyguard.res.pref_item_appearance_title
import com.artemchep.keyguard.res.pref_item_autofill_text
import com.artemchep.keyguard.res.pref_item_autofill_title
import com.artemchep.keyguard.res.pref_item_automatic_backups_text
import com.artemchep.keyguard.res.pref_item_automatic_backups_title
import com.artemchep.keyguard.res.pref_item_behavior_desktop_text
import com.artemchep.keyguard.res.pref_item_behavior_mobile_text
import com.artemchep.keyguard.res.pref_item_behavior_portable_text
import com.artemchep.keyguard.res.pref_item_behavior_title
import com.artemchep.keyguard.res.pref_item_dev_text
import com.artemchep.keyguard.res.pref_item_dev_title
import com.artemchep.keyguard.res.pref_item_developer_text
import com.artemchep.keyguard.res.pref_item_developer_title
import com.artemchep.keyguard.res.pref_item_notifications_text
import com.artemchep.keyguard.res.pref_item_notifications_title
import com.artemchep.keyguard.res.pref_item_other_text
import com.artemchep.keyguard.res.pref_item_other_title
import com.artemchep.keyguard.res.pref_item_security_text
import com.artemchep.keyguard.res.pref_item_security_title
import com.artemchep.keyguard.res.pref_item_subscription_text
import com.artemchep.keyguard.res.pref_item_subscription_title
import com.artemchep.keyguard.res.pref_item_watchtower_text
import com.artemchep.keyguard.res.pref_item_watchtower_title
import org.jetbrains.compose.resources.StringResource

/** Stable destinations; renderers supply their own routes and icons. */
enum class SettingsDestination(val id: String) {
    SUBSCRIPTION("subscription"),
    AUTOFILL("autofill"),
    SECURITY("security"),
    AUTOMATIC_BACKUPS("automatic_backups"),
    APP_LINK("app_link"),
    DEVELOPER("developer"),
    WATCHTOWER("watchtower"),
    NOTIFICATIONS("notifications"),
    DISPLAY("display"),
    BEHAVIOR("behavior"),
    DEBUG("debug"),
    ABOUT("about"),
}

sealed interface SettingsCatalogItem {
    val id: String

    /** Starts a group of actions, set apart by spacing only. */
    data class Section(
        override val id: String,
    ) : SettingsCatalogItem

    data class Action(
        val destination: SettingsDestination,
        val title: StringResource,
        val text: StringResource,
    ) : SettingsCatalogItem {
        override val id: String get() = destination.id
    }
}

/**
 * Ordering, grouping and visibility shared by the Compose and native settings lists.
 * A group with no visible actions is left out with its section.
 */
// One entry per destination.
@Suppress("LongMethod")
fun settingsCatalog(
    config: FlavorConfig,
    platform: Platform = CurrentPlatform,
    release: Boolean = isRelease,
    includePremium: Boolean = platform.hasSubscription(config) || platform.hasWebPurchase(config),
    includeAutofill: Boolean = platform.hasAutofill() || !release,
    includeWatchtower: Boolean = true,
    includeDeveloper: Boolean = true,
    includeNotifications: Boolean = !release,
    includeDebug: Boolean = !release,
    includeAutomaticBackups: Boolean = (platform is Platform.Desktop || platform is Platform.Mobile.Android) &&
        (!platform.hasWatch() || !release),
    // A watch never links its app.
    includeAppLink: Boolean = !platform.hasWatch(),
    // A watch keeps its few behavior options under Appearance.
    includeBehavior: Boolean = !platform.hasWatch(),
    portable: Boolean = isPortable,
): List<SettingsCatalogItem> = listOf(
    group(
        id = "section.premium",
        SettingsCatalogItem.Action(
            destination = SettingsDestination.SUBSCRIPTION,
            title = Res.string.pref_item_subscription_title,
            text = Res.string.pref_item_subscription_text,
        ).takeIf { includePremium },
    ),
    group(
        id = "section.protection",
        SettingsCatalogItem.Action(
            destination = SettingsDestination.AUTOFILL,
            title = Res.string.pref_item_autofill_title,
            text = autofillDescription(platform),
        ).takeIf { includeAutofill && !portable },
        SettingsCatalogItem.Action(
            destination = SettingsDestination.SECURITY,
            title = Res.string.pref_item_security_title,
            text = Res.string.pref_item_security_text,
        ),
        SettingsCatalogItem.Action(
            destination = SettingsDestination.WATCHTOWER,
            title = Res.string.pref_item_watchtower_title,
            text = Res.string.pref_item_watchtower_text,
        ).takeIf { includeWatchtower },
    ),
    group(
        id = "section.data",
        SettingsCatalogItem.Action(
            destination = SettingsDestination.AUTOMATIC_BACKUPS,
            title = Res.string.pref_item_automatic_backups_title,
            text = Res.string.pref_item_automatic_backups_text,
        ).takeIf { includeAutomaticBackups && !portable },
        SettingsCatalogItem.Action(
            destination = SettingsDestination.APP_LINK,
            title = Res.string.pref_item_app_link_title,
            text = Res.string.pref_item_app_link_text,
        ).takeIf { includeAppLink },
    ),
    group(
        id = "section.app",
        SettingsCatalogItem.Action(
            destination = SettingsDestination.DISPLAY,
            title = Res.string.pref_item_appearance_title,
            text = Res.string.pref_item_appearance_text,
        ),
        SettingsCatalogItem.Action(
            destination = SettingsDestination.BEHAVIOR,
            title = Res.string.pref_item_behavior_title,
            text = when {
                portable -> Res.string.pref_item_behavior_portable_text
                platform is Platform.Desktop -> Res.string.pref_item_behavior_desktop_text
                else -> Res.string.pref_item_behavior_mobile_text
            },
        ).takeIf { includeBehavior },
        SettingsCatalogItem.Action(
            destination = SettingsDestination.NOTIFICATIONS,
            title = Res.string.pref_item_notifications_title,
            text = Res.string.pref_item_notifications_text,
        ).takeIf { includeNotifications },
    ),
    group(
        id = "section.developer",
        SettingsCatalogItem.Action(
            destination = SettingsDestination.DEVELOPER,
            title = Res.string.pref_item_developer_title,
            text = Res.string.pref_item_developer_text,
        ).takeIf { includeDeveloper && !portable },
        SettingsCatalogItem.Action(
            destination = SettingsDestination.DEBUG,
            title = Res.string.pref_item_dev_title,
            text = Res.string.pref_item_dev_text,
        ).takeIf { includeDebug },
    ),
    group(
        id = "section.about",
        SettingsCatalogItem.Action(
            destination = SettingsDestination.ABOUT,
            title = Res.string.pref_item_other_title,
            text = Res.string.pref_item_other_text,
        ),
    ),
).flatten()

private fun group(
    id: String,
    vararg actions: SettingsCatalogItem.Action?,
): List<SettingsCatalogItem> {
    val visibleActions = actions.filterNotNull()
    if (visibleActions.isEmpty()) {
        return emptyList()
    }
    return listOf(SettingsCatalogItem.Section(id = id)) + visibleActions
}

private fun autofillDescription(platform: Platform): StringResource = when (platform) {
    // The browser extension, plus the passkey provider on Windows.
    Platform.Desktop.Windows -> Res.string.browser_extension_autofill_windows_text
    is Platform.Desktop.Linux,
    is Platform.Desktop.MacOS.Jvm,
    -> Res.string.browser_extension_title

    else -> Res.string.pref_item_autofill_text
}
