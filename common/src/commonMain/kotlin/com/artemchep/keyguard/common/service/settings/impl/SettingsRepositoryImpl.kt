package com.artemchep.keyguard.common.service.settings.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.flatMap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AllowScreenshots
import com.artemchep.keyguard.common.model.AppColors
import com.artemchep.keyguard.common.model.AppFont
import com.artemchep.keyguard.common.model.AppReleaseCache
import com.artemchep.keyguard.common.model.AppTheme
import com.artemchep.keyguard.common.model.AppUpdateDelay
import com.artemchep.keyguard.common.model.AppUpdateLevel
import com.artemchep.keyguard.common.model.AppVersionLog
import com.artemchep.keyguard.common.model.AttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.AutoUnlockSettings
import com.artemchep.keyguard.common.model.AutotypeSpeed
import com.artemchep.keyguard.common.model.GlobalShortcutAction
import com.artemchep.keyguard.common.model.GlobalShortcutConfig
import com.artemchep.keyguard.common.model.GlobalShortcutsConfig
import com.artemchep.keyguard.common.model.GpgAgentFilter
import com.artemchep.keyguard.common.model.GpgKeyserverConfig
import com.artemchep.keyguard.common.model.NavAnimation
import com.artemchep.keyguard.common.model.NavItemsConfig
import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.common.model.SshAgentFilter
import com.artemchep.keyguard.common.service.Files
import com.artemchep.keyguard.common.service.agent.AGENT_APPROVAL_PROMPT_TIMEOUT
import com.artemchep.keyguard.common.service.agent.AGENT_APPROVAL_WINDOW_NEVER_ASK
import com.artemchep.keyguard.common.service.agent.AgentApprovalCacheConfigProvider
import com.artemchep.keyguard.common.service.agent.AgentApprovalCacheConfigState
import com.artemchep.keyguard.common.service.agent.AgentApprovalCachePolicy
import com.artemchep.keyguard.common.service.keyvalue.KeyValuePreference
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.RealKeyValuePreference
import com.artemchep.keyguard.common.service.keyvalue.asDuration
import com.artemchep.keyguard.common.service.keyvalue.backup.KeyValueBackupState
import com.artemchep.keyguard.common.service.keyvalue.backup.KeyValueBackupUtil
import com.artemchep.keyguard.common.service.keyvalue.getEnumNullable
import com.artemchep.keyguard.common.service.keyvalue.getObject
import com.artemchep.keyguard.common.service.keyvalue.getSerializable
import com.artemchep.keyguard.common.service.keyvalue.mapToObjectPreference
import com.artemchep.keyguard.common.service.keyvalue.setAndCommit
import com.artemchep.keyguard.common.service.licensekey.model.LicenseEntitlement
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.service.settings.entity.VersionLogEntity
import com.artemchep.keyguard.common.service.settings.entity.of
import com.artemchep.keyguard.common.service.settings.entity.toDomain
import com.artemchep.keyguard.common.service.shortcut.GlobalShortcutsConfigState
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.platform.util.defaultAutofillLockedSuggestions
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.platform.util.isRelease
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * @author Artem Chepurnyi
 */
