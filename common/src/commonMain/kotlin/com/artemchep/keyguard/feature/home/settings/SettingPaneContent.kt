package com.artemchep.keyguard.feature.home.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.util.flow.foldAsList
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.home.settings.component.SettingComponent
import com.artemchep.keyguard.feature.home.settings.component.settingAboutAppBuildDateProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAboutAppBuildRefProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAboutAppChangelogProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAboutAppProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAboutTeamProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAboutTelegramProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAppIconsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAppUpdateDelayProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAppUpdateLevelProvider
import com.artemchep.keyguard.feature.home.settings.component.settingApprovalPromptSamplesProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAttachmentsOfflineAllProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAttachmentsOfflineMaxSizeProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAttachmentsOfflineNetworkProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillBlockUriProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillCopyTotpProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillDefaultMatchDetectionProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillInlineSuggestionsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillLockedSuggestionsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillKeyboardMoveToNextFieldProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillKeyboardProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillKeyboardSwitchBackProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillManualSelectionProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillPasskeysEnabledProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillPasswordsEnabledProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillPrivilegedAppProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillRespectAutofillOffProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillSaveRequestProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutofillSaveUriProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutotypeSpeedProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBackupSettings
import com.artemchep.keyguard.feature.home.settings.component.settingBiometricsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBiometricsRequireConfirmationProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCheckPasskeysProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCheckPinPasswordsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCheckPwnedPasswordsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCheckPwnedServicesProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCheckTwoFAProvider
import com.artemchep.keyguard.feature.home.settings.component.settingClearCache
import com.artemchep.keyguard.feature.home.settings.component.settingClipboardAutoClearProvider
import com.artemchep.keyguard.feature.home.settings.component.settingClipboardAutoRefreshProvider
import com.artemchep.keyguard.feature.home.settings.component.settingClipboardNotificationSettingsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCloseToTrayProvider
import com.artemchep.keyguard.feature.home.settings.component.settingNetworkProxyProvider
import com.artemchep.keyguard.feature.home.settings.component.settingStartInBackgroundProvider
import com.artemchep.keyguard.feature.home.settings.component.settingLaunchAtLoginProvider
import com.artemchep.keyguard.feature.home.settings.component.settingColorAccentProvider
import com.artemchep.keyguard.feature.home.settings.component.settingColorSchemeProvider
import com.artemchep.keyguard.feature.home.settings.component.settingConcealFieldsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingConnectedAppsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCrashProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCrashlyticsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCredentialProviderProvider
import com.artemchep.keyguard.feature.home.settings.component.settingDataSafetyProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEmitMessageProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEmitTotpProvider
import com.artemchep.keyguard.feature.home.settings.component.settingExperimentalProvider
import com.artemchep.keyguard.feature.home.settings.component.settingFeaturesOverviewProvider
import com.artemchep.keyguard.feature.home.settings.component.settingFeedbackAppProvider
import com.artemchep.keyguard.feature.home.settings.component.settingFontProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGitHubProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentApprovalCachePolicyProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentApprovalTimeoutProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentApprovalWindowProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentDisplayKeyNamesProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentFiltersProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentHistoryProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentLocalStorageInfoProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgAgentSetupProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgKeyserverAutoRefreshProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgKeyserverProtocolProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgKeyserverRefreshIntervalProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAgentHistoryRetentionProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGeneratorHistoryRetentionProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgKeyserverSearchProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgKeyserverUrlProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsCreateProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsListProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsMcpProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsMcpSetupProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsMcpApprovalTimeoutProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsMcpApprovalWindowProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsMcpSettingsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsMountsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCliApprovalTimeoutProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCliApprovalWindowProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCliProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCliSettingsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCliSetupProvider
import com.artemchep.keyguard.feature.home.settings.component.settingCliHistoryProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionApprovalTimeoutProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionApprovalWindowProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionConnectorsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionHistoryProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionPairingsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionSettingsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionStoresProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionWebSocketPairingProvider
import com.artemchep.keyguard.feature.home.settings.component.settingBrowserExtensionWebSocketProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsHistoryProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsMcpHistoryProvider
import com.artemchep.keyguard.feature.home.settings.component.settingEnvironmentsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPlaintextDotEnvScanProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPlaintextSshKeyScanProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGpgSettingsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingGravatarProvider
import com.artemchep.keyguard.feature.home.settings.component.settingHibpApiTokenProvider
import com.artemchep.keyguard.feature.home.settings.component.settingKeepScreenOnProvider
import com.artemchep.keyguard.feature.home.settings.component.settingLaunchAppPicker
import com.artemchep.keyguard.feature.home.settings.component.settingLaunchYubiKey
import com.artemchep.keyguard.feature.home.settings.component.settingLicenseClaimProvider
import com.artemchep.keyguard.feature.home.settings.component.settingLicensePurchaseProvider
import com.artemchep.keyguard.feature.home.settings.component.settingLocalizationProvider
import com.artemchep.keyguard.feature.home.settings.component.settingLogsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingMarkdownProvider
import com.artemchep.keyguard.feature.home.settings.component.settingMasterKdfProvider
import com.artemchep.keyguard.feature.home.settings.component.settingMasterPasswordProvider
import com.artemchep.keyguard.feature.home.settings.component.settingMinimizeOnCopyProvider
import com.artemchep.keyguard.feature.home.settings.component.settingNavAnimationProvider
import com.artemchep.keyguard.feature.home.settings.component.settingNavLabelProvider
import com.artemchep.keyguard.feature.home.settings.component.settingNavigationItemsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingOpenSourceLicensesProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPermissionCameraProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPermissionDetailsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPermissionLocalNetworkProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPermissionOtherProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPermissionPostNotificationsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPermissionWriteExternalStorageProvider
import com.artemchep.keyguard.feature.home.settings.component.settingPrivacyPolicyProvider
import com.artemchep.keyguard.feature.home.settings.component.settingRateAppProvider
import com.artemchep.keyguard.feature.home.settings.component.settingRedeemLicenseProvider
import com.artemchep.keyguard.feature.home.settings.component.settingRequireMasterPasswordProvider
import com.artemchep.keyguard.feature.home.settings.component.settingResetWatchtowerAlerts
import com.artemchep.keyguard.feature.home.settings.component.settingRotateDeviceId
import com.artemchep.keyguard.feature.home.settings.component.settingScreenDelay
import com.artemchep.keyguard.feature.home.settings.component.settingScreenshotsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSectionProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSelectLocaleProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentApprovalCachePolicyProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentApprovalTimeoutProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentApprovalWindowProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentBookmarksConfigProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentDisplayKeyNamesProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentFiltersProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentHistoryProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentLocalStorageInfoProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshAgentSetupProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAppLinkProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSshSettingsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSubscriptionsDebug
import com.artemchep.keyguard.feature.home.settings.component.settingSubscriptionsPlayStoreProvider
import com.artemchep.keyguard.feature.home.settings.component.settingSubscriptionsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingThemeExpressiveProvider
import com.artemchep.keyguard.feature.home.settings.component.settingThemeUseAmoledDarkProvider
import com.artemchep.keyguard.feature.home.settings.component.settingTwoPanelLayoutLandscapeProvider
import com.artemchep.keyguard.feature.home.settings.component.settingTwoPanelLayoutPortraitProvider
import com.artemchep.keyguard.feature.home.settings.component.settingUiScaleProvider
import com.artemchep.keyguard.feature.home.settings.component.settingUnreadWatchtowerAlerts
import com.artemchep.keyguard.feature.home.settings.component.settingKeyboardShortcutsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingUrlOverrideProvider
import com.artemchep.keyguard.feature.home.settings.component.settingUseExternalBrowserProvider
import com.artemchep.keyguard.feature.home.settings.component.settingVaultClearProvider
import com.artemchep.keyguard.feature.home.settings.component.settingVaultLockAfterRebootProvider
import com.artemchep.keyguard.feature.home.settings.component.settingVaultLockAfterScreenOffProvider
import com.artemchep.keyguard.feature.home.settings.component.settingVaultLockAfterTimeoutProvider
import com.artemchep.keyguard.feature.home.settings.component.settingVaultLockProvider
import com.artemchep.keyguard.feature.home.settings.component.settingVaultPersistProvider
import com.artemchep.keyguard.feature.home.settings.component.settingWebDavTransactionsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingWebsiteIconsProvider
import com.artemchep.keyguard.feature.home.settings.component.settingWriteAccessProvider
import com.artemchep.keyguard.feature.home.settings.component.settingFido2UnlockProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutoUnlockMethodProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutoUnlockFallbackProvider
import com.artemchep.keyguard.feature.home.settings.component.settingYubiKeyUnlockProvider
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.ui.rememberListScreenState
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.focus.ListFocus
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope
import org.koin.core.scope.Scope

