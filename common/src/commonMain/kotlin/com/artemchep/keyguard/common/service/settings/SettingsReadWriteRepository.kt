package com.artemchep.keyguard.common.service.settings

import com.artemchep.keyguard.common.model.GlobalShortcutAction
import com.artemchep.keyguard.common.model.GlobalShortcutConfig
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AllowScreenshots
import com.artemchep.keyguard.common.model.AppColors
import com.artemchep.keyguard.common.model.AppFont
import com.artemchep.keyguard.common.model.AppReleaseCache
import com.artemchep.keyguard.common.model.AppTheme
import com.artemchep.keyguard.common.model.AppUpdateLevel
import com.artemchep.keyguard.common.model.AppVersionLog
import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.AutotypeSpeed
import com.artemchep.keyguard.common.model.GpgAgentFilter
import com.artemchep.keyguard.common.model.GpgKeyserverConfig
import com.artemchep.keyguard.common.model.NavAnimation
import com.artemchep.keyguard.common.model.NavItemsConfig
import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.common.model.SshAgentFilter
import com.artemchep.keyguard.common.service.agent.AgentApprovalCachePolicy
import com.artemchep.keyguard.common.service.keyvalue.backup.KeyValueBackupState
import com.artemchep.keyguard.common.service.licensekey.model.LicenseEntitlement
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * @author Artem Chepurnyi
 */
interface SettingsReadWriteRepository : SettingsReadRepository {
    fun restore(
        state: KeyValueBackupState,
    ): IO<Unit>

    //
    // Actual settings
    //

    fun setGlobalShortcut(
        action: GlobalShortcutAction,
        config: GlobalShortcutConfig,
    ): IO<Unit>

    fun setAutofillDefaultMatchDetection(
        matchDetection: String,
    ): IO<Unit>

    fun setAutofillLockedSuggestions(enabled: Boolean): IO<Unit>

    fun setAutofillInlineSuggestions(
        inlineSuggestions: Boolean,
    ): IO<Unit>

    fun setAutofillKeyboardMoveToNextField(
        moveToNextField: Boolean,
    ): IO<Unit>

    fun setAutofillKeyboardSwitchBack(
        switchBack: Boolean,
    ): IO<Unit>

    fun setAutofillManualSelection(
        manualSelection: Boolean,
    ): IO<Unit>

    fun setAutofillRespectAutofillOff(
        respectAutofillOff: Boolean,
    ): IO<Unit>

    fun setAutofillSaveRequest(
        saveRequest: Boolean,
    ): IO<Unit>

    fun setAutofillSaveUri(
        saveUri: Boolean,
    ): IO<Unit>

    fun setPasskeyRelayServer(
        server: PasskeyRelayServer?,
    ): IO<Unit>

    fun setAdvertisePasskeysSupport(
        advertisePasskeysSupport: Boolean,
    ): IO<Unit>

    fun setAdvertisePasswordsSupport(
        advertisePasswordsSupport: Boolean,
    ): IO<Unit>

    fun setAutofillCopyTotp(
        copyTotp: Boolean,
    ): IO<Unit>

    fun setVaultPersist(
        enabled: Boolean,
    ): IO<Unit>

    fun setVaultLockAfterReboot(
        enabled: Boolean,
    ): IO<Unit>

    fun setVaultTimeout(
        duration: Duration?,
    ): IO<Unit>

    fun setVaultScreenLock(
        screenLock: Boolean,
    ): IO<Unit>

    fun setBiometricTimeout(
        duration: Duration?,
    ): IO<Unit>

    fun setAutoUnlockMethod(method: AutoUnlockMethod): IO<Unit>

    fun setAutoUnlockBiometricFallback(enabled: Boolean): IO<Unit>

    fun setBiometricRequireConfirmation(
        requireConfirmation: Boolean,
    ): IO<Unit>

    fun setClipboardClearDelay(
        duration: Duration?,
    ): IO<Unit>

    fun setClipboardUpdateDuration(
        duration: Duration?,
    ): IO<Unit>

    fun setConcealFields(
        concealFields: Boolean,
    ): IO<Unit>

    fun setAllowScreenshots(
        allowScreenshots: AllowScreenshots,
    ): IO<Unit>

    fun setCheckPwnedPasswords(
        checkPwnedPasswords: Boolean,
    ): IO<Unit>

    fun setCheckPwnedServices(
        checkPwnedServices: Boolean,
    ): IO<Unit>

    fun setCheckTwoFA(
        checkTwoFA: Boolean,
    ): IO<Unit>

    fun setCheckPinPasswords(
        checkPinPasswords: Boolean,
    ): IO<Unit>

    fun setCheckPasskeys(
        checkPasskeys: Boolean,
    ): IO<Unit>

    fun setWriteAccess(
        writeAccess: Boolean,
    ): IO<Unit>

    fun setDebugPremium(
        premium: Boolean,
    ): IO<Unit>

    fun setDebugScreenDelay(
        screenDelay: Boolean,
    ): IO<Unit>

    fun setCachePremium(
        premium: Boolean,
    ): IO<Unit>

    fun setCacheLicenseExpiry(
        expiry: LicenseEntitlement.Expiry?,
    ): IO<Unit>

    fun setCacheNavItemsConfig(
        config: NavItemsConfig?,
    ): IO<Unit>

    fun setAppIcons(
        appIcons: Boolean,
    ): IO<Unit>

    fun setWebsiteIcons(
        websiteIcons: Boolean,
    ): IO<Unit>

    fun setMarkdown(
        markdown: Boolean,
    ): IO<Unit>

    fun setAutotypeSpeed(
        speed: AutotypeSpeed,
    ): IO<Unit>

    fun setWebDavTransactions(
        webDavTransactions: Boolean,
    ): IO<Unit>