class SettingsRepositoryImpl(
    private val store: KeyValueStore,
    private val json: Json,
    private val base64Service: Base64Service,
    private val portable: Boolean = isPortable,
) : SettingsReadWriteRepository {
    companion object {
        private const val KEY_AUTOFILL_DEFAULT_MATCH_DETECTION = "autofill.default_match_detection"
        private const val KEY_AUTOFILL_LOCKED_SUGGESTIONS = "autofill.locked_suggestions"
        private const val KEY_AUTOFILL_INLINE_SUGGESTIONS = "autofill.inline_suggestions"
        private const val KEY_AUTOFILL_KEYBOARD_MOVE_TO_NEXT_FIELD = "autofill.keyboard_move_to_next_field"
        private const val KEY_AUTOFILL_KEYBOARD_SWITCH_BACK = "autofill.keyboard_switch_back"
        private const val KEY_AUTOFILL_MANUAL_SELECTION = "autofill.manual_selection"
        private const val KEY_AUTOFILL_RESPECT_AUTOFILL_OFF = "autofill.respect_autofill_off"
        private const val KEY_AUTOFILL_SAVE_REQUEST = "autofill.save_request"
        private const val KEY_AUTOFILL_SAVE_URI = "autofill.save_uri"
        private const val KEY_PASSKEY_RELAY_SERVER = "passkey.relay_server"
        private const val KEY_AUTOFILL_ADVERTISE_PASSKEYS_SUPPORT = "autofill.advertise_passkeys_support"
        private const val KEY_AUTOFILL_ADVERTISE_PASSWORDS_SUPPORT = "autofill.advertise_passwords_support"
        private const val KEY_AUTOFILL_COPY_TOTP = "autofill.copy_totp"
        private const val KEY_VAULT_PERSIST = "vault_persist"
        private const val KEY_VAULT_REBOOT = "vault_reboot"
        private const val KEY_VAULT_TIMEOUT = "vault_timeout"
        private const val KEY_VAULT_SCREEN_LOCK = "vault_screen_lock"
        private const val KEY_AUTO_UNLOCK_METHOD = "auto_unlock_method"
        private const val KEY_AUTO_UNLOCK_BIOMETRIC_FALLBACK = "auto_unlock_biometric_fallback"
        private const val KEY_BIOMETRIC_TIMEOUT = "biometric_timeout"
        private const val KEY_BIOMETRIC_REQUIRE_CONFIRMATION = "biometric_require_confirmation"
        private const val KEY_CLIPBOARD_CLEAR_DELAY = "clipboard_clear_delay"
        private const val KEY_CLIPBOARD_UPDATE_DURATION = "clipboard_update_duration"
        private const val KEY_CONCEAL_FIELDS = "conceal_fields"
        private const val KEY_ALLOW_SCREENSHOTS = "allow_screenshots"
        private const val KEY_ALLOW_SCREENSHOTS_ENUM = "allow_screenshots2"
        private const val KEY_CHECK_PWNED_PASSWORDS = "watchtower_check_pwned_passwords"
        private const val KEY_CHECK_PWNED_SERVICES = "watchtower_check_pwned_services"
        private const val KEY_CHECK_TWO_FA = "watchtower_check_two_fa"
        private const val KEY_CHECK_PIN_PASSWORDS = "watchtower_check_pin_passwords"
        private const val KEY_CHECK_PASSKEYS = "watchtower_check_passkeys"
        private const val KEY_WRITE_ACCESS = "exp.22.write_access"
        private const val KEY_DEBUG_PREMIUM = "debug_premium"
        private const val KEY_DEBUG_SCREEN_DELAY = "debug_screen_delay"
        private const val KEY_CACHE_PREMIUM = "cache_premium"
        private const val KEY_CACHE_LICENSE_EXPIRY = "cache_license_expiry"
        private const val CACHE_LICENSE_EXPIRY_LIFETIME = "lifetime"
        private const val KEY_CACHE_NAV_ITEMS_CONFIG = "cache_nav_items_config"
        private const val KEY_APP_ICONS = "app_icons"
        private const val KEY_WEBSITE_ICONS = "website_icons"
        private const val KEY_MARKDOWN = "markdown"
        private const val KEY_AUTOTYPE_SPEED = "autotype_speed"
        private const val KEY_WEBDAV_TRANSACTIONS = "webdav_transactions"
        private const val KEY_ATTACHMENTS_OFFLINE_ALL = "attachments_offline_all"
        private const val KEY_ATTACHMENTS_OFFLINE_MAX_SIZE = "attachments_offline_all.max_size"
        private const val KEY_ATTACHMENTS_OFFLINE_NETWORK = "attachments_offline_all.network"
        private const val KEY_SSH_AGENT = "ssh_agent"
        private const val KEY_SSH_AGENT_APPROVAL_WINDOW = "ssh_agent.approval_window"
        private const val KEY_SSH_AGENT_APPROVAL_CACHE_POLICY = "ssh_agent.approval_cache_policy"
        private const val KEY_SSH_AGENT_APPROVAL_TIMEOUT = "ssh_agent.approval_timeout"
        private const val KEY_SSH_AGENT_DISPLAY_KEY_NAMES = "ssh_agent.display_key_names"
        private const val KEY_SSH_AGENT_BOOKMARKS_CONFIG = "ssh_agent.bookmarks_config"
        private const val KEY_SSH_AGENT_FILTER = "ssh_agent.filters"
        private const val KEY_GPG_AGENT = "gpg_agent"
        private const val KEY_BROWSER_EXTENSION = "browser_extension"
        private const val KEY_BROWSER_EXTENSION_WEBSOCKET = "browser_extension.websocket"
        private const val KEY_BROWSER_EXTENSION_APPROVAL_WINDOW = "browser_extension.approval_window"
        private const val KEY_BROWSER_EXTENSION_APPROVAL_CACHE_POLICY = "browser_extension.approval_cache_policy"
        private const val KEY_BROWSER_EXTENSION_APPROVAL_TIMEOUT = "browser_extension.approval_timeout"
        private const val KEY_BROWSER_EXTENSION_REMOVED_CONNECTORS = "browser_extension.removed_connectors"
        private const val KEY_GPG_AGENT_APPROVAL_WINDOW = "gpg_agent.approval_window"
        private const val KEY_GPG_AGENT_APPROVAL_CACHE_POLICY = "gpg_agent.approval_cache_policy"
        private const val KEY_GPG_AGENT_APPROVAL_TIMEOUT = "gpg_agent.approval_timeout"
        private const val KEY_ENVIRONMENTS_MCP_APPROVAL_WINDOW = "environments.mcp.approval_window"
        private const val KEY_ENVIRONMENTS_MCP_APPROVAL_CACHE_POLICY = "environments.mcp.approval_cache_policy"
        private const val KEY_ENVIRONMENTS_MCP_APPROVAL_TIMEOUT = "environments.mcp.approval_timeout"
        private const val KEY_CLI_APPROVAL_WINDOW = "cli.approval_window"
        private const val KEY_CLI_APPROVAL_CACHE_POLICY = "cli.approval_cache_policy"
        private const val KEY_CLI_APPROVAL_TIMEOUT = "cli.approval_timeout"
        private const val KEY_GPG_AGENT_DISPLAY_KEY_NAMES = "gpg_agent.display_key_names"
        private const val KEY_GPG_AGENT_FILTER = "gpg_agent.filters"
        private const val KEY_GPG_KEYSERVER_CONFIG = "gpg_agent.keyserver"
        private const val KEY_GPG_KEYSERVER_AUTO_REFRESH = "gpg_agent.keyserver_auto_refresh"
        private const val KEY_GPG_KEYSERVER_REFRESH_INTERVAL = "gpg_agent.keyserver_refresh_interval"
        private const val KEY_GPG_KEYSERVER_LAST_REFRESH = "gpg_agent.keyserver_last_refresh"
        private const val KEY_AGENT_HISTORY_RETENTION = "agent.history_retention"
        private const val KEY_GENERATOR_HISTORY_RETENTION = "generator.history_retention"
        private const val KEY_APP_UPDATE_LEVEL = "app_update.level"
        private const val KEY_APP_UPDATE_DELAY = "app_update.delay"
        private const val KEY_APP_UPDATE_CACHE = "app_update.cache"
        private const val KEY_APP_UPDATE_NOTIFIED_TAG = "app_update.notified_tag"
        private const val KEY_VERSION_LOG = "version_log"
        private const val KEY_NAV_ANIMATION = "nav_animation"
        private const val KEY_NAV_LABEL = "nav_label"
        private const val KEY_NAV_ITEMS_CONFIG = "nav_items_config"
        private const val KEY_TWO_PANEL_LAYOUT_LANDSCAPE = "two_panel_layout_landscape"
        private const val KEY_TWO_PANEL_LAYOUT_PORTRAIT = "two_panel_layout_portrait"
        private const val KEY_USE_EXTERNAL_BROWSER = "use_external_browser"
        private const val KEY_GLOBAL_SHORTCUTS = "keyboard.global_shortcuts"
        private const val KEY_START_IN_BACKGROUND = "start_in_background"
        private const val KEY_CLOSE_TO_TRAY = "close_to_tray"
        private const val KEY_MINIMIZE_ON_COPY = "minimize_on_copy"
        private const val KEY_UI_SCALE = "ui_scale"
        private const val KEY_FONT = "font"
        private const val KEY_THEME = "theme"
        private const val KEY_THEME_USE_AMOLED_DARK = "theme_use_amoled_dark"
        private const val KEY_THEME_M3_EXPRESSIVE = "theme_m3_expressive"
        private const val KEY_ONBOARDING_LAST_VISIT = "onboarding_last_visit"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_GRAVATAR = "gravatar"
        private const val KEY_COLORS = "colors"
        private const val KEY_LOCALE = "locale"
        private const val KEY_DATABASE_EXPOSED_KEY = "database_exposed_key"
        private const val KEY_CONTENT_PUBLIC_KEY = "content_public_key"

        private const val NONE_DURATION = -1L
    }

    private val autofillDefaultMatchDetectionPref =
        store.getString(KEY_AUTOFILL_DEFAULT_MATCH_DETECTION, "")

    private val autofillLockedSuggestionsPref =
        store.getBoolean(KEY_AUTOFILL_LOCKED_SUGGESTIONS, CurrentPlatform.defaultAutofillLockedSuggestions())

    private val autofillInlineSuggestionsPref =
        store.getBoolean(KEY_AUTOFILL_INLINE_SUGGESTIONS, true)

    private val autofillKeyboardMoveToNextFieldPref =
        store.getBoolean(KEY_AUTOFILL_KEYBOARD_MOVE_TO_NEXT_FIELD, true)

    private val autofillKeyboardSwitchBackPref =
        store.getBoolean(KEY_AUTOFILL_KEYBOARD_SWITCH_BACK, true)

    private val autofillManualSelectionPref =
        store.getBoolean(KEY_AUTOFILL_MANUAL_SELECTION, true)

    private val autofillRespectAutofillOffPref =
        store.getBoolean(KEY_AUTOFILL_RESPECT_AUTOFILL_OFF, false)

    private val autofillSaveRequestPref =
        store.getBoolean(KEY_AUTOFILL_SAVE_REQUEST, true)

    private val autofillSaveUriPref =
        store.getBoolean(KEY_AUTOFILL_SAVE_URI, false)

    private val passkeyRelayServerPref = store.getObject<PasskeyRelayServer?>(
        key = KEY_PASSKEY_RELAY_SERVER,
        defaultValue = null,
        serialize = { it?.key.orEmpty() },
        deserialize = PasskeyRelayServer::fromKey,
    )

    private val advertisePasskeysSupportPref =
        store.getBoolean(KEY_AUTOFILL_ADVERTISE_PASSKEYS_SUPPORT, true)

    private val advertisePasswordsSupportPref =
        store.getBoolean(KEY_AUTOFILL_ADVERTISE_PASSWORDS_SUPPORT, true)

    private val autofillCopyTotpPref =
        store.getBoolean(KEY_AUTOFILL_COPY_TOTP, true)

    private val vaultPersistPref = store.getBoolean(KEY_VAULT_PERSIST, false)

    private val vaultLockAfterRebootPref = store.getBoolean(KEY_VAULT_REBOOT, false)

    private val vaultTimeoutPref = store.getLong(KEY_VAULT_TIMEOUT, NONE_DURATION)

    private val vaultScreenLockPref = store.getBoolean(KEY_VAULT_SCREEN_LOCK, true)

    private val autoUnlockMethodPref = store.getEnumNullable(KEY_AUTO_UNLOCK_METHOD, lens = AutoUnlockMethod::key)

    private val autoUnlockBiometricFallbackPref = store.getBoolean(KEY_AUTO_UNLOCK_BIOMETRIC_FALLBACK, true)

    private val biometricTimeoutPref = store.getLong(KEY_BIOMETRIC_TIMEOUT, NONE_DURATION)

    private val biometricRequireConfirmationPref =
        store.getBoolean(KEY_BIOMETRIC_REQUIRE_CONFIRMATION, false)

    private val clipboardClearDelayPref =
        store.getLong(KEY_CLIPBOARD_CLEAR_DELAY, NONE_DURATION)

    private val clipboardUpdateDurationPref =
        store.getLong(KEY_CLIPBOARD_UPDATE_DURATION, NONE_DURATION)

    private val concealFieldsPref =
        store.getBoolean(KEY_CONCEAL_FIELDS, true)

    private val allowScreenshotsPref = kotlin.run {
        // Be default allow screenshots when running a
        // debug build. This is needed to allow recording of
        // connected tests.
        val default = !isRelease
        store.getBoolean(KEY_ALLOW_SCREENSHOTS, default)
    }

    private val allowScreenshotsEnumPref =
        store.getEnumNullable(KEY_ALLOW_SCREENSHOTS_ENUM, lens = AllowScreenshots::key)

    private val isWatch = CurrentPlatform.hasWatch()
    private val checkPwnedPasswordsPref =
        store.getBoolean(KEY_CHECK_PWNED_PASSWORDS, !isWatch)

    private val checkPwnedServicesPref =
        store.getBoolean(KEY_CHECK_PWNED_SERVICES, !isWatch)

    private val checkTwoFAPref =
        store.getBoolean(KEY_CHECK_TWO_FA, !isWatch)

    private val checkPinPasswordsPref =
        store.getBoolean(KEY_CHECK_PIN_PASSWORDS, true)

    private val checkPasskeysPref =
        store.getBoolean(KEY_CHECK_PASSKEYS, !isWatch)

    private val writeAccessPref =
        store.getBoolean(KEY_WRITE_ACCESS, true)

    private val debugPremiumPref =
        store.getBoolean(KEY_DEBUG_PREMIUM, false)

    private val debugScreenDelayPref =
        store.getBoolean(KEY_DEBUG_SCREEN_DELAY, false)

    private val cachePremiumPref =
        store.getBoolean(KEY_CACHE_PREMIUM, false)

    private val cacheLicenseExpiryPref =
        store.getObject<LicenseEntitlement.Expiry?>(
            KEY_CACHE_LICENSE_EXPIRY,
            defaultValue = null,
            serialize = { expiry ->
                when (expiry) {
                    null -> ""
                    LicenseEntitlement.Expiry.Lifetime -> CACHE_LICENSE_EXPIRY_LIFETIME
                    is LicenseEntitlement.Expiry.PaidThrough -> expiry.yearMonth
                }
            },
            deserialize = { value ->
                when (value) {
                    "" -> null
                    CACHE_LICENSE_EXPIRY_LIFETIME -> LicenseEntitlement.Expiry.Lifetime
                    else -> LicenseEntitlement.Expiry.PaidThrough(value)
                }
            },
        )

    private val appIconsPref =
        store.getBoolean(KEY_APP_ICONS, true)

    private val websiteIconsPref =
        store.getBoolean(KEY_WEBSITE_ICONS, true)

    private val markdownPref =
        store.getBoolean(KEY_MARKDOWN, true)

    private val autotypeSpeedPref = store.getObject(
        key = KEY_AUTOTYPE_SPEED,
        defaultValue = AutotypeSpeed.Fast,
        serialize = AutotypeSpeed::storageKey,
        deserialize = AutotypeSpeed::fromStorageKey,
    )

    private val webDavTransactionsPref =
        store.getBoolean(KEY_WEBDAV_TRANSACTIONS, true)

    private val attachmentsOfflineAllPref =
        store.getBoolean(KEY_ATTACHMENTS_OFFLINE_ALL, false)

    private val attachmentsOfflineMaxSizePref =
        store.getLong(KEY_ATTACHMENTS_OFFLINE_MAX_SIZE, AttachmentsOfflineMaxSize.DEFAULT)

    private val attachmentsOfflineNetworkPref = store.getObject(
        key = KEY_ATTACHMENTS_OFFLINE_NETWORK,
        defaultValue = AttachmentsOfflineNetwork.DEFAULT,
        serialize = AttachmentsOfflineNetwork::code,
        deserialize = AttachmentsOfflineNetwork::of,
    )

    private val sshAgentPref =
        store.getBoolean(KEY_SSH_AGENT, false)

    private val defaultAgentApprovalWindow = with(Duration) {
        5L.minutes
    }

    private val sshAgentApproval = AgentApprovalPreferences(
        store = store,
        windowKey = KEY_SSH_AGENT_APPROVAL_WINDOW,
        cachePolicyKey = KEY_SSH_AGENT_APPROVAL_CACHE_POLICY,
        defaultWindow = defaultAgentApprovalWindow,
    )

    private val sshAgentDisplayKeyNamesPref =
        store.getBoolean(KEY_SSH_AGENT_DISPLAY_KEY_NAMES, false)

    private val sshAgentBookmarksConfigPref =
        store.getBoolean(KEY_SSH_AGENT_BOOKMARKS_CONFIG, false)

    private val sshAgentFilterPref =
        store.getSerializable(
            json,
            KEY_SSH_AGENT_FILTER,
            defaultValue = SshAgentFilter(),
        )

    private val gpgAgentPref =
        store.getBoolean(KEY_GPG_AGENT, false)

    private val browserExtensionPref =
        store.getBoolean(KEY_BROWSER_EXTENSION, true)

    private val browserExtensionWebSocketPref =
        store.getBoolean(KEY_BROWSER_EXTENSION_WEBSOCKET, false)

    private val browserExtensionRemovedConnectorsPref =
        store.getSerializable<Set<String>>(
            json,
            KEY_BROWSER_EXTENSION_REMOVED_CONNECTORS,
            defaultValue = emptySet(),
        )

    private val gpgAgentApproval = AgentApprovalPreferences(
        store = store,
        windowKey = KEY_GPG_AGENT_APPROVAL_WINDOW,
        cachePolicyKey = KEY_GPG_AGENT_APPROVAL_CACHE_POLICY,
        defaultWindow = defaultAgentApprovalWindow,
    )

    // An MCP client, a local .env file, or a terminal tab keeps its
    // approvals until the vault locks. The cache policies have no setting,
    // as these approvals are keyed by the broker's connection or by the
    // terminal session, not by the caller's application.
    private val environmentsMcpApproval = AgentApprovalPreferences(
        store = store,
        windowKey = KEY_ENVIRONMENTS_MCP_APPROVAL_WINDOW,
        cachePolicyKey = KEY_ENVIRONMENTS_MCP_APPROVAL_CACHE_POLICY,
        defaultWindow = Duration.INFINITE,
    )

    private val cliApproval = AgentApprovalPreferences(
        store = store,
        windowKey = KEY_CLI_APPROVAL_WINDOW,
        cachePolicyKey = KEY_CLI_APPROVAL_CACHE_POLICY,
        defaultWindow = Duration.INFINITE,
    )

    // A browser keeps the approval of an item on a site. The cache policy
    // has no setting: the approvals are keyed by the pairing, the site,
    // and the item, not by the caller's application. By default a paired
    // browser fills matching items without asking, as other password
    // managers do; re-prompt items and unmatched items still ask.
    private val browserExtensionApproval = AgentApprovalPreferences(
        store = store,
        windowKey = KEY_BROWSER_EXTENSION_APPROVAL_WINDOW,
        cachePolicyKey = KEY_BROWSER_EXTENSION_APPROVAL_CACHE_POLICY,
        defaultWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK,
    )

    // An infinite timeout is stored as Long.MAX_VALUE, which
    // reads back as infinite.
    private val sshAgentApprovalTimeoutPref =
        store.getLong(KEY_SSH_AGENT_APPROVAL_TIMEOUT, AGENT_APPROVAL_PROMPT_TIMEOUT.inWholeMilliseconds)

    private val gpgAgentApprovalTimeoutPref =
        store.getLong(KEY_GPG_AGENT_APPROVAL_TIMEOUT, AGENT_APPROVAL_PROMPT_TIMEOUT.inWholeMilliseconds)

    private val environmentsMcpApprovalTimeoutPref =
        store.getLong(KEY_ENVIRONMENTS_MCP_APPROVAL_TIMEOUT, AGENT_APPROVAL_PROMPT_TIMEOUT.inWholeMilliseconds)

    private val cliApprovalTimeoutPref =
        store.getLong(KEY_CLI_APPROVAL_TIMEOUT, AGENT_APPROVAL_PROMPT_TIMEOUT.inWholeMilliseconds)

    private val browserExtensionApprovalTimeoutPref =
        store.getLong(KEY_BROWSER_EXTENSION_APPROVAL_TIMEOUT, AGENT_APPROVAL_PROMPT_TIMEOUT.inWholeMilliseconds)

    private val gpgAgentDisplayKeyNamesPref =
        store.getBoolean(KEY_GPG_AGENT_DISPLAY_KEY_NAMES, false)

    private val gpgAgentFilterPref =
        store.getSerializable(
            json,
            KEY_GPG_AGENT_FILTER,
            defaultValue = GpgAgentFilter(),
        )

    private val gpgKeyserverConfigPref =
        store.getSerializable(
            json,
            KEY_GPG_KEYSERVER_CONFIG,
            defaultValue = GpgKeyserverConfig(),
        )

    private val gpgKeyserverAutoRefreshPref =
        store.getBoolean(KEY_GPG_KEYSERVER_AUTO_REFRESH, false)

    private val gpgKeyserverRefreshIntervalPref =
        store.getLong(
            key = KEY_GPG_KEYSERVER_REFRESH_INTERVAL,
            with(Duration) {
                7L.days
            }.inWholeMilliseconds,
        )

    private val agentHistoryRetentionPref =
        store.getLong(
            key = KEY_AGENT_HISTORY_RETENTION,
            Duration.INFINITE.inWholeMilliseconds,
        )

    private val generatorHistoryRetentionPref =
        store.getLong(
            key = KEY_GENERATOR_HISTORY_RETENTION,
            Duration.INFINITE.inWholeMilliseconds,
        )

    private val appUpdateLevelPref =
        store.getEnumNullable(KEY_APP_UPDATE_LEVEL, lens = AppUpdateLevel::key)

    private val appUpdateDelayPref =
        store.getLong(
            key = KEY_APP_UPDATE_DELAY,
            AppUpdateDelay.DEFAULT.inWholeMilliseconds,
        )

    private val appUpdateCachePref =
        store.getSerializable<AppReleaseCache?>(
            json,
            KEY_APP_UPDATE_CACHE,
            defaultValue = null,
        )

    private val appUpdateNotifiedTagPref =
        store.getString(KEY_APP_UPDATE_NOTIFIED_TAG, "")

    private val gpgKeyserverLastRefreshInstantPref =
        store.getObject<Instant?>(
            KEY_GPG_KEYSERVER_LAST_REFRESH,
            defaultValue = null,
            serialize = { instant ->
                val millis = instant?.toEpochMilliseconds()
                millis?.toString().orEmpty()
            },
            deserialize = { millis ->
                millis
                    .toLongOrNull()
                    ?.let(Instant::fromEpochMilliseconds)
            },
        )

    private val themeUseAmoledDarkPref =
        store.getBoolean(KEY_THEME_USE_AMOLED_DARK, false)

    private val themeM3Expressive =
        store.getBoolean(KEY_THEME_M3_EXPRESSIVE, true)

    private val keepScreenOnPref =
        store.getBoolean(KEY_KEEP_SCREEN_ON, true)

    private val gravatarPref =
        store.getBoolean(KEY_GRAVATAR, true)

    private val navLabelPref =
        store.getBoolean(KEY_NAV_LABEL, true)

    private val navItemsConfigPref =
        store.getSerializable<NavItemsConfig?>(
            json,
            KEY_NAV_ITEMS_CONFIG,
            defaultValue = null,
        )

    private val cacheNavItemsConfigPref =
        store.getSerializable<NavItemsConfig?>(
            json,
            KEY_CACHE_NAV_ITEMS_CONFIG,
            defaultValue = null,
        )

    private val allowTwoPanelLayoutInLandscapePref =
        store.getBoolean(KEY_TWO_PANEL_LAYOUT_LANDSCAPE, true)

    private val allowTwoPanelLayoutInPortraitPref =
        store.getBoolean(KEY_TWO_PANEL_LAYOUT_PORTRAIT, true)

    private val useExternalBrowserPref =
        store.getBoolean(KEY_USE_EXTERNAL_BROWSER, false)

    private val globalShortcutsRawPref =
        store.getString(
            key = KEY_GLOBAL_SHORTCUTS,
            defaultValue = json.encodeToString(GlobalShortcutsConfig()),
        )

    private val globalShortcutsConfigState =
        GlobalShortcutsConfigState(
            preference = globalShortcutsRawPref,
            json = json,
        )

    private val globalShortcutsPref = globalShortcutsRawPref
        .coordinated(
            set = { _, persist ->
                globalShortcutsConfigState.update(persist)
            },
            delete = globalShortcutsConfigState::update,
        )

    private val startInBackgroundPref =
        store.getBoolean(KEY_START_IN_BACKGROUND, true)

    private val closeToTrayPref =
        store.getBoolean(KEY_CLOSE_TO_TRAY, true)

    private val minimizeOnCopyPref =
        store.getBoolean(KEY_MINIMIZE_ON_COPY, false)

    private val uiScalePref =
        store.getFloat(KEY_UI_SCALE, 1f)

    private val navAnimationPref =
        store.getEnumNullable(KEY_NAV_ANIMATION, lens = NavAnimation::key)

    private val fontPref =
        store.getEnumNullable(KEY_FONT, lens = AppFont::key)

    private val themePref =
        store.getEnumNullable(KEY_THEME, lens = AppTheme::key)

    private val colorsPref =
        store.getEnumNullable(KEY_COLORS, lens = AppColors::key)

    private val localePref =
        store.getString(KEY_LOCALE, "")

    private val onboardingLastVisitInstantPref =
        store.getObject<Instant?>(
            KEY_ONBOARDING_LAST_VISIT,
            defaultValue = null,
            serialize = { instant ->
                val millis = instant?.toEpochMilliseconds()
                millis?.toString().orEmpty()
            },
            deserialize = { millis ->
                millis
                    .toLongOrNull()
                    ?.let(Instant::fromEpochMilliseconds)
            },
        )

    private val versionLogPref =
        store.getSerializable<VersionLogEntity?>(
            json,
            KEY_VERSION_LOG,
            defaultValue = null,
        )

    private val databaseExposedPref =
        store.getObject<ByteArray?>(
            KEY_DATABASE_EXPOSED_KEY,
            defaultValue = null,
            serialize = { keyRaw ->
                keyRaw
                    ?.let(base64Service::encodeToString)
                    .orEmpty()
            },
            deserialize = { keyBase64 ->
                if (keyBase64.isEmpty()) return@getObject null
                keyBase64.let(base64Service::decode)
            },
        )

    private val exposedContentPublicKeyPref =
        store.getObject<ByteArray?>(
            KEY_CONTENT_PUBLIC_KEY,
            defaultValue = null,
            serialize = { keyRaw ->
                keyRaw
                    ?.let(base64Service::encodeToString)
                    .orEmpty()
            },
            deserialize = { keyBase64 ->
                if (keyBase64.isEmpty()) return@getObject null
                keyBase64.let(base64Service::decode)
            },
        )

    private val internalPrefKeys = setOf(
        // A settings restore must preserve this device's choice about locked login labels.
        KEY_AUTOFILL_LOCKED_SUGGESTIONS,
        // Hardware access is an opt-in for this device only.
        KEY_AUTO_UNLOCK_METHOD,
        KEY_AUTO_UNLOCK_BIOMETRIC_FALLBACK,
        KEY_WRITE_ACCESS,
        KEY_DEBUG_PREMIUM,
        KEY_DEBUG_SCREEN_DELAY,
        KEY_CACHE_PREMIUM,
        KEY_CACHE_LICENSE_EXPIRY,
        KEY_CACHE_NAV_ITEMS_CONFIG,
        KEY_ONBOARDING_LAST_VISIT,
        KEY_VERSION_LOG,
        KEY_DATABASE_EXPOSED_KEY,
        KEY_CONTENT_PUBLIC_KEY,
        KEY_GPG_KEYSERVER_LAST_REFRESH,
        KEY_APP_UPDATE_CACHE,
        KEY_APP_UPDATE_NOTIFIED_TAG,
    )

    private val allPrefs by lazy {
        listOf(
            autofillDefaultMatchDetectionPref,
            autofillLockedSuggestionsPref,
            autofillInlineSuggestionsPref,
            autofillKeyboardMoveToNextFieldPref,
            autofillKeyboardSwitchBackPref,
            autofillManualSelectionPref,
            autofillRespectAutofillOffPref,
            autofillSaveRequestPref,
            autofillSaveUriPref,
            passkeyRelayServerPref,
            autofillCopyTotpPref,
            vaultPersistPref,
            vaultLockAfterRebootPref,
            vaultTimeoutPref,
            vaultScreenLockPref,
            autoUnlockMethodPref,
            autoUnlockBiometricFallbackPref,
            biometricTimeoutPref,
            biometricRequireConfirmationPref,
            clipboardClearDelayPref,
            clipboardUpdateDurationPref,
            concealFieldsPref,
            allowScreenshotsPref,
            checkPwnedPasswordsPref,
            checkPwnedServicesPref,
            checkTwoFAPref,
            checkPinPasswordsPref,
            checkPasskeysPref,
            writeAccessPref,
            debugPremiumPref,
            debugScreenDelayPref,
            cachePremiumPref,
            cacheLicenseExpiryPref,
            appIconsPref,
            websiteIconsPref,
            markdownPref,
            webDavTransactionsPref,
            attachmentsOfflineAllPref,
            attachmentsOfflineMaxSizePref,
            attachmentsOfflineNetworkPref,
            autotypeSpeedPref,
            sshAgentPref,
            sshAgentApproval.windowPref,
            sshAgentApproval.cachePolicyPref,
            sshAgentApprovalTimeoutPref,
            sshAgentDisplayKeyNamesPref,
            sshAgentBookmarksConfigPref,
            sshAgentFilterPref,
            gpgAgentPref,
            gpgAgentApproval.windowPref,
            gpgAgentApproval.cachePolicyPref,
            gpgAgentApprovalTimeoutPref,
            gpgAgentDisplayKeyNamesPref,
            gpgAgentFilterPref,
            browserExtensionPref,
            browserExtensionWebSocketPref,
            browserExtensionApproval.windowPref,
            browserExtensionApprovalTimeoutPref,
            gpgKeyserverConfigPref,
            gpgKeyserverAutoRefreshPref,
            gpgKeyserverRefreshIntervalPref,
            gpgKeyserverLastRefreshInstantPref,
            agentHistoryRetentionPref,
            generatorHistoryRetentionPref,
            appUpdateLevelPref,
            appUpdateDelayPref,
            appUpdateCachePref,
            appUpdateNotifiedTagPref,
            themeUseAmoledDarkPref,
            keepScreenOnPref,
            gravatarPref,
            navLabelPref,
            navItemsConfigPref,
            cacheNavItemsConfigPref,
            allowTwoPanelLayoutInLandscapePref,
            allowTwoPanelLayoutInPortraitPref,
            useExternalBrowserPref,
            globalShortcutsPref,
            startInBackgroundPref,
            closeToTrayPref,
            minimizeOnCopyPref,
            uiScalePref,
            navAnimationPref,
            fontPref,
            themePref,
            colorsPref,
            localePref,
            onboardingLastVisitInstantPref,
            versionLogPref,
        )
    }

    override fun getPrefs(
        includeInternalPrefs: Boolean,
    ): List<KeyValuePreference<*>> = if (includeInternalPrefs) {
        allPrefs
    } else {
        allPrefs
            .filter { it.key !in internalPrefKeys }
    }

    override fun backup(): IO<KeyValueBackupState> = ioEffect {
        val prefs = getPrefs(includeInternalPrefs = false)
        KeyValueBackupUtil.backup(prefs)
            .bind()
    }

    override fun restore(
        state: KeyValueBackupState,
    ): IO<Unit> = ioEffect {
        val prefs = getPrefs(includeInternalPrefs = false)
        KeyValueBackupUtil
            .restore(
                prefs = prefs,
                state = state,
            )
            .bind()
    }

    //
    // Actual settings
    //

    override fun setAutofillDefaultMatchDetection(
        matchDetection: String,
    ) = autofillDefaultMatchDetectionPref
        .setAndCommit(matchDetection)

    override fun getAutofillDefaultMatchDetection() = autofillDefaultMatchDetectionPref

    override fun setAutofillLockedSuggestions(enabled: Boolean) =
        autofillLockedSuggestionsPref.setAndCommit(enabled)

    override fun getAutofillLockedSuggestions() = autofillLockedSuggestionsPref

    override fun setAutofillInlineSuggestions(inlineSuggestions: Boolean) =
        autofillInlineSuggestionsPref
            .setAndCommit(inlineSuggestions)

    override fun getAutofillInlineSuggestions() = autofillInlineSuggestionsPref

    override fun setAutofillKeyboardMoveToNextField(moveToNextField: Boolean) =
        autofillKeyboardMoveToNextFieldPref
            .setAndCommit(moveToNextField)

    override fun getAutofillKeyboardMoveToNextField() = autofillKeyboardMoveToNextFieldPref

    override fun setAutofillKeyboardSwitchBack(switchBack: Boolean) =
        autofillKeyboardSwitchBackPref
            .setAndCommit(switchBack)

    override fun getAutofillKeyboardSwitchBack() = autofillKeyboardSwitchBackPref

    override fun setAutofillManualSelection(manualSelection: Boolean) = autofillManualSelectionPref
        .setAndCommit(manualSelection)

    override fun getAutofillManualSelection() = autofillManualSelectionPref

    override fun setAutofillRespectAutofillOff(respectAutofillOff: Boolean) =
        autofillRespectAutofillOffPref
            .setAndCommit(respectAutofillOff)

    override fun getAutofillRespectAutofillOff() = autofillRespectAutofillOffPref

    override fun setAutofillSaveRequest(saveRequest: Boolean) = autofillSaveRequestPref
        .setAndCommit(saveRequest)

    override fun getAutofillSaveRequest() = autofillSaveRequestPref

    override fun setAutofillSaveUri(saveUri: Boolean) = autofillSaveUriPref
        .setAndCommit(saveUri)

    override fun getPasskeyRelayServer() = passkeyRelayServerPref

    override fun setPasskeyRelayServer(server: PasskeyRelayServer?) = passkeyRelayServerPref
        .setAndCommit(server)

    override fun getAdvertisePasskeysSupport() = advertisePasskeysSupportPref

    override fun setAdvertisePasskeysSupport(advertisePasskeysSupport: Boolean) = advertisePasskeysSupportPref
        .setAndCommit(advertisePasskeysSupport)

    override fun getAdvertisePasswordsSupport() = advertisePasswordsSupportPref

    override fun setAdvertisePasswordsSupport(advertisePasswordsSupport: Boolean) = advertisePasswordsSupportPref
        .setAndCommit(advertisePasswordsSupport)

    override fun getAutofillSaveUri() = autofillSaveUriPref

    override fun setOnboardingLastVisitInstant(instant: Instant): IO<Unit> =
        onboardingLastVisitInstantPref
            .setAndCommit(instant)

    override fun getOnboardingLastVisitInstant(): Flow<Instant?> = onboardingLastVisitInstantPref

    override fun setAutofillCopyTotp(copyTotp: Boolean) = autofillCopyTotpPref
        .setAndCommit(copyTotp)

    override fun getAutofillCopyTotp() = autofillCopyTotpPref

    override fun setVaultPersist(enabled: Boolean): IO<Unit> = vaultPersistPref
        .setAndCommit(enabled)

    // A restored settings backup can contain options that are unavailable here.
    private fun Flow<Boolean>.installedOnly(): Flow<Boolean> = if (portable) flowOf(false) else this

    override fun getVaultPersist() = vaultPersistPref.installedOnly()

    override fun setVaultLockAfterReboot(enabled: Boolean): IO<Unit> = vaultLockAfterRebootPref
        .setAndCommit(enabled)

    override fun getVaultLockAfterReboot(): Flow<Boolean> = vaultLockAfterRebootPref

    override fun setVaultTimeout(duration: Duration?) = vaultTimeoutPref
        .setAndCommit(duration)

    override fun getVaultTimeout(): Flow<Duration?> = vaultTimeoutPref
        .asDuration()

    override fun setVaultScreenLock(screenLock: Boolean) = vaultScreenLockPref
        .setAndCommit(screenLock)

    override fun getVaultScreenLock() = vaultScreenLockPref

    override fun setBiometricTimeout(duration: Duration?) = biometricTimeoutPref
        .setAndCommit(duration)

    override fun getBiometricTimeout() = biometricTimeoutPref
        .asDuration()

    override fun setAutoUnlockMethod(method: AutoUnlockMethod) = autoUnlockMethodPref.setAndCommit(method)

    override fun setAutoUnlockBiometricFallback(enabled: Boolean) =
        autoUnlockBiometricFallbackPref.setAndCommit(enabled)

    override fun getAutoUnlockSettings() = combine(
        autoUnlockMethodPref,
        autoUnlockBiometricFallbackPref,
    ) { method, fallback ->
        AutoUnlockSettings(method ?: AutoUnlockMethod.Biometric, fallback)
    }

    override fun setBiometricRequireConfirmation(
        requireConfirmation: Boolean,
    ) = biometricRequireConfirmationPref
        .setAndCommit(requireConfirmation)

    override fun getBiometricRequireConfirmation() = biometricRequireConfirmationPref

    override fun setClipboardClearDelay(duration: Duration?) = clipboardClearDelayPref
        .setAndCommit(duration)

    override fun getClipboardClearDelay() = clipboardClearDelayPref
        .asDuration()

    override fun setClipboardUpdateDuration(duration: Duration?) = clipboardUpdateDurationPref
        .setAndCommit(duration)

    override fun getClipboardUpdateDuration() = clipboardUpdateDurationPref
        .asDuration()

    override fun setConcealFields(concealFields: Boolean) = concealFieldsPref
        .setAndCommit(concealFields)

    override fun getConcealFields() = concealFieldsPref

    override fun setAllowScreenshots(allowScreenshots: AllowScreenshots) = allowScreenshotsEnumPref
        .setAndCommit(allowScreenshots)

    override fun getAllowScreenshots() = allowScreenshotsEnumPref
        .flatMapLatest { value ->
            if (value != null) {
                return@flatMapLatest flowOf(value)
            }

            // Take the default value
            // from the old boolean.
            allowScreenshotsPref
                .map { allowed ->
                    if (allowed) {
                        AllowScreenshots.LIMITED
                    } else AllowScreenshots.DISABLED
                }
        }

    override fun setCheckPwnedPasswords(checkPwnedPasswords: Boolean) = checkPwnedPasswordsPref
        .setAndCommit(checkPwnedPasswords)

    override fun getCheckPwnedPasswords() = checkPwnedPasswordsPref

    override fun setCheckPwnedServices(checkPwnedServices: Boolean) = checkPwnedServicesPref
        .setAndCommit(checkPwnedServices)

    override fun getCheckPwnedServices() = checkPwnedServicesPref

    override fun setCheckTwoFA(checkTwoFA: Boolean) = checkTwoFAPref
        .setAndCommit(checkTwoFA)

    override fun getCheckTwoFA() = checkTwoFAPref

    override fun setCheckPinPasswords(checkPinPasswords: Boolean) = checkPinPasswordsPref
        .setAndCommit(checkPinPasswords)

    override fun getCheckPinPasswords() = checkPinPasswordsPref

    override fun setCheckPasskeys(checkPasskeys: Boolean) = checkPasskeysPref
        .setAndCommit(checkPasskeys)

    override fun getCheckPasskeys() = checkPasskeysPref

    override fun setDebugPremium(premium: Boolean) = debugPremiumPref
        .setAndCommit(premium)

    override fun getDebugPremium() = debugPremiumPref

    override fun setWriteAccess(writeAccess: Boolean) = writeAccessPref
        .setAndCommit(writeAccess)

    override fun getWriteAccess() = writeAccessPref

    override fun setDebugScreenDelay(screenDelay: Boolean) = debugScreenDelayPref
        .setAndCommit(screenDelay)

    override fun getDebugScreenDelay() = debugScreenDelayPref

    override fun setCachePremium(premium: Boolean) = cachePremiumPref
        .setAndCommit(premium)

    override fun getCachePremium() = cachePremiumPref

    override fun setCacheLicenseExpiry(expiry: LicenseEntitlement.Expiry?) = cacheLicenseExpiryPref
        .setAndCommit(expiry)

    override fun getCacheLicenseExpiry() = cacheLicenseExpiryPref

    override fun setCacheNavItemsConfig(config: NavItemsConfig?) = cacheNavItemsConfigPref
        .setAndCommit(config)

    override fun getCacheNavItemsConfig() = cacheNavItemsConfigPref

    override fun setAppIcons(appIcons: Boolean) = appIconsPref
        .setAndCommit(appIcons)

    override fun getAppIcons() = appIconsPref

    override fun setWebsiteIcons(websiteIcons: Boolean) = websiteIconsPref
        .setAndCommit(websiteIcons)

    override fun getWebsiteIcons() = websiteIconsPref

    override fun setMarkdown(markdown: Boolean) = markdownPref
        .setAndCommit(markdown)

    override fun getMarkdown() = markdownPref

    override fun setWebDavTransactions(webDavTransactions: Boolean) = webDavTransactionsPref
        .setAndCommit(webDavTransactions)

    override fun getWebDavTransactions() = webDavTransactionsPref

    override fun setAttachmentsOfflineAll(attachmentsOfflineAll: Boolean) = attachmentsOfflineAllPref
        .setAndCommit(attachmentsOfflineAll)

    override fun getAttachmentsOfflineAll() = attachmentsOfflineAllPref

    override fun setAttachmentsOfflineMaxSize(maxSize: Long) = attachmentsOfflineMaxSizePref
        .setAndCommit(maxSize)

    override fun getAttachmentsOfflineMaxSize() = attachmentsOfflineMaxSizePref
        .map { maxSize -> maxSize.takeIf { it > 0L } ?: AttachmentsOfflineMaxSize.DEFAULT }

    override fun setAttachmentsOfflineNetwork(network: AttachmentsOfflineNetwork) = attachmentsOfflineNetworkPref
        .setAndCommit(network)

    override fun getAttachmentsOfflineNetwork() = attachmentsOfflineNetworkPref

    override fun setAutotypeSpeed(speed: AutotypeSpeed) = autotypeSpeedPref
        .setAndCommit(speed)

    override fun getAutotypeSpeed() = autotypeSpeedPref

    override fun setSshAgent(sshAgent: Boolean) = sshAgentPref
        .setAndCommit(sshAgent)

    override fun getSshAgent() = sshAgentPref.installedOnly()

    override fun setSshAgentApprovalWindow(duration: Duration) = sshAgentApproval.windowPref
        .setAndCommit(duration)

    override fun getSshAgentApprovalWindow() = sshAgentApproval.config
        .approvalWindow()

    override fun setSshAgentApprovalTimeout(duration: Duration) = sshAgentApprovalTimeoutPref
        .setAndCommit(duration)

    override fun getSshAgentApprovalTimeout() = sshAgentApprovalTimeoutPref
        .asApprovalTimeout()

    override fun setSshAgentApprovalCachePolicy(policy: AgentApprovalCachePolicy) =
        sshAgentApproval.cachePolicyPref.setAndCommit(policy)

    override fun getSshAgentApprovalCachePolicy() = sshAgentApproval.config
        .cachePolicy()

    override fun getSshAgentApprovalCacheConfig(): AgentApprovalCacheConfigProvider<AgentApprovalCachePolicy> =
        sshAgentApproval.config

    override fun setSshAgentDisplayKeyNames(displayKeyNames: Boolean) = sshAgentDisplayKeyNamesPref
        .setAndCommit(displayKeyNames)

    override fun getSshAgentDisplayKeyNames() = sshAgentDisplayKeyNamesPref

    override fun setSshAgentBookmarksConfig(enabled: Boolean) = sshAgentBookmarksConfigPref
        .setAndCommit(enabled)

    override fun getSshAgentBookmarksConfig() = sshAgentBookmarksConfigPref

    override fun setSshAgentFilter(filter: SshAgentFilter) = sshAgentFilterPref
        .setAndCommit(filter)

    override fun getSshAgentFilter() = sshAgentFilterPref

    override fun setGpgAgent(gpgAgent: Boolean) = gpgAgentPref
        .setAndCommit(gpgAgent)

    override fun getGpgAgent() = gpgAgentPref.installedOnly()

    override fun setBrowserExtensionEnabled(enabled: Boolean) = browserExtensionPref
        .setAndCommit(enabled)

    override fun getBrowserExtensionEnabled() = browserExtensionPref.installedOnly()

    override fun setBrowserExtensionWebSocket(enabled: Boolean) = browserExtensionWebSocketPref
        .setAndCommit(enabled)

    override fun getBrowserExtensionWebSocket() = browserExtensionWebSocketPref.installedOnly()

    override fun setBrowserExtensionRemovedConnectors(ids: Set<String>) = browserExtensionRemovedConnectorsPref
        .setAndCommit(ids)

    override fun getBrowserExtensionRemovedConnectors() = browserExtensionRemovedConnectorsPref

    override fun setGpgAgentApprovalWindow(duration: Duration) = gpgAgentApproval.windowPref
        .setAndCommit(duration)

    override fun getGpgAgentApprovalWindow() = gpgAgentApproval.config
        .approvalWindow()

    override fun setGpgAgentApprovalTimeout(duration: Duration) = gpgAgentApprovalTimeoutPref
        .setAndCommit(duration)

    override fun getGpgAgentApprovalTimeout() = gpgAgentApprovalTimeoutPref
        .asApprovalTimeout()

    override fun setGpgAgentApprovalCachePolicy(policy: AgentApprovalCachePolicy) =
        gpgAgentApproval.cachePolicyPref.setAndCommit(policy)

    override fun getGpgAgentApprovalCachePolicy() = gpgAgentApproval.config
        .cachePolicy()

    override fun getGpgAgentApprovalCacheConfig(): AgentApprovalCacheConfigProvider<AgentApprovalCachePolicy> =
        gpgAgentApproval.config

    override fun setEnvironmentsMcpApprovalWindow(duration: Duration) = environmentsMcpApproval.windowPref
        .setAndCommit(duration)

    override fun getEnvironmentsMcpApprovalWindow() = environmentsMcpApproval.config
        .approvalWindow()

    override fun setEnvironmentsMcpApprovalTimeout(duration: Duration) = environmentsMcpApprovalTimeoutPref
        .setAndCommit(duration)

    override fun getEnvironmentsMcpApprovalTimeout() = environmentsMcpApprovalTimeoutPref
        .asApprovalTimeout()

    override fun getEnvironmentsMcpApprovalCacheConfig(): AgentApprovalCacheConfigProvider<AgentApprovalCachePolicy> =
        environmentsMcpApproval.config

    override fun setCliApprovalWindow(duration: Duration) = cliApproval.windowPref
        .setAndCommit(duration)

    override fun getCliApprovalWindow() = cliApproval.config
        .approvalWindow()

    override fun setCliApprovalTimeout(duration: Duration) = cliApprovalTimeoutPref
        .setAndCommit(duration)

    override fun getCliApprovalTimeout() = cliApprovalTimeoutPref
        .asApprovalTimeout()

    override fun getCliApprovalCacheConfig(): AgentApprovalCacheConfigProvider<AgentApprovalCachePolicy> =
        cliApproval.config

    override fun setBrowserExtensionApprovalWindow(duration: Duration) = browserExtensionApproval.windowPref
        .setAndCommit(duration)

    override fun getBrowserExtensionApprovalWindow() = browserExtensionApproval.config
        .approvalWindow()

    override fun setBrowserExtensionApprovalTimeout(duration: Duration) = browserExtensionApprovalTimeoutPref
        .setAndCommit(duration)

    override fun getBrowserExtensionApprovalTimeout() = browserExtensionApprovalTimeoutPref
        .asApprovalTimeout()

    override fun getBrowserExtensionApprovalCacheConfig(): AgentApprovalCacheConfigProvider<AgentApprovalCachePolicy> =
        browserExtensionApproval.config

    override fun setGpgAgentDisplayKeyNames(displayKeyNames: Boolean) = gpgAgentDisplayKeyNamesPref
        .setAndCommit(displayKeyNames)

    override fun getGpgAgentDisplayKeyNames() = gpgAgentDisplayKeyNamesPref

    override fun setGpgAgentFilter(filter: GpgAgentFilter) = gpgAgentFilterPref
        .setAndCommit(filter)

    override fun getGpgAgentFilter() = gpgAgentFilterPref

    override fun setGpgKeyserverConfig(config: GpgKeyserverConfig) = gpgKeyserverConfigPref
        .setAndCommit(config)

    override fun getGpgKeyserverConfig() = gpgKeyserverConfigPref

    override fun setGpgKeyserverAutoRefresh(autoRefresh: Boolean) = gpgKeyserverAutoRefreshPref
        .setAndCommit(autoRefresh)

    override fun getGpgKeyserverAutoRefresh() = gpgKeyserverAutoRefreshPref

    override fun setGpgKeyserverRefreshInterval(duration: Duration) = gpgKeyserverRefreshIntervalPref
        .setAndCommit(duration)

    override fun getGpgKeyserverRefreshInterval() = gpgKeyserverRefreshIntervalPref
        .asDuration()
        .map { it ?: Duration.ZERO }

    override fun setAgentHistoryRetention(duration: Duration) = agentHistoryRetentionPref
        .setAndCommit(duration)

    override fun getAgentHistoryRetention() = agentHistoryRetentionPref
        .asDuration()
        .map { it ?: Duration.INFINITE }

    override fun setGeneratorHistoryRetention(duration: Duration) = generatorHistoryRetentionPref
        .setAndCommit(duration)

    override fun getGeneratorHistoryRetention() = generatorHistoryRetentionPref
        .asDuration()
        .map { it ?: Duration.INFINITE }

    override fun setAppUpdateLevel(level: AppUpdateLevel) = appUpdateLevelPref
        .setAndCommit(level)

    override fun getAppUpdateLevel() = appUpdateLevelPref
        .map { it ?: AppUpdateLevel.DEFAULT }

    override fun setAppUpdateDelay(duration: Duration) = appUpdateDelayPref
        .setAndCommit(duration)

    override fun getAppUpdateDelay() = appUpdateDelayPref
        .asDuration()
        .map { it?.coerceAtLeast(Duration.ZERO) ?: AppUpdateDelay.DEFAULT }

    override fun setAppUpdateCache(cache: AppReleaseCache?) = appUpdateCachePref
        .setAndCommit(cache)

    override fun getAppUpdateCache() = appUpdateCachePref

    override fun setAppUpdateNotifiedTag(tag: String?) = appUpdateNotifiedTagPref
        .setAndCommit(tag.orEmpty())

    override fun getAppUpdateNotifiedTag() = appUpdateNotifiedTagPref
        .map { tag ->
            tag.takeUnless { it.isEmpty() }
        }

    override fun setGpgKeyserverLastRefresh(instant: Instant?) = gpgKeyserverLastRefreshInstantPref
        .setAndCommit(instant)

    override fun getGpgKeyserverLastRefresh() = gpgKeyserverLastRefreshInstantPref

    override fun setAppVersionLog(log: List<AppVersionLog>) =
        ioEffect {
            val entity = log
                .takeIf { it.isNotEmpty() }
                // convert to an entity
                ?.let {
                    VersionLogEntity.of(it)
                }
            entity
        }.flatMap { entity ->
            versionLogPref
                .setAndCommit(entity)
        }

    override fun getAppVersionLog() = versionLogPref
        .map { entity ->
            entity?.toDomain()
                .orEmpty()
        }

    override fun setNavAnimation(navAnimation: NavAnimation?) = navAnimationPref
        .setAndCommit(navAnimation)

    override fun getNavAnimation() = navAnimationPref

    override fun setNavLabel(visible: Boolean) = navLabelPref
        .setAndCommit(visible)

    override fun getNavLabel() = navLabelPref

    override fun setNavItemsConfig(config: NavItemsConfig?) = navItemsConfigPref
        .setAndCommit(config)

    override fun getNavItemsConfig() = navItemsConfigPref

    override fun setFont(font: AppFont?) = fontPref
        .setAndCommit(font)

    override fun getFont() = fontPref

    override fun setTheme(theme: AppTheme?) = themePref
        .setAndCommit(theme)

    override fun getTheme() = themePref

    override fun setThemeUseAmoledDark(useAmoledDark: Boolean) = themeUseAmoledDarkPref
        .setAndCommit(useAmoledDark)

    override fun getThemeUseAmoledDark() = themeUseAmoledDarkPref

    override fun setThemeM3Expressive(expressive: Boolean) = themeM3Expressive
        .setAndCommit(expressive)

    override fun getThemeM3Expressive() = themeM3Expressive

    override fun setKeepScreenOn(keepScreenOn: Boolean) = keepScreenOnPref
        .setAndCommit(keepScreenOn)

    override fun getKeepScreenOn() = keepScreenOnPref

    override fun setGravatar(enabled: Boolean) = gravatarPref
        .setAndCommit(enabled)

    override fun getGravatar() = gravatarPref

    override fun setAllowTwoPanelLayoutInLandscape(allow: Boolean) =
        allowTwoPanelLayoutInLandscapePref
            .setAndCommit(allow)

    override fun getAllowTwoPanelLayoutInLandscape() = allowTwoPanelLayoutInLandscapePref

    override fun setAllowTwoPanelLayoutInPortrait(allow: Boolean) =
        allowTwoPanelLayoutInPortraitPref
            .setAndCommit(allow)

    override fun getAllowTwoPanelLayoutInPortrait() = allowTwoPanelLayoutInPortraitPref

    override fun getUseExternalBrowser() = useExternalBrowserPref

    override fun setUseExternalBrowser(useExternalBrowser: Boolean) = useExternalBrowserPref
        .setAndCommit(useExternalBrowser)

    override fun setGlobalShortcut(
        action: GlobalShortcutAction,
        config: GlobalShortcutConfig,
    ) = globalShortcutsConfigState
        .put(action, config)

    override fun getGlobalShortcuts() = globalShortcutsConfigState
        .config()

    override fun setStartInBackground(
        startInBackground: Boolean,
    ) = startInBackgroundPref
        .setAndCommit(startInBackground)

    override fun getStartInBackground() = startInBackgroundPref.installedOnly()

    override fun setCloseToTray(
        closeToTray: Boolean,
    ) = closeToTrayPref
        .setAndCommit(closeToTray)

    override fun getCloseToTray() = closeToTrayPref.installedOnly()

    override fun setMinimizeOnCopy(
        minimizeOnCopy: Boolean,
    ) = minimizeOnCopyPref
        .setAndCommit(minimizeOnCopy)

    override fun getMinimizeOnCopy() = minimizeOnCopyPref

    override fun setUiScale(
        uiScale: Float,
    ) = uiScalePref
        .setAndCommit(uiScale)

    override fun getUiScale() = uiScalePref

    override fun setColors(colors: AppColors?) = colorsPref
        .setAndCommit(colors)

    override fun getColors() = colorsPref

    override fun setLocale(locale: String?) = localePref
        .setAndCommit(locale.orEmpty())

    override fun getLocale() = localePref
        .map { locale ->
            locale.takeUnless { it.isEmpty() }
        }

    override fun setExposedDatabaseKey(key: ByteArray?) = databaseExposedPref
        .setAndCommit(key)

    override fun getExposedDatabaseKey() = databaseExposedPref

    override fun setExposedContentPublicKey(
        key: ByteArray?,
    ) = exposedContentPublicKeyPref
        .setAndCommit(key)

    override fun getExposedContentPublicKey() = exposedContentPublicKeyPref
}