object Setting {
    const val DIVIDER = "divider"

    const val CREDENTIAL_PROVIDER = "credential_provider"
    const val AUTOFILL = "autofill"
    const val AUTOFILL_DEFAULT_MATCH_DETECTION = "autofill_default_match_detection"
    const val AUTOFILL_INLINE_SUGGESTIONS = "autofill_inline_suggestions"
    const val AUTOFILL_LOCKED_SUGGESTIONS = "autofill_locked_suggestions"
    const val AUTOFILL_MANUAL_SELECTION = "autofill_manual_selection"
    const val AUTOFILL_RESPECT_AUTOFILL_OFF = "autofill_respect_autofill_off"
    const val AUTOFILL_SAVE_REQUEST = "autofill_save_request"
    const val AUTOFILL_SAVE_URI = "autofill_save_uri"
    const val AUTOFILL_PASSKEYS = "autofill_passkeys"
    const val AUTOFILL_PASSWORDS = "autofill_passwords"
    const val AUTOFILL_BLOCK_URI = "autofill_block_uri"
    const val AUTOFILL_PRIVILEGED_APPS = "autofill_privileged_apps"
    const val AUTOFILL_COPY_TOTP = "autofill_copy_totp"
    const val AUTOFILL_KEYBOARD = "autofill_keyboard"
    const val AUTOFILL_KEYBOARD_MOVE_TO_NEXT_FIELD = "autofill_keyboard_move_to_next_field"
    const val AUTOFILL_KEYBOARD_SWITCH_BACK = "autofill_keyboard_switch_back"
    const val NAV_ANIMATION = "nav_animation"
    const val NAV_LABEL = "nav_label"
    const val NAV_ITEMS = "nav_items"
    const val FONT = "font"
    const val LOCALE = "locale"
    const val COLOR_SCHEME = "color_scheme"
    const val COLOR_SCHEME_AMOLED_DARK = "color_scheme_amoled_dark"
    const val COLOR_SCHEME_EXPRESSIVE = "color_scheme_expressive"
    const val COLOR_ACCENT = "color_accent"
    const val MASTER_PASSWORD = "master_password"
    const val MASTER_KDF = "master_kdf"
    const val PERMISSION_DETAILS = "permission_details" // screen
    const val PERMISSION_OTHER = "permission_other"
    const val PERMISSION_CAMERA = "permission_camera"
    const val PERMISSION_LOCAL_NETWORK = "permission_local_network"
    const val PERMISSION_WRITE_EXTERNAL_STORAGE = "permission_write_external_storage"
    const val PERMISSION_POST_NOTIFICATION = "permission_post_notification"
    const val BIOMETRIC = "biometric"
    const val BIOMETRIC_REQUIRE_CONFIRMATION = "biometric_require_confirmation"
    const val FIDO2_UNLOCK = "fido2_unlock"
    const val AUTO_UNLOCK_METHOD = "auto_unlock_method"
    const val AUTO_UNLOCK_FALLBACK = "auto_unlock_fallback"
    const val YUBIKEY_UNLOCK = "yubikey_unlock"
    const val VAULT_PERSIST = "vault_persist"
    const val VAULT_CLEAR = "vault_clear"
    const val VAULT_LOCK = "vault_lock"
    const val VAULT_LOCK_AFTER_REBOOT = "vault_lock_after_reboot"
    const val VAULT_LOCK_AFTER_SCREEN_OFF = "vault_screen_lock"
    const val VAULT_LOCK_AFTER_TIMEOUT = "vault_timeout"
    const val ROTATE_DEVICE_ID = "rotate_device_id"
    const val BACKUP_SETTINGS = "backup_settings"
    const val CLIPBOARD_AUTO_CLEAR = "clipboard_auto_clear"
    const val CLIPBOARD_AUTO_REFRESH = "clipboard_auto_refresh"
    const val CLIPBOARD_NOTIFICATION_SETTINGS = "clipboard_notification_settings"
    const val CRASH = "test_crash_reports"
    const val CRASHLYTICS = "automatic_crash_reports"
    const val REQUIRE_MASTER_PASSWORD = "require_master_password"
    const val EMIT_MESSAGE = "emit_message"
    const val EMIT_TOTP = "emit_totp"
    const val APPROVAL_PROMPT_SAMPLES = "approval_prompt_samples"
    const val AUTOTYPE_SPEED = "autotype_speed"
    const val FEEDBACK_APP = "feedback_app"
    const val REDDIT = "reddit"
    const val CROWDIN = "crowdin"
    const val GITHUB = "github"
    const val GRAVATAR = "gravatar"
    const val PRIVACY_POLICY = "privacy_policy"
    const val OPEN_SOURCE_LICENSES = "open_source_licenses"
    const val ABOUT_APP = "about_app"
    const val ABOUT_APP_BUILD_DATE = "about_app_build_date"
    const val ABOUT_APP_BUILD_REF = "about_app_build_ref"
    const val ABOUT_APP_CHANGELOG = "about_app_changelog"
    const val APP_UPDATE_LEVEL = "app_update_level"
    const val APP_UPDATE_DELAY = "app_update_delay"
    const val ABOUT_TEAM = "about_team"
    const val EXPERIMENTAL = "experimental"
    const val LAUNCH_APP_PICKER = "launch_app_picker"
    const val LAUNCH_YUBIKEY = "launch_yubikey"
    const val DATA_SAFETY = "data_safety"
    const val LOGS = "logs"
    const val FEATURES_OVERVIEW = "features_overview"
    const val URL_OVERRIDE = "url_override"
    const val WEBDAV_TRANSACTIONS = "webdav_transactions"
    const val ATTACHMENTS_OFFLINE_ALL = "attachments_offline_all"
    const val ATTACHMENTS_OFFLINE_MAX_SIZE = "attachments_offline_max_size"
    const val ATTACHMENTS_OFFLINE_NETWORK = "attachments_offline_network"
    const val NETWORK_PROXY = "network_proxy"
    const val KEYBOARD_SHORTCUTS = "keyboard_shortcuts"
    const val CONNECTED_APPS = "connected_apps"
    const val SSH_SETTINGS = "ssh_settings"
    const val APP_LINK = "app_link"
    const val SSH_AGENT = "ssh_agent"
    const val SSH_AGENT_APPROVAL_WINDOW = "ssh_agent_approval_window"
    const val SSH_AGENT_APPROVAL_TIMEOUT = "ssh_agent_approval_timeout"
    const val SSH_AGENT_APPROVAL_CACHE_POLICY = "ssh_agent_approval_cache_policy"
    const val SSH_AGENT_DISPLAY_KEY_NAMES = "ssh_agent_display_key_names"
    const val SSH_AGENT_BOOKMARKS_CONFIG = "ssh_agent_bookmarks_config"
    const val SSH_AGENT_LOCAL_STORAGE_INFO = "ssh_agent_local_storage_info"
    const val SSH_AGENT_SETUP = "ssh_agent_setup"
    const val SSH_AGENT_FILTERS = "ssh_agent_filters"
    const val SSH_AGENT_HISTORY = "ssh_agent_history"
    const val CLI_SETTINGS = "cli_settings"
    const val CLI = "cli"
    const val CLI_APPROVAL_WINDOW = "cli_approval_window"
    const val CLI_APPROVAL_TIMEOUT = "cli_approval_timeout"
    const val CLI_SETUP = "cli_setup"
    const val CLI_HISTORY = "cli_history"
    const val BROWSER_EXTENSION_SETTINGS = "browser_extension_settings"
    const val BROWSER_EXTENSION = "browser_extension"
    const val BROWSER_EXTENSION_STORES = "browser_extension_stores"
    const val BROWSER_EXTENSION_APPROVAL_WINDOW = "browser_extension_approval_window"
    const val BROWSER_EXTENSION_APPROVAL_TIMEOUT = "browser_extension_approval_timeout"
    const val BROWSER_EXTENSION_CONNECTORS = "browser_extension_connectors"
    const val BROWSER_EXTENSION_WEBSOCKET = "browser_extension_websocket"
    const val BROWSER_EXTENSION_WEBSOCKET_PAIRING = "browser_extension_websocket_pairing"
    const val BROWSER_EXTENSION_PAIRINGS = "browser_extension_pairings"
    const val BROWSER_EXTENSION_HISTORY = "browser_extension_history"
    const val ENVIRONMENTS = "environments"
    const val PLAINTEXT_SSH_KEY_SCAN = "plaintext_ssh_key_scan"
    const val PLAINTEXT_DOTENV_SCAN = "plaintext_dotenv_scan"
    const val ENVIRONMENTS_MCP_SETTINGS = "environments_mcp_settings"
    const val ENVIRONMENTS_MCP_APPROVAL_WINDOW = "environments_mcp_approval_window"
    const val ENVIRONMENTS_MCP_APPROVAL_TIMEOUT = "environments_mcp_approval_timeout"
    const val ENVIRONMENTS_MCP = "environments_mcp"
    const val ENVIRONMENTS_MCP_SETUP = "environments_mcp_setup"
    const val ENVIRONMENTS_MCP_HISTORY = "environments_mcp_history"
    const val ENVIRONMENTS_LIST = "environments_list"
    const val ENVIRONMENTS_CREATE = "environments_create"
    const val ENVIRONMENTS_MOUNTS = "environments_mounts"
    const val ENVIRONMENTS_HISTORY = "environments_history"
    const val GPG_SETTINGS = "gpg_settings"
    const val GPG_AGENT = "gpg_agent"
    const val GPG_AGENT_APPROVAL_WINDOW = "gpg_agent_approval_window"
    const val GPG_AGENT_APPROVAL_TIMEOUT = "gpg_agent_approval_timeout"
    const val GPG_AGENT_APPROVAL_CACHE_POLICY = "gpg_agent_approval_cache_policy"
    const val GPG_AGENT_DISPLAY_KEY_NAMES = "gpg_agent_display_key_names"
    const val GPG_AGENT_LOCAL_STORAGE_INFO = "gpg_agent_local_storage_info"
    const val GPG_AGENT_SETUP = "gpg_agent_setup"
    const val GPG_AGENT_FILTERS = "gpg_agent_filters"
    const val GPG_AGENT_HISTORY = "gpg_agent_history"
    const val GPG_KEYSERVER_SEARCH = "gpg_keyserver_search"
    const val GPG_KEYSERVER_URL = "gpg_keyserver_url"
    const val GPG_KEYSERVER_PROTOCOL = "gpg_keyserver_protocol"
    const val GPG_KEYSERVER_AUTO_REFRESH = "gpg_keyserver_auto_refresh"
    const val GPG_KEYSERVER_REFRESH_INTERVAL = "gpg_keyserver_refresh_interval"
    const val AGENT_HISTORY_RETENTION = "agent_history_retention"
    const val GENERATOR_HISTORY_RETENTION = "generator_history_retention"
    const val RATE_APP = "rate_app"
    const val CONCEAL = "conceal"
    const val MARKDOWN = "markdown"
    const val WRITE_ACCESS = "write_access"
    const val SCREENSHOTS = "screenshots"
    const val TWO_PANEL_LAYOUT_LANDSCAPE = "two_panel_layout_landscape"
    const val TWO_PANEL_LAYOUT_PORTRAIT = "two_panel_layout_portrait"
    const val USE_EXTERNAL_BROWSER = "use_external_browser"
    const val LAUNCH_AT_LOGIN = "launch_at_login"
    const val START_IN_BACKGROUND = "start_in_background"
    const val CLOSE_TO_TRAY = "close_to_tray"
    const val MINIMIZE_ON_COPY = "minimize_on_copy"
    const val UI_SCALE = "ui_scale"
    const val APP_ICONS = "app_icons"
    const val WEBSITE_ICONS = "website_icons"
    const val CHECK_PWNED_PASSWORDS = "check_pwned_passwords"
    const val CHECK_PWNED_SERVICES = "check_pwned_services"
    const val HIBP_API_TOKEN = "hibp_api_token"
    const val CHECK_TWO_FA = "check_two_fa"
    const val CHECK_PASSKEYS = "check_passkeys"
    const val CHECK_PIN_PASSWORDS = "check_pin_passwords"
    const val CLEAR_CACHE = "clear_cache"
    const val RESET_WATCHTOWER_ALERTS = "reset_watchtower_alerts"
    const val UNREAD_WATCHTOWER_ALERTS = "unread_watchtower_alerts"
    const val SUBSCRIPTIONS = "subscriptions"
    const val SUBSCRIPTIONS_IN_STORE = "subscriptions_in_store"
    const val SUBSCRIPTIONS_DEBUG = "subscriptions_debug"
    const val LICENSE_PURCHASE = "license_purchase"
    const val LICENSE_CLAIM = "license_claim"
    const val LICENSE_REDEEM = "license_redeem"
    const val SCREEN_DELAY = "screen_delay"
    const val KEEP_SCREEN_ON = "keep_screen_on"
}

