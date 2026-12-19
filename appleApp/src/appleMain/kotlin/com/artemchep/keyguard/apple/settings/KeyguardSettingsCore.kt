package com.artemchep.keyguard.apple.settings

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.ListSession
import com.artemchep.keyguard.apple.lists.LicenseListSnapshot
import com.artemchep.keyguard.apple.lists.LocalizationContributorsSnapshot
import com.artemchep.keyguard.apple.lists.LogsSession
import com.artemchep.keyguard.apple.lists.UrlRuleListSnapshot

/**
 * The settings screens: security, AutoFill, appearance, navigation, backups, updates and about.
 * Reached through [KeyguardCore.settings].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardSettingsCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val launchAtLoginController get() = controllers.launchAtLoginController
    private val feedbackController get() = controllers.feedbackController
    private val navigationStackController get() = controllers.navigationStackController
    private val readOnlyListsController get() = controllers.readOnlyListsController
    private val appInformationController get() = controllers.appInformationController
    private val appUpdateController get() = controllers.appUpdateController
    private val staticDataController get() = controllers.staticDataController
    private val securityController get() = controllers.securityController
    private val autofillSettingsController get() = controllers.autofillSettingsController
    private val changePasswordController get() = controllers.changePasswordController
    private val changeKdfController get() = controllers.changeKdfController
    private val debugSettingsController get() = controllers.debugSettingsController
    private val appearanceController get() = controllers.appearanceController
    private val navItemsController get() = controllers.navItemsController
    private val backupsController get() = controllers.backupsController

    // Launch at login (macOS). The shared service reports the actual OS state.

    /** Emits effective registration status, operation progress, and recoverable failures. */
    fun observeLaunchAtLogin(
        onChange: (LaunchAtLoginSnapshot) -> Unit,
    ): KeyguardCancellable = launchAtLoginController.observeLaunchAtLogin(onChange)

    fun setLaunchAtLogin(enabled: Boolean) = launchAtLoginController.setLaunchAtLogin(enabled)

    fun openLoginItemsSettings() = launchAtLoginController.openLoginItemsSettings()

    fun refreshLaunchAtLogin() = launchAtLoginController.refresh()

    /** Each native feedback presentation owns its draft. Sending opens the system mail composer. */
    fun makeFeedbackSession(): FeedbackSession = feedbackController.makeFeedbackSession(
        openUrl = { url -> navigationStackController.openSystemUrl(url) },
    )

    fun observeLicense(
        onChange: (LicenseListSnapshot) -> Unit,
    ): KeyguardCancellable = readOnlyListsController.observeLicense(onChange)

    fun observeLocalizationContributors(
        onChange: (LocalizationContributorsSnapshot) -> Unit,
    ): KeyguardCancellable = readOnlyListsController.observeLocalizationContributors(onChange)

    fun makeLogsSession(): LogsSession = readOnlyListsController.makeLogsSession()

    fun makeUrlBlockListSession(): ListSession<UrlRuleListSnapshot> =
        readOnlyListsController.makeUrlBlockListSession()

    fun makeUrlOverrideListSession(): ListSession<UrlRuleListSnapshot> =
        readOnlyListsController.makeUrlOverrideListSession()

    fun observeAppInformation(
        onChange: (AppInformationSnapshot) -> Unit,
    ): KeyguardCancellable = appInformationController.observeAppInformation(onChange)

    /** Emits `null` when there is no newer release to show. The url is `null` if there is nothing to open. */
    fun observeAppUpdate(
        onChange: (AppUpdateSnapshot?) -> Unit,
    ): KeyguardCancellable = appUpdateController.observeAppUpdate(onChange)

    fun observeAppUpdateSettings(
        onChange: (AppUpdateSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = appUpdateController.observeAppUpdateSettings(onChange)

    fun setAppUpdateLevel(optionId: String) = appUpdateController.setLevel(optionId)

    fun setAppUpdateDelay(optionId: String) = appUpdateController.setDelay(optionId)

    suspend fun loadAboutTeam(): AboutTeamSnapshot = staticDataController.loadAboutTeam()

    suspend fun loadDataSafety(): List<DataSafetyItemSnapshot> = staticDataController.loadDataSafety()

    suspend fun loadSettingsList(): SettingsListSnapshot = staticDataController.loadSettingsList()

    @Throws(Exception::class)
    suspend fun loadSettingsSearch(
        categories: List<SettingsItemSnapshot>,
        biometricTitle: String,
        localeIdentifier: String,
    ): SettingsSearchIndex = staticDataController.loadSettingsSearch(categories, biometricTitle, localeIdentifier)

    // Security settings. Items the common providers hide on Apple — screen-off lock, clipboard
    // auto-refresh, clipboard notifications, screenshots, clear vault (Wear-only) — are intentionally
    // not surfaced here.

    fun observeSecuritySettings(
        onChange: (SecuritySettingsSnapshot) -> Unit,
    ): KeyguardCancellable = securityController.observeSecuritySettings(onChange)

    /** Enabling first shows the system biometric prompt; a cancelled or failed prompt leaves the setting off. */
    fun setBiometricUnlock(value: Boolean) = securityController.setBiometricUnlock(value)

    fun setVaultPersist(value: Boolean) = securityController.setVaultPersist(value)

    fun setVaultLockAfterReboot(value: Boolean) = securityController.setVaultLockAfterReboot(value)

    fun setVaultLockTimeout(optionId: String) = securityController.setVaultLockTimeout(optionId)

    fun setAutoUnlockMethod(value: String) = securityController.setAutoUnlockMethod(value)

    fun setAutoUnlockFallback(value: Boolean) = securityController.setAutoUnlockFallback(value)

    fun setBiometricTimeout(optionId: String) = securityController.setBiometricTimeout(optionId)

    fun setGeneratorHistoryRetention(optionId: String) = securityController.setGeneratorHistoryRetention(optionId)

    fun setClipboardAutoClear(optionId: String) = securityController.setClipboardAutoClear(optionId)

    fun setConcealFields(value: Boolean) = securityController.setConcealFields(value)

    fun setWebsiteIcons(value: Boolean) = securityController.setWebsiteIcons(value)

    fun setGravatar(value: Boolean) = securityController.setGravatar(value)

    // AutoFill settings

    fun observeAutofillSettings(
        onChange: (AutofillSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = autofillSettingsController.observeAutofillSettings(onChange)

    fun setAutofillCopyTotp(value: Boolean) = autofillSettingsController.setCopyTotp(value)

    fun setAutofillSaveRequest(value: Boolean) = autofillSettingsController.setSaveRequest(value)

    fun setAutofillSaveUri(value: Boolean) = autofillSettingsController.setSaveUri(value)

    fun setAutofillDefaultMatchDetection(optionId: String) =
        autofillSettingsController.setDefaultMatchDetection(optionId)

    // Change master password

    fun makeChangePasswordSession(): ChangePasswordSession = changePasswordController.makeChangePasswordSession()

    // Change key derivation

    fun makeChangeKdfSession(): ChangeKdfSession = changeKdfController.makeChangeKdfSession()

    // Development settings. Debug overrides are unavailable in Release builds.

    fun observeDebugSettings(
        onChange: (DebugSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = debugSettingsController.observe(onChange)

    fun setDebugPremium(enabled: Boolean) = debugSettingsController.setPremiumOverride(enabled)

    // Appearance settings. Option ids are variant names ("system" for the default, locale tag for
    // locales). Keep-screen-on is applied by iOS; Android app icons are intentionally not surfaced.

    fun observeAppearanceSettings(
        onChange: (AppearanceSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = appearanceController.observeAppearanceSettings(onChange)

    fun setAmoledDark(value: Boolean) = appearanceController.setAmoledDark(value)

    fun setExpressive(value: Boolean) = appearanceController.setExpressive(value)

    fun setMarkdown(value: Boolean) = appearanceController.setMarkdown(value)

    fun setNavLabel(value: Boolean) = appearanceController.setNavLabel(value)

    fun setUseExternalBrowser(value: Boolean) = appearanceController.setUseExternalBrowser(value)

    fun setWebDavTransactions(value: Boolean) = appearanceController.setWebDavTransactions(value)

    fun setAttachmentsOfflineAll(value: Boolean) = appearanceController.setAttachmentsOfflineAll(value)

    fun setAttachmentsOfflineMaxSize(optionId: String) = appearanceController.setAttachmentsOfflineMaxSize(optionId)

    fun setAttachmentsOfflineNetwork(optionId: String) = appearanceController.setAttachmentsOfflineNetwork(optionId)

    fun setKeepScreenOn(value: Boolean) = appearanceController.setKeepScreenOn(value)

    fun setMinimizeOnCopy(value: Boolean) = appearanceController.setMinimizeOnCopy(value)

    fun setCloseToTray(value: Boolean) = appearanceController.setCloseToTray(value)

    fun setStartInBackground(value: Boolean) = appearanceController.setStartInBackground(value)

    fun setTwoPanelPortrait(value: Boolean) = appearanceController.setTwoPanelPortrait(value)

    fun setTwoPanelLandscape(value: Boolean) = appearanceController.setTwoPanelLandscape(value)

    fun setTheme(optionId: String) = appearanceController.setTheme(optionId)

    fun setFont(optionId: String) = appearanceController.setFont(optionId)

    fun setColors(optionId: String) = appearanceController.setColors(optionId)

    fun setLocale(optionId: String) = appearanceController.setLocale(optionId)

    fun setNavAnimation(optionId: String) = appearanceController.setNavAnimation(optionId)

    /** [onChange] runs on the main thread. */
    fun observeAppPreferences(
        onChange: (AppPreferencesSnapshot) -> Unit,
    ): KeyguardCancellable = appearanceController.observeAppPreferences(onChange)

    /** Invokes [onMinimize] after every clipboard copy made while "Minimize after copying" is on. */
    fun observeMinimizeOnCopy(
        onMinimize: () -> Unit,
    ): KeyguardCancellable = appearanceController.observeMinimizeOnCopy(onMinimize)

    // Navigation items

    /**
     * Observes the resolved top-level navigation sections the SwiftUI shell
     * renders (macOS sidebar / iOS tab bar). Emits the empty snapshot while
     * locked; Swift falls back to the default built-in sections.
     */
    fun observeNavItems(
        onChange: (NavItemsSnapshot) -> Unit,
    ): KeyguardCancellable = navItemsController.observeNavItems(onChange)

    fun observeNavItemsSettings(
        onChange: (NavItemsSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = navItemsController.observeNavItemsSettings(onChange)

    fun toggleNavItemVisibility(key: String) = navItemsController.toggleNavItemVisibility(key)

    fun moveNavItemUp(key: String) = navItemsController.moveNavItemUp(key)

    fun moveNavItemDown(key: String) = navItemsController.moveNavItemDown(key)

    fun removeNavItem(key: String) = navItemsController.removeNavItem(key)

    fun addNavItem(key: String) = navItemsController.addNavItem(key)

    /** Commits a drag-reorder; [keys] is the full row order the user dropped. */
    fun reorderNavItems(keys: List<String>) = navItemsController.reorderNavItems(keys)

    /** Fires the reset flow (native confirmation dialog, then defaults). */
    fun resetNavItems() = navItemsController.resetNavItems()

    // Automatic backups

    fun observeBackupSettings(
        onChange: (BackupSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = backupsController.observeBackupSettings(onChange)

    /** Creates a presentation-owned draft. Changes persist only after successful destination verification. */
    fun makeBackupSetupSession(): BackupSetupSession = backupsController.makeBackupSetupSession()

    fun isValidBackupWebDavUrl(url: String): Boolean = backupsController.isValidBackupWebDavUrl(url)

    fun triggerBackupNow() = backupsController.triggerBackupNow()

    fun upgradeBackupEncryption() = backupsController.upgradeBackupEncryption()

    fun setBackupRetention(maxSnapshots: Int) = backupsController.setBackupRetention(maxSnapshots)

    fun disableBackup() = backupsController.disableBackup()

    /** Imports a snapshot of the configured backup, asking for the account if there are several. */
    fun importFromBackup() = backupsController.importFromBackup()
}
