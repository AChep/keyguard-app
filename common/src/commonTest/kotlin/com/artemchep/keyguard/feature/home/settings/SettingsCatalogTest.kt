package com.artemchep.keyguard.feature.home.settings

import com.artemchep.keyguard.common.service.flavor.FlavorConfig
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.util.hasSubscription
import com.artemchep.keyguard.platform.util.hasWebPurchase
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.browser_extension_autofill_windows_text
import com.artemchep.keyguard.res.browser_extension_title
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsCatalogTest {
    @Test
    fun portableDesktopOffersSecretScansWithoutHostIntegrations() {
        val ids = settingsCatalog(
            config = FlavorConfig(isFreeAsBeer = true),
            platform = Platform.Desktop.Windows,
            release = true,
            portable = true,
        ).map { it.id }
        assertFalse("autofill" in ids)
        assertTrue(ids.containsAll(listOf("security", "behavior", "watchtower", "automatic_backups", "developer")))
        assertTrue(portableSettingAvailable(Setting.PLAINTEXT_SSH_KEY_SCAN))
        assertTrue(portableSettingAvailable(Setting.PLAINTEXT_DOTENV_SCAN))
        val hidden = listOf(
            Setting.SSH_SETTINGS, Setting.GPG_SETTINGS, Setting.CLI_SETTINGS, Setting.ENVIRONMENTS,
            Setting.AGENT_HISTORY_RETENTION, Setting.CONNECTED_APPS,
            Setting.SSH_AGENT_SETUP, Setting.GPG_AGENT, Setting.CLI, Setting.ENVIRONMENTS_MCP,
            Setting.BROWSER_EXTENSION_CONNECTORS, Setting.CREDENTIAL_PROVIDER, Setting.BIOMETRIC,
            Setting.LAUNCH_AT_LOGIN, Setting.START_IN_BACKGROUND, Setting.CLOSE_TO_TRAY, Setting.VAULT_PERSIST,
        )
        assertTrue(hidden.none(::portableSettingAvailable))
        assertTrue(portableSettingAvailable(Setting.YUBIKEY_UNLOCK))
        assertTrue(portableSettingAvailable(Setting.VAULT_LOCK_AFTER_TIMEOUT))
    }

    @Test
    fun `Android offers Premium through the web on direct builds and the store on Play builds`() {
        val phone = Platform.Mobile.Android(isChromebook = false, isWatch = false, sdk = 35)
        val direct = FlavorConfig(isFreeAsBeer = true)
        val play = FlavorConfig(isFreeAsBeer = false)
        for (config in listOf(direct, play)) {
            val items = settingsCatalog(config, platform = phone, release = true)
            assertEquals(listOf("section.premium", "subscription"), items.take(2).map { it.id })
            assertTrue(items.any { it.id == "app_link" })
        }
        assertTrue(phone.hasWebPurchase(direct))
        assertFalse(phone.hasSubscription(direct))
        assertFalse(phone.hasWebPurchase(play))
        assertTrue(phone.hasSubscription(play))
    }

    @Test
    fun `native iOS groups the routes in a fixed order`() {
        val items = settingsCatalog(
            config = FlavorConfig(isFreeAsBeer = false),
            platform = Platform.Mobile.Ios.Native,
            release = true,
            includeDeveloper = false,
            includeAutomaticBackups = true,
        )
        assertEquals(
            listOf(
                "section.premium", "subscription",
                "section.protection", "autofill", "security", "watchtower",
                "section.data", "automatic_backups", "app_link",
                "section.app", "display", "behavior",
                "section.about", "about",
            ),
            items.map { it.id },
        )
    }

    @Test
    fun `release watches hide unavailable features and debug overrides remain available`() {
        val platform = Platform.Mobile.Android(isChromebook = false, isWatch = true, sdk = 35)
        fun ids(release: Boolean) = settingsCatalog(
            config = FlavorConfig(isFreeAsBeer = true),
            platform = platform,
            release = release,
        ).map { it.id }

        val releaseIds = ids(true)
        assertFalse("subscription" in releaseIds)
        assertFalse("section.premium" in releaseIds)
        assertFalse("autofill" in releaseIds)
        assertFalse("automatic_backups" in releaseIds)
        assertFalse("debug" in releaseIds)
        val debugIds = ids(false)
        assertTrue(debugIds.containsAll(listOf("autofill", "automatic_backups", "debug", "notifications")))
        // A watch never links its app.
        assertFalse("app_link" in releaseIds)
        assertFalse("app_link" in debugIds)
        // A watch keeps its behavior options under Appearance.
        assertFalse("behavior" in releaseIds)
        assertFalse("behavior" in debugIds)
    }

    @Test
    fun `release Windows offers autofill settings for its browser extension and passkey provider`() {
        val items = settingsCatalog(
            config = FlavorConfig(isFreeAsBeer = true),
            platform = Platform.Desktop.Windows,
            release = true,
        )
        val autofill = items.filterIsInstance<SettingsCatalogItem.Action>()
            .single { it.destination == SettingsDestination.AUTOFILL }
        assertEquals(Res.string.browser_extension_autofill_windows_text, autofill.text)
    }

    @Test
    fun `release desktop apps offer autofill settings for the browser extension`() {
        val platforms = listOf(
            Platform.Desktop.Linux(isFlatpak = false),
            Platform.Desktop.Linux(isFlatpak = true),
            Platform.Desktop.MacOS.Jvm(majorVersion = 26),
        )
        platforms.forEach { platform ->
            val autofill = settingsCatalog(
                config = FlavorConfig(isFreeAsBeer = true),
                platform = platform,
                release = true,
            ).filterIsInstance<SettingsCatalogItem.Action>()
                .single { it.destination == SettingsDestination.AUTOFILL }
            assertEquals(Res.string.browser_extension_title, autofill.text)
        }
        // An unknown desktop has no browser extension.
        val other = settingsCatalog(
            config = FlavorConfig(isFreeAsBeer = true),
            platform = Platform.Desktop.Other,
            release = true,
        )
        assertFalse(other.any { it.id == "autofill" })
    }

    @Test
    fun `desktop offers premium for web purchases unless the flavor is free`() {
        val platforms = listOf(
            Platform.Desktop.Linux(isFlatpak = false),
            Platform.Desktop.Windows,
            Platform.Desktop.MacOS.Jvm(majorVersion = 26),
        )
        platforms.forEach { platform ->
            fun ids(free: Boolean) = settingsCatalog(
                config = FlavorConfig(isFreeAsBeer = free),
                platform = platform,
                release = true,
            ).map { it.id }

            assertEquals(listOf("section.premium", "subscription"), ids(free = false).take(2))
            assertFalse("subscription" in ids(free = true))
        }
    }

    @Test
    fun `host capability overrides only remove their own routes`() {
        val items = settingsCatalog(
            config = FlavorConfig(isFreeAsBeer = false),
            platform = Platform.Desktop.MacOS.Native(majorVersion = 26),
            release = true,
            includeAutofill = false,
            includeWatchtower = false,
            includeDeveloper = false,
            includeAutomaticBackups = false,
            includeAppLink = false,
            includeBehavior = false,
        )
        // A group whose routes are all removed loses its section too.
        assertEquals(
            listOf(
                "section.protection", "security",
                "section.app", "display",
                "section.about", "about",
            ),
            items.map { it.id },
        )
    }
}