val LocalSettingItemArgs = staticCompositionLocalOf<Any?> {
    null
}

val hub = mapOf<String, (Scope) -> SettingComponent>(
    Setting.CREDENTIAL_PROVIDER to ::settingCredentialProviderProvider,
    Setting.AUTOFILL to ::settingAutofillProvider,
    Setting.AUTOFILL_DEFAULT_MATCH_DETECTION to ::settingAutofillDefaultMatchDetectionProvider,
    Setting.AUTOFILL_INLINE_SUGGESTIONS to ::settingAutofillInlineSuggestionsProvider,
    Setting.AUTOFILL_LOCKED_SUGGESTIONS to ::settingAutofillLockedSuggestionsProvider,
    Setting.AUTOFILL_MANUAL_SELECTION to ::settingAutofillManualSelectionProvider,
    Setting.AUTOFILL_RESPECT_AUTOFILL_OFF to ::settingAutofillRespectAutofillOffProvider,
    Setting.AUTOFILL_SAVE_REQUEST to ::settingAutofillSaveRequestProvider,
    Setting.AUTOFILL_SAVE_URI to ::settingAutofillSaveUriProvider,
    Setting.AUTOFILL_PASSKEYS to ::settingAutofillPasskeysEnabledProvider,
    Setting.AUTOFILL_PASSWORDS to ::settingAutofillPasswordsEnabledProvider,
    Setting.AUTOFILL_BLOCK_URI to ::settingAutofillBlockUriProvider,
    Setting.AUTOFILL_PRIVILEGED_APPS to ::settingAutofillPrivilegedAppProvider,
    Setting.AUTOFILL_COPY_TOTP to ::settingAutofillCopyTotpProvider,
    Setting.AUTOFILL_KEYBOARD to ::settingAutofillKeyboardProvider,
    Setting.AUTOFILL_KEYBOARD_MOVE_TO_NEXT_FIELD to ::settingAutofillKeyboardMoveToNextFieldProvider,
    Setting.AUTOFILL_KEYBOARD_SWITCH_BACK to ::settingAutofillKeyboardSwitchBackProvider,
    Setting.NAV_ANIMATION to ::settingNavAnimationProvider,
    Setting.NAV_LABEL to ::settingNavLabelProvider,
    Setting.NAV_ITEMS to ::settingNavigationItemsProvider,
    Setting.FONT to ::settingFontProvider,
    Setting.LOCALE to ::settingSelectLocaleProvider,
    Setting.COLOR_SCHEME to ::settingColorSchemeProvider,
    Setting.COLOR_SCHEME_AMOLED_DARK to ::settingThemeUseAmoledDarkProvider,
    Setting.COLOR_SCHEME_EXPRESSIVE to ::settingThemeExpressiveProvider,
    Setting.COLOR_ACCENT to ::settingColorAccentProvider,
    Setting.MASTER_PASSWORD to ::settingMasterPasswordProvider,
    Setting.MASTER_KDF to ::settingMasterKdfProvider,
    Setting.PERMISSION_DETAILS to ::settingPermissionDetailsProvider,
    Setting.PERMISSION_OTHER to ::settingPermissionOtherProvider,
    Setting.PERMISSION_CAMERA to ::settingPermissionCameraProvider,
    Setting.PERMISSION_LOCAL_NETWORK to ::settingPermissionLocalNetworkProvider,
    Setting.PERMISSION_POST_NOTIFICATION to ::settingPermissionPostNotificationsProvider,
    Setting.PERMISSION_WRITE_EXTERNAL_STORAGE to ::settingPermissionWriteExternalStorageProvider,
    Setting.BIOMETRIC to ::settingBiometricsProvider,
    Setting.BIOMETRIC_REQUIRE_CONFIRMATION to ::settingBiometricsRequireConfirmationProvider,
    Setting.FIDO2_UNLOCK to ::settingFido2UnlockProvider,
    Setting.AUTO_UNLOCK_METHOD to ::settingAutoUnlockMethodProvider,
    Setting.AUTO_UNLOCK_FALLBACK to ::settingAutoUnlockFallbackProvider,
    Setting.YUBIKEY_UNLOCK to ::settingYubiKeyUnlockProvider,
    Setting.VAULT_PERSIST to ::settingVaultPersistProvider,
    Setting.VAULT_CLEAR to ::settingVaultClearProvider,
    Setting.VAULT_LOCK to ::settingVaultLockProvider,
    Setting.VAULT_LOCK_AFTER_REBOOT to ::settingVaultLockAfterRebootProvider,
    Setting.VAULT_LOCK_AFTER_SCREEN_OFF to ::settingVaultLockAfterScreenOffProvider,
    Setting.VAULT_LOCK_AFTER_TIMEOUT to ::settingVaultLockAfterTimeoutProvider,
    Setting.ROTATE_DEVICE_ID to ::settingRotateDeviceId,
    Setting.BACKUP_SETTINGS to ::settingBackupSettings,
    Setting.CLIPBOARD_AUTO_CLEAR to ::settingClipboardAutoClearProvider,
    Setting.CLIPBOARD_AUTO_REFRESH to ::settingClipboardAutoRefreshProvider,
    Setting.CLIPBOARD_NOTIFICATION_SETTINGS to ::settingClipboardNotificationSettingsProvider,
    Setting.CRASH to ::settingCrashProvider,
    Setting.CRASHLYTICS to ::settingCrashlyticsProvider,
    Setting.REQUIRE_MASTER_PASSWORD to ::settingRequireMasterPasswordProvider,
    Setting.EMIT_MESSAGE to ::settingEmitMessageProvider,
    Setting.EMIT_TOTP to ::settingEmitTotpProvider,
    Setting.APPROVAL_PROMPT_SAMPLES to ::settingApprovalPromptSamplesProvider,
    Setting.AUTOTYPE_SPEED to ::settingAutotypeSpeedProvider,
    Setting.FEEDBACK_APP to ::settingFeedbackAppProvider,
    Setting.ABOUT_APP to ::settingAboutAppProvider,
    Setting.ABOUT_APP_BUILD_DATE to ::settingAboutAppBuildDateProvider,
    Setting.ABOUT_APP_BUILD_REF to ::settingAboutAppBuildRefProvider,
    Setting.ABOUT_APP_CHANGELOG to ::settingAboutAppChangelogProvider,
    Setting.APP_UPDATE_LEVEL to ::settingAppUpdateLevelProvider,
    Setting.APP_UPDATE_DELAY to ::settingAppUpdateDelayProvider,
    Setting.ABOUT_TEAM to ::settingAboutTeamProvider,
    Setting.REDDIT to ::settingAboutTelegramProvider,
    Setting.CROWDIN to ::settingLocalizationProvider,
    Setting.GITHUB to ::settingGitHubProvider,
    Setting.GRAVATAR to ::settingGravatarProvider,
    Setting.PRIVACY_POLICY to ::settingPrivacyPolicyProvider,
    Setting.OPEN_SOURCE_LICENSES to ::settingOpenSourceLicensesProvider,
    Setting.EXPERIMENTAL to ::settingExperimentalProvider,
    Setting.LAUNCH_YUBIKEY to ::settingLaunchYubiKey,
    Setting.LAUNCH_APP_PICKER to ::settingLaunchAppPicker,
    Setting.DATA_SAFETY to ::settingDataSafetyProvider,
    Setting.LOGS to ::settingLogsProvider,
    Setting.FEATURES_OVERVIEW to ::settingFeaturesOverviewProvider,
    Setting.URL_OVERRIDE to ::settingUrlOverrideProvider,
    Setting.WEBDAV_TRANSACTIONS to ::settingWebDavTransactionsProvider,
    Setting.ATTACHMENTS_OFFLINE_ALL to ::settingAttachmentsOfflineAllProvider,
    Setting.ATTACHMENTS_OFFLINE_MAX_SIZE to ::settingAttachmentsOfflineMaxSizeProvider,
    Setting.ATTACHMENTS_OFFLINE_NETWORK to ::settingAttachmentsOfflineNetworkProvider,
    Setting.NETWORK_PROXY to ::settingNetworkProxyProvider,
    Setting.KEYBOARD_SHORTCUTS to ::settingKeyboardShortcutsProvider,
    Setting.CONNECTED_APPS to ::settingConnectedAppsProvider,
    Setting.SSH_SETTINGS to ::settingSshSettingsProvider,
    Setting.APP_LINK to ::settingAppLinkProvider,
    Setting.SSH_AGENT to ::settingSshAgentProvider,
    Setting.SSH_AGENT_APPROVAL_WINDOW to ::settingSshAgentApprovalWindowProvider,
    Setting.SSH_AGENT_APPROVAL_TIMEOUT to ::settingSshAgentApprovalTimeoutProvider,
    Setting.SSH_AGENT_APPROVAL_CACHE_POLICY to ::settingSshAgentApprovalCachePolicyProvider,
    Setting.SSH_AGENT_DISPLAY_KEY_NAMES to ::settingSshAgentDisplayKeyNamesProvider,
    Setting.SSH_AGENT_BOOKMARKS_CONFIG to ::settingSshAgentBookmarksConfigProvider,
    Setting.SSH_AGENT_LOCAL_STORAGE_INFO to ::settingSshAgentLocalStorageInfoProvider,
    Setting.SSH_AGENT_SETUP to ::settingSshAgentSetupProvider,
    Setting.SSH_AGENT_FILTERS to ::settingSshAgentFiltersProvider,
    Setting.SSH_AGENT_HISTORY to ::settingSshAgentHistoryProvider,
    Setting.CLI_SETTINGS to ::settingCliSettingsProvider,
    Setting.CLI to ::settingCliProvider,
    Setting.CLI_APPROVAL_WINDOW to ::settingCliApprovalWindowProvider,
    Setting.CLI_APPROVAL_TIMEOUT to ::settingCliApprovalTimeoutProvider,
    Setting.CLI_SETUP to ::settingCliSetupProvider,
    Setting.CLI_HISTORY to ::settingCliHistoryProvider,
    Setting.BROWSER_EXTENSION_SETTINGS to ::settingBrowserExtensionSettingsProvider,
    Setting.BROWSER_EXTENSION to ::settingBrowserExtensionProvider,
    Setting.BROWSER_EXTENSION_STORES to ::settingBrowserExtensionStoresProvider,
    Setting.BROWSER_EXTENSION_APPROVAL_WINDOW to ::settingBrowserExtensionApprovalWindowProvider,
    Setting.BROWSER_EXTENSION_APPROVAL_TIMEOUT to ::settingBrowserExtensionApprovalTimeoutProvider,
    Setting.BROWSER_EXTENSION_CONNECTORS to ::settingBrowserExtensionConnectorsProvider,
    Setting.BROWSER_EXTENSION_WEBSOCKET to ::settingBrowserExtensionWebSocketProvider,
    Setting.BROWSER_EXTENSION_WEBSOCKET_PAIRING to ::settingBrowserExtensionWebSocketPairingProvider,
    Setting.BROWSER_EXTENSION_PAIRINGS to ::settingBrowserExtensionPairingsProvider,
    Setting.BROWSER_EXTENSION_HISTORY to ::settingBrowserExtensionHistoryProvider,
    Setting.ENVIRONMENTS to ::settingEnvironmentsProvider,
    Setting.PLAINTEXT_SSH_KEY_SCAN to ::settingPlaintextSshKeyScanProvider,
    Setting.PLAINTEXT_DOTENV_SCAN to ::settingPlaintextDotEnvScanProvider,
    Setting.ENVIRONMENTS_MCP_SETTINGS to ::settingEnvironmentsMcpSettingsProvider,
    Setting.ENVIRONMENTS_MCP_APPROVAL_WINDOW to ::settingEnvironmentsMcpApprovalWindowProvider,
    Setting.ENVIRONMENTS_MCP_APPROVAL_TIMEOUT to ::settingEnvironmentsMcpApprovalTimeoutProvider,
    Setting.ENVIRONMENTS_MCP to ::settingEnvironmentsMcpProvider,
    Setting.ENVIRONMENTS_MCP_SETUP to ::settingEnvironmentsMcpSetupProvider,
    Setting.ENVIRONMENTS_MCP_HISTORY to ::settingEnvironmentsMcpHistoryProvider,
    Setting.ENVIRONMENTS_LIST to ::settingEnvironmentsListProvider,
    Setting.ENVIRONMENTS_CREATE to ::settingEnvironmentsCreateProvider,
    Setting.ENVIRONMENTS_MOUNTS to ::settingEnvironmentsMountsProvider,
    Setting.ENVIRONMENTS_HISTORY to ::settingEnvironmentsHistoryProvider,
    Setting.GPG_SETTINGS to ::settingGpgSettingsProvider,
    Setting.GPG_AGENT to ::settingGpgAgentProvider,
    Setting.GPG_AGENT_APPROVAL_WINDOW to ::settingGpgAgentApprovalWindowProvider,
    Setting.GPG_AGENT_APPROVAL_TIMEOUT to ::settingGpgAgentApprovalTimeoutProvider,
    Setting.GPG_AGENT_APPROVAL_CACHE_POLICY to ::settingGpgAgentApprovalCachePolicyProvider,
    Setting.GPG_AGENT_DISPLAY_KEY_NAMES to ::settingGpgAgentDisplayKeyNamesProvider,
    Setting.GPG_AGENT_LOCAL_STORAGE_INFO to ::settingGpgAgentLocalStorageInfoProvider,
    Setting.GPG_AGENT_SETUP to ::settingGpgAgentSetupProvider,
    Setting.GPG_AGENT_FILTERS to ::settingGpgAgentFiltersProvider,
    Setting.GPG_AGENT_HISTORY to ::settingGpgAgentHistoryProvider,
    Setting.GPG_KEYSERVER_SEARCH to ::settingGpgKeyserverSearchProvider,
    Setting.GPG_KEYSERVER_URL to ::settingGpgKeyserverUrlProvider,
    Setting.GPG_KEYSERVER_PROTOCOL to ::settingGpgKeyserverProtocolProvider,
    Setting.GPG_KEYSERVER_AUTO_REFRESH to ::settingGpgKeyserverAutoRefreshProvider,
    Setting.GPG_KEYSERVER_REFRESH_INTERVAL to ::settingGpgKeyserverRefreshIntervalProvider,
    Setting.AGENT_HISTORY_RETENTION to ::settingAgentHistoryRetentionProvider,
    Setting.GENERATOR_HISTORY_RETENTION to ::settingGeneratorHistoryRetentionProvider,
    Setting.RATE_APP to ::settingRateAppProvider,
    Setting.DIVIDER to ::settingSectionProvider,
    Setting.CONCEAL to ::settingConcealFieldsProvider,
    Setting.MARKDOWN to ::settingMarkdownProvider,
    Setting.WRITE_ACCESS to ::settingWriteAccessProvider,
    Setting.SCREENSHOTS to ::settingScreenshotsProvider,
    Setting.TWO_PANEL_LAYOUT_LANDSCAPE to ::settingTwoPanelLayoutLandscapeProvider,
    Setting.TWO_PANEL_LAYOUT_PORTRAIT to ::settingTwoPanelLayoutPortraitProvider,
    Setting.USE_EXTERNAL_BROWSER to ::settingUseExternalBrowserProvider,
    Setting.CLOSE_TO_TRAY to ::settingCloseToTrayProvider,
    Setting.START_IN_BACKGROUND to ::settingStartInBackgroundProvider,
    Setting.LAUNCH_AT_LOGIN to ::settingLaunchAtLoginProvider,
    Setting.MINIMIZE_ON_COPY to ::settingMinimizeOnCopyProvider,
    Setting.UI_SCALE to ::settingUiScaleProvider,
    Setting.APP_ICONS to ::settingAppIconsProvider,
    Setting.WEBSITE_ICONS to ::settingWebsiteIconsProvider,
    Setting.CHECK_PWNED_PASSWORDS to ::settingCheckPwnedPasswordsProvider,
    Setting.CHECK_PWNED_SERVICES to ::settingCheckPwnedServicesProvider,
    Setting.HIBP_API_TOKEN to ::settingHibpApiTokenProvider,
    Setting.CHECK_TWO_FA to ::settingCheckTwoFAProvider,
    Setting.CHECK_PASSKEYS to ::settingCheckPasskeysProvider,
    Setting.CHECK_PIN_PASSWORDS to ::settingCheckPinPasswordsProvider,
    Setting.CLEAR_CACHE to ::settingClearCache,
    Setting.RESET_WATCHTOWER_ALERTS to ::settingResetWatchtowerAlerts,
    Setting.UNREAD_WATCHTOWER_ALERTS to ::settingUnreadWatchtowerAlerts,
    Setting.SUBSCRIPTIONS to ::settingSubscriptionsProvider,
    Setting.SUBSCRIPTIONS_IN_STORE to ::settingSubscriptionsPlayStoreProvider,
    Setting.SUBSCRIPTIONS_DEBUG to ::settingSubscriptionsDebug,
    Setting.LICENSE_PURCHASE to ::settingLicensePurchaseProvider,
    Setting.LICENSE_CLAIM to ::settingLicenseClaimProvider,
    Setting.LICENSE_REDEEM to ::settingRedeemLicenseProvider,
    Setting.SCREEN_DELAY to ::settingScreenDelay,
    Setting.KEEP_SCREEN_ON to ::settingKeepScreenOnProvider,
).let { providers ->
    // Both the settings panes and search instantiate providers from this registry.
    if (isPortable) providers.filterKeys(::portableSettingAvailable) else providers
}