    fun setAttachmentsOfflineAll(
        attachmentsOfflineAll: Boolean,
    ): IO<Unit>

    fun setAttachmentsOfflineMaxSize(
        maxSize: Long,
    ): IO<Unit>

    fun setAttachmentsOfflineNetwork(
        network: AttachmentsOfflineNetwork,
    ): IO<Unit>

    fun setSshAgent(
        sshAgent: Boolean,
    ): IO<Unit>

    fun setSshAgentApprovalWindow(
        duration: Duration,
    ): IO<Unit>

    fun setSshAgentApprovalTimeout(
        duration: Duration,
    ): IO<Unit>

    fun setSshAgentApprovalCachePolicy(
        policy: AgentApprovalCachePolicy,
    ): IO<Unit>

    fun setSshAgentDisplayKeyNames(
        displayKeyNames: Boolean,
    ): IO<Unit>

    fun setSshAgentBookmarksConfig(
        enabled: Boolean,
    ): IO<Unit>

    fun setSshAgentFilter(
        filter: SshAgentFilter,
    ): IO<Unit>

    fun setGpgAgent(
        gpgAgent: Boolean,
    ): IO<Unit>

    fun setBrowserExtensionEnabled(
        enabled: Boolean,
    ): IO<Unit>

    fun setBrowserExtensionWebSocket(
        enabled: Boolean,
    ): IO<Unit>

    fun setBrowserExtensionRemovedConnectors(
        ids: Set<String>,
    ): IO<Unit>

    fun setGpgAgentApprovalWindow(
        duration: Duration,
    ): IO<Unit>

    fun setGpgAgentApprovalTimeout(
        duration: Duration,
    ): IO<Unit>

    fun setGpgAgentApprovalCachePolicy(
        policy: AgentApprovalCachePolicy,
    ): IO<Unit>

    fun setEnvironmentsMcpApprovalWindow(
        duration: Duration,
    ): IO<Unit>

    fun setEnvironmentsMcpApprovalTimeout(
        duration: Duration,
    ): IO<Unit>

    fun setCliApprovalWindow(
        duration: Duration,
    ): IO<Unit>

    fun setCliApprovalTimeout(
        duration: Duration,
    ): IO<Unit>

    fun setBrowserExtensionApprovalWindow(
        duration: Duration,
    ): IO<Unit>

    fun setBrowserExtensionApprovalTimeout(
        duration: Duration,
    ): IO<Unit>

    fun setGpgAgentDisplayKeyNames(
        displayKeyNames: Boolean,
    ): IO<Unit>

    fun setGpgAgentFilter(
        filter: GpgAgentFilter,
    ): IO<Unit>

    fun setGpgKeyserverConfig(
        config: GpgKeyserverConfig,
    ): IO<Unit>

    fun setGpgKeyserverAutoRefresh(
        autoRefresh: Boolean,
    ): IO<Unit>

    fun setGpgKeyserverRefreshInterval(
        duration: Duration,
    ): IO<Unit>

    fun setAgentHistoryRetention(
        duration: Duration,
    ): IO<Unit>

    fun setGeneratorHistoryRetention(
        duration: Duration,
    ): IO<Unit>

    fun setAppUpdateLevel(
        level: AppUpdateLevel,
    ): IO<Unit>

    fun setAppUpdateDelay(
        duration: Duration,
    ): IO<Unit>

    fun setAppUpdateCache(
        cache: AppReleaseCache?,
    ): IO<Unit>

    fun setAppUpdateNotifiedTag(
        tag: String?,
    ): IO<Unit>

    fun setGpgKeyserverLastRefresh(
        instant: Instant?,
    ): IO<Unit>

    fun setAppVersionLog(
        log: List<AppVersionLog>,
    ): IO<Unit>

    fun setOnboardingLastVisitInstant(
        instant: Instant,
    ): IO<Unit>

    fun setNavAnimation(
        navAnimation: NavAnimation?,
    ): IO<Unit>

    fun setNavLabel(
        visible: Boolean,
    ): IO<Unit>

    fun setNavItemsConfig(
        config: NavItemsConfig?,
    ): IO<Unit>

    fun setFont(
        font: AppFont?,
    ): IO<Unit>

    fun setTheme(
        theme: AppTheme?,
    ): IO<Unit>

    fun setThemeUseAmoledDark(
        useAmoledDark: Boolean,
    ): IO<Unit>

    fun setThemeM3Expressive(
        expressive: Boolean,
    ): IO<Unit>

    fun setKeepScreenOn(
        keepScreenOn: Boolean,
    ): IO<Unit>

    fun setGravatar(
        enabled: Boolean,
    ): IO<Unit>

    fun setAllowTwoPanelLayoutInPortrait(
        allow: Boolean,
    ): IO<Unit>

    fun setAllowTwoPanelLayoutInLandscape(
        allow: Boolean,
    ): IO<Unit>

    fun setUseExternalBrowser(
        useExternalBrowser: Boolean,
    ): IO<Unit>

    fun setStartInBackground(
        startInBackground: Boolean,
    ): IO<Unit>

    fun setCloseToTray(
        closeToTray: Boolean,
    ): IO<Unit>

    fun setMinimizeOnCopy(
        minimizeOnCopy: Boolean,
    ): IO<Unit>

    fun setUiScale(
        uiScale: Float,
    ): IO<Unit>

    fun setColors(
        colors: AppColors?,
    ): IO<Unit>

    fun setLocale(
        locale: String?,
    ): IO<Unit>

    fun setExposedDatabaseKey(
        key: ByteArray?,
    ): IO<Unit>

    fun setExposedContentPublicKey(
        key: ByteArray?,
    ): IO<Unit>
}