private fun KeyValuePreference<Long>.asApprovalTimeout() = this
    .map { millis ->
        with(Duration) {
            millis.milliseconds
        }
    }

/**
 * The approval window and cache policy of one agent. Both are persisted and
 * published through one [AgentApprovalCacheConfigState], so a completed
 * write is visible to the next approval decision.
 */
private class AgentApprovalPreferences(
    store: KeyValueStore,
    windowKey: String,
    cachePolicyKey: String,
    defaultWindow: Duration,
) {
    private val windowRawPref = store.getLong(
        key = windowKey,
        defaultValue = defaultWindow.inWholeMilliseconds,
    )

    private val cachePolicyRawPref = store.getString(
        key = cachePolicyKey,
        defaultValue = AgentApprovalCachePolicy.Default.storageKey,
    )

    val config = AgentApprovalCacheConfigState(
        loadApprovalWindow = {
            with(Duration) {
                windowRawPref.first().milliseconds
            }
        },
        loadCachePolicy = {
            cachePolicyRawPref
                .first()
                .let(AgentApprovalCachePolicy::fromStorageKey)
        },
    )

    val windowPref = windowRawPref
        .coordinated(
            set = { value, persist ->
                config.updateApprovalWindow(
                    approvalWindow = with(Duration) { value.milliseconds },
                    persist = persist,
                )
            },
            delete = { persist ->
                config.updateApprovalWindow(
                    approvalWindow = defaultWindow,
                    persist = persist,
                )
            },
        )

    val cachePolicyPref = cachePolicyRawPref
        .coordinated(
            set = { value, persist ->
                config.updateCachePolicy(
                    cachePolicy = AgentApprovalCachePolicy.fromStorageKey(value),
                    persist = persist,
                )
            },
            delete = { persist ->
                config.updateCachePolicy(
                    cachePolicy = AgentApprovalCachePolicy.Default,
                    persist = persist,
                )
            },
        )
        .mapToObjectPreference(
            serialize = AgentApprovalCachePolicy::storageKey,
            deserialize = AgentApprovalCachePolicy::fromStorageKey,
        )
}

@Suppress("UNCHECKED_CAST")
private fun <T : Any> KeyValuePreference<T>.coordinated(
    set: (value: T, persist: IO<Unit>) -> IO<Unit>,
    delete: (persist: IO<Unit>) -> IO<Unit>,
): RealKeyValuePreference<T> {
    val delegate = this as? RealKeyValuePreference<T>
        ?: error("Preference '$key' must be backed by a real preference.")
    return object : RealKeyValuePreference<T> by delegate {
        override fun setAndCommit(value: T): IO<Unit> = set(
            value,
            delegate.setAndCommit(value),
        )

        override fun deleteAndCommit(): IO<Unit> = delete(
            delegate.deleteAndCommit(),
        )
    }
}