internal fun portableSettingAvailable(key: String): Boolean = when (key) {
    Setting.VAULT_PERSIST, Setting.BIOMETRIC, Setting.BIOMETRIC_REQUIRE_CONFIRMATION,
    Setting.REQUIRE_MASTER_PASSWORD, Setting.AUTO_UNLOCK_FALLBACK, Setting.CREDENTIAL_PROVIDER,
    Setting.LAUNCH_AT_LOGIN, Setting.START_IN_BACKGROUND, Setting.CLOSE_TO_TRAY,
    Setting.CONNECTED_APPS, Setting.AGENT_HISTORY_RETENTION, Setting.GPG_SETTINGS,
    Setting.PLAINTEXT_SSH_KEY_SCAN, Setting.PLAINTEXT_DOTENV_SCAN,
    -> false
    else -> !key.startsWith("ssh_") && !key.startsWith("gpg_agent") &&
        !key.startsWith("cli_") && key != Setting.CLI &&
        !key.startsWith("browser_extension") && !key.startsWith("environments")
}

@Composable
fun SettingPaneContent(
    title: String,
    items: List<SettingPaneItem>,
) {
    val panelState = rememberSettingPaneState(items)
    SettingPaneContent2(
        title = title,
        state = panelState.value,
    )
}

@Composable
fun rememberSettingPaneState(
    items: List<SettingPaneItem>,
): State<SettingPaneState> {
    val di = currentKoinScope()
    return remember(items, di, hub) {
        val platform = CurrentPlatform

        fun create(
            item: SettingPaneItem.Item,
            group: String = "",
            args: Any? = null,
        ) = hub[item.key]
            ?.invoke(di)
            ?.map { content ->
                val compositeKey = group + ":" + item.key + ":" + item.suffix
                SettingPaneState.Component(
                    compositeKey = compositeKey,
                    itemKey = item.key,
                    groupKey = group,
                    args = args,
                    content = content
                        ?.takeIf {
                            val isValid = it.platformClasses.isEmpty() ||
                                    it.platformClasses.any { clazz -> clazz.isInstance(platform) }
                            isValid
                        }
                        ?.content,
                )
            }

        val componentDivider = "divider"
        val componentFlows = mutableListOf<Flow<SettingPaneState.Component>>()
        items.forEach { item ->
            when (item) {
                is SettingPaneItem.Group -> {
                    val shouldAddDivider =
                    // Do not add a divider on top of the
                        // blank list.
                        componentFlows.isNotEmpty() || item.title != null
                    if (shouldAddDivider) {
                        val divider = create(
                            item = SettingPaneItem.Item(componentDivider),
                            group = item.key,
                            args = item.toSectionArgs(),
                        )
                        if (divider != null) componentFlows.add(divider)
                    }
                    item.list.forEach { childItem ->
                        val e = create(childItem, group = item.key)
                        if (e != null) componentFlows.add(e)
                    }
                }

                is SettingPaneItem.Item -> {
                    val e = create(item)
                    if (e != null) componentFlows.add(e)
                }
            }
        }
        componentFlows
            .foldAsList()
            .map { components ->
                val result = mutableListOf<SettingPaneState.Component>()
                val filteredComponents = components
                    .filter { it.content != null }
                filteredComponents
                    .forEachIndexed { index, component ->
                        val isDivider = component.itemKey == componentDivider
                        if (isDivider) {
                            val hasItemsFromTheSameGroup =
                                component.groupKey == filteredComponents.getOrNull(index + 1)?.groupKey
                            if (result.isNotEmpty() && hasItemsFromTheSameGroup) {
                                result.add(component)
                            }
                        } else {
                            result.add(component)
                        }
                    }
                SettingPaneState(
                    list = Loadable.Ok(result.toImmutableList()),
                )
            }
    }.collectAsState(initial = SettingPaneState())
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalMaterialApi::class,
)
@Composable
fun SettingPaneContent2(
    title: String,
    state: SettingPaneState,
) {
    val listKeys = remember(state.list) {
        val list = (state.list as? Loadable.Ok)?.value
        list?.map { it.compositeKey }.orEmpty()
    }
    // The pane opens in Loading, so its rows come later.
    val (listState, scrollBehavior, focus) = rememberListScreenState(
        listKeys = listKeys,
        focusFirstOnEnter = true,
    )
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(title)
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
        listModifier = focus.listModifier,
        listState = listState,
    ) {
        when (val contentState = state.list) {
            is Loadable.Loading -> {
                item("skeleton") {
                    SkeletonItem()
                }
            }

            is Loadable.Ok -> {
                val list = contentState.value
                if (list.isEmpty()) {
                    item("empty") {
                        EmptyView()
                    }
                }

                settingPaneItems(
                    list = list,
                    focus = focus,
                )
            }
        }
    }
}

private fun LazyListScope.settingPaneItems(
    list: List<SettingPaneState.Component>,
    focus: ListFocus,
) {
    itemsIndexed(
        items = list,
        key = { _, model -> model.compositeKey },
    ) { index, model ->
        val shapeState = getShapeState(
            list,
            index,
            predicate = { item, _ ->
                item.groupKey == model.groupKey &&
                        item.itemKey != "divider"
            },
        )
        // A column stacks the content like a lazy item does.
        Column(
            modifier = focus.target(model.compositeKey),
        ) {
            CompositionLocalProvider(
                LocalSettingItemArgs provides model.args,
                LocalItemShapeState provides shapeState,
            ) {
                model.content?.invoke()
            }
        }
    }
}
