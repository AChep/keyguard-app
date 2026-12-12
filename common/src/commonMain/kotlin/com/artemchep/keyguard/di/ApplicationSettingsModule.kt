package com.artemchep.keyguard.di

import com.artemchep.keyguard.common.service.Files
import com.artemchep.keyguard.common.service.exposedaccount.ExposedAccountRepository
import com.artemchep.keyguard.common.service.exposedaccount.impl.ExposedAccountRepositoryImpl
import com.artemchep.keyguard.common.service.id.IdRepository
import com.artemchep.keyguard.common.service.id.impl.IdRepositoryImpl
import com.artemchep.keyguard.common.service.justgetmydata.JustGetMyDataService
import com.artemchep.keyguard.common.service.justgetmydata.impl.JustGetMyDataServiceImpl
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStoreFactory
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.logging.LogSinkRegistry
import com.artemchep.keyguard.common.service.logging.PlatformLogSinkRegistry
import com.artemchep.keyguard.common.service.logging.inmemory.InMemoryLogRepository
import com.artemchep.keyguard.common.service.logging.inmemory.InMemoryLogRepositoryImpl
import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.state.StateRepository
import com.artemchep.keyguard.common.service.state.impl.StateRepositoryImpl
import com.artemchep.keyguard.common.service.urlblock.impl.UrlBlockRepositoryExposed
import com.artemchep.keyguard.common.service.vault.KeyReadRepository
import com.artemchep.keyguard.common.service.vault.KeyReadWriteRepository
import com.artemchep.keyguard.common.service.vault.impl.KeyRepositoryImpl
import com.artemchep.keyguard.common.usecase.GetAllowScreenshots
import com.artemchep.keyguard.common.usecase.GetAllowScreenshotsVariants
import com.artemchep.keyguard.common.usecase.GetAllowTwoPanelLayoutInLandscape
import com.artemchep.keyguard.common.usecase.GetAllowTwoPanelLayoutInPortrait
import com.artemchep.keyguard.common.usecase.GetAppBuildType
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetAppVersion
import com.artemchep.keyguard.common.usecase.GetAppVersionCode
import com.artemchep.keyguard.common.usecase.GetAppVersionName
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineMaxSizeVariants
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineNetwork
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflinePolicy
import com.artemchep.keyguard.common.usecase.GetAutofillBlockedUrisExposed
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionApprovalTimeout
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionApprovalWindow
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionEnabled
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionRemovedConnectors
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionWebSocket
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetAutofillInlineSuggestions
import com.artemchep.keyguard.common.usecase.GetAutofillKeyboardMoveToNextField
import com.artemchep.keyguard.common.usecase.GetAutofillKeyboardSwitchBack
import com.artemchep.keyguard.common.usecase.GetAutofillManualSelection
import com.artemchep.keyguard.common.usecase.GetAutofillPasskeysEnabled
import com.artemchep.keyguard.common.usecase.GetAutofillRespectAutofillOff
import com.artemchep.keyguard.common.usecase.GetAutofillSaveRequest
import com.artemchep.keyguard.common.usecase.GetAutofillSaveUri
import com.artemchep.keyguard.common.usecase.GetAutotypeSpeed
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCheckPasskeys
import com.artemchep.keyguard.common.usecase.GetCheckPinPasswords
import com.artemchep.keyguard.common.usecase.GetCheckPwnedServices
import com.artemchep.keyguard.common.usecase.GetCheckTwoFA
import com.artemchep.keyguard.common.usecase.GetCliApprovalTimeout
import com.artemchep.keyguard.common.usecase.GetCliApprovalWindow
import com.artemchep.keyguard.common.usecase.GetAgentHistoryRetention
import com.artemchep.keyguard.common.usecase.GetGeneratorHistoryRetention
import com.artemchep.keyguard.common.usecase.GetHistoryRetentionVariants
import com.artemchep.keyguard.common.usecase.GetAppUpdate
import com.artemchep.keyguard.common.usecase.GetAppUpdateDelay
import com.artemchep.keyguard.common.usecase.GetAppUpdateDelayVariants
import com.artemchep.keyguard.common.usecase.GetAppUpdateLevel
import com.artemchep.keyguard.common.usecase.GetClipboardAutoClear
import com.artemchep.keyguard.common.usecase.GetClipboardAutoClearVariants
import com.artemchep.keyguard.common.usecase.GetClipboardAutoRefresh
import com.artemchep.keyguard.common.usecase.GetClipboardAutoRefreshVariants
import com.artemchep.keyguard.common.usecase.GetCloseToTray
import com.artemchep.keyguard.common.usecase.GetStartInBackground
import com.artemchep.keyguard.common.usecase.GetGlobalShortcuts
import com.artemchep.keyguard.common.usecase.GetColors
import com.artemchep.keyguard.common.usecase.GetColorsVariants
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetDebugScreenDelay
import com.artemchep.keyguard.common.usecase.GetFont
import com.artemchep.keyguard.common.usecase.GetFontVariants
import com.artemchep.keyguard.common.usecase.GetGpgAgent
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.GetAgentApprovalTimeoutVariants
import com.artemchep.keyguard.common.usecase.GetEnvironmentsApprovalWindowVariants
import com.artemchep.keyguard.common.usecase.GetEnvironmentsMcpApprovalTimeout
import com.artemchep.keyguard.common.usecase.GetEnvironmentsMcpApprovalWindow
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalTimeout
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.GetGpgAgentApprovalWindowVariants
import com.artemchep.keyguard.common.usecase.GetGpgAgentDisplayKeyNames
import com.artemchep.keyguard.common.usecase.GetGpgAgentFilter
import com.artemchep.keyguard.common.usecase.GetGpgAgentStatus
import com.artemchep.keyguard.common.usecase.GetGravatar
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetInMemoryLogs
import com.artemchep.keyguard.common.usecase.GetInMemoryLogsEnabled
import com.artemchep.keyguard.common.usecase.GetJustDeleteMeByUrl
import com.artemchep.keyguard.common.usecase.GetJustGetMyDataByUrl
import com.artemchep.keyguard.common.usecase.GetKeepScreenOn
import com.artemchep.keyguard.common.usecase.GetLocaleVariants
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetMinimizeOnCopy
import com.artemchep.keyguard.common.usecase.GetNavAnimation
import com.artemchep.keyguard.common.usecase.GetNavAnimationVariants
import com.artemchep.keyguard.common.usecase.GetNavLabel
import com.artemchep.keyguard.common.usecase.GetOnboardingLastVisitInstant
import com.artemchep.keyguard.common.usecase.GetPasskeyRelayServer
import com.artemchep.keyguard.common.usecase.GetPasskeys
import com.artemchep.keyguard.common.usecase.GetPassphrase
import com.artemchep.keyguard.common.usecase.GetPersistedNavItemsConfig
import com.artemchep.keyguard.common.usecase.GetPinCode
import com.artemchep.keyguard.common.usecase.GetProducts
import com.artemchep.keyguard.common.usecase.GetScreenState
import com.artemchep.keyguard.common.usecase.GetSshAgent
import com.artemchep.keyguard.common.usecase.GetSshAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.GetSshAgentApprovalTimeout
import com.artemchep.keyguard.common.usecase.GetSshAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.GetSshAgentApprovalWindowVariants
import com.artemchep.keyguard.common.usecase.GetSshAgentBookmarksConfig
import com.artemchep.keyguard.common.usecase.GetSshAgentDisplayKeyNames
import com.artemchep.keyguard.common.usecase.GetSshAgentFilter
import com.artemchep.keyguard.common.usecase.GetSshAgentStatus
import com.artemchep.keyguard.common.usecase.GetSubscriptions
import com.artemchep.keyguard.common.usecase.GetTheme
import com.artemchep.keyguard.common.usecase.GetThemeExpressive
import com.artemchep.keyguard.common.usecase.GetThemeUseAmoledDark
import com.artemchep.keyguard.common.usecase.GetThemeVariants
import com.artemchep.keyguard.common.usecase.GetTwoFa
import com.artemchep.keyguard.common.usecase.GetUiScale
import com.artemchep.keyguard.common.usecase.GetUseExternalBrowser
import com.artemchep.keyguard.common.usecase.GetVersionLog
import com.artemchep.keyguard.common.usecase.GetWebDavTransactions
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.GetWriteAccess
import com.artemchep.keyguard.common.usecase.PutAllowScreenshots
import com.artemchep.keyguard.common.usecase.PutAllowTwoPanelLayoutInLandscape
import com.artemchep.keyguard.common.usecase.PutAllowTwoPanelLayoutInPortrait
import com.artemchep.keyguard.common.usecase.PutAppIcons
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineNetwork
import com.artemchep.keyguard.common.usecase.PutAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.PutAutofillInlineSuggestions
import com.artemchep.keyguard.common.usecase.PutAutofillKeyboardMoveToNextField
import com.artemchep.keyguard.common.usecase.PutAutofillKeyboardSwitchBack
import com.artemchep.keyguard.common.usecase.PutAutofillManualSelection
import com.artemchep.keyguard.common.usecase.PutAutofillPasskeysEnabled
import com.artemchep.keyguard.common.usecase.PutAutofillRespectAutofillOff
import com.artemchep.keyguard.common.usecase.PutAutofillSaveRequest
import com.artemchep.keyguard.common.usecase.PutAutofillSaveUri
import com.artemchep.keyguard.common.usecase.PutAutotypeSpeed
import com.artemchep.keyguard.common.usecase.PutCheckPasskeys
import com.artemchep.keyguard.common.usecase.PutCheckPinPasswords
import com.artemchep.keyguard.common.usecase.PutCheckPwnedServices
import com.artemchep.keyguard.common.usecase.PutCheckTwoFA
import com.artemchep.keyguard.common.usecase.PutCliApprovalTimeout
import com.artemchep.keyguard.common.usecase.PutCliApprovalWindow
import com.artemchep.keyguard.common.usecase.PutAgentHistoryRetention
import com.artemchep.keyguard.common.usecase.PutGeneratorHistoryRetention
import com.artemchep.keyguard.common.usecase.PutAppUpdateDelay
import com.artemchep.keyguard.common.usecase.PutAppUpdateLevel
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionApprovalTimeout
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionApprovalWindow
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionEnabled
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionRemovedConnectors
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionWebSocket
import com.artemchep.keyguard.common.usecase.PutClipboardAutoClear
import com.artemchep.keyguard.common.usecase.PutClipboardAutoRefresh
import com.artemchep.keyguard.common.usecase.PutCloseToTray
import com.artemchep.keyguard.common.usecase.PutStartInBackground
import com.artemchep.keyguard.common.usecase.PutColors
import com.artemchep.keyguard.common.usecase.PutConcealFields
import com.artemchep.keyguard.common.usecase.PutDebugScreenDelay
import com.artemchep.keyguard.common.usecase.PutFont
import com.artemchep.keyguard.common.usecase.PutGpgAgent
import com.artemchep.keyguard.common.usecase.PutGpgAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.PutEnvironmentsMcpApprovalTimeout
import com.artemchep.keyguard.common.usecase.PutEnvironmentsMcpApprovalWindow
import com.artemchep.keyguard.common.usecase.PutGpgAgentApprovalTimeout
import com.artemchep.keyguard.common.usecase.PutGpgAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.PutGpgAgentDisplayKeyNames
import com.artemchep.keyguard.common.usecase.PutGpgAgentFilter
import com.artemchep.keyguard.common.usecase.PutGravatar
import com.artemchep.keyguard.common.usecase.PutInMemoryLogsEnabled
import com.artemchep.keyguard.common.usecase.PutKeepScreenOn
import com.artemchep.keyguard.common.usecase.PutMarkdown
import com.artemchep.keyguard.common.usecase.PutMinimizeOnCopy
import com.artemchep.keyguard.common.usecase.PutNavAnimation
import com.artemchep.keyguard.common.usecase.PutNavItemsConfig
import com.artemchep.keyguard.common.usecase.PutNavLabel
import com.artemchep.keyguard.common.usecase.PutPasskeyRelayServer
import com.artemchep.keyguard.common.usecase.PutOnboardingLastVisitInstant
import com.artemchep.keyguard.common.usecase.PutScreenState
import com.artemchep.keyguard.common.usecase.PutSshAgent
import com.artemchep.keyguard.common.usecase.PutSshAgentApprovalCachePolicy
import com.artemchep.keyguard.common.usecase.PutSshAgentApprovalTimeout
import com.artemchep.keyguard.common.usecase.PutSshAgentApprovalWindow
import com.artemchep.keyguard.common.usecase.PutSshAgentBookmarksConfig
import com.artemchep.keyguard.common.usecase.PutSshAgentDisplayKeyNames
import com.artemchep.keyguard.common.usecase.PutSshAgentFilter
import com.artemchep.keyguard.common.usecase.PutTheme
import com.artemchep.keyguard.common.usecase.PutThemeExpressive
import com.artemchep.keyguard.common.usecase.PutThemeUseAmoledDark
import com.artemchep.keyguard.common.usecase.PutUiScale
import com.artemchep.keyguard.common.usecase.PutUseExternalBrowser
import com.artemchep.keyguard.common.usecase.PutWebDavTransactions
import com.artemchep.keyguard.common.usecase.PutWebsiteIcons
import com.artemchep.keyguard.common.usecase.PutWriteAccess
import com.artemchep.keyguard.common.usecase.impl.GetAllowScreenshotsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAllowScreenshotsVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAllowTwoPanelLayoutInLandscapeImpl
import com.artemchep.keyguard.common.usecase.impl.GetAllowTwoPanelLayoutInPortraitImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppBuildTypeImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppIconsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppVersionCodeImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppVersionImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppVersionNameImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineAllImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineMaxSizeImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineMaxSizeVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineNetworkImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflinePolicyImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillBlockedUrisExposedImpl
import com.artemchep.keyguard.common.usecase.impl.GetBrowserExtensionApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.GetBrowserExtensionApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.GetBrowserExtensionEnabledImpl
import com.artemchep.keyguard.common.usecase.impl.GetBrowserExtensionWebSocketImpl
import com.artemchep.keyguard.common.usecase.impl.GetBrowserExtensionRemovedConnectorsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillDefaultMatchDetectionImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillInlineSuggestionsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillKeyboardMoveToNextFieldImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillKeyboardSwitchBackImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillManualSelectionImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillPasskeysEnabledImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillRespectAutofillOffImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillSaveRequestImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutofillSaveUriImpl
import com.artemchep.keyguard.common.usecase.impl.GetAutotypeSpeedImpl
import com.artemchep.keyguard.common.usecase.impl.GetCanWriteImpl
import com.artemchep.keyguard.common.usecase.impl.GetCheckPasskeysImpl
import com.artemchep.keyguard.common.usecase.impl.GetCheckPinPasswordsImpl
import com.artemchep.keyguard.common.usecase.impl.GetCheckPwnedServicesImpl
import com.artemchep.keyguard.common.usecase.impl.GetCheckTwoFAImpl
import com.artemchep.keyguard.common.usecase.impl.GetCliApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.GetCliApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.GetAgentHistoryRetentionImpl
import com.artemchep.keyguard.common.usecase.impl.GetGeneratorHistoryRetentionImpl
import com.artemchep.keyguard.common.usecase.impl.GetHistoryRetentionVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppUpdateDelayImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppUpdateDelayVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppUpdateImpl
import com.artemchep.keyguard.common.usecase.impl.GetAppUpdateLevelImpl
import com.artemchep.keyguard.common.usecase.impl.GetClipboardAutoClearImpl
import com.artemchep.keyguard.common.usecase.impl.GetClipboardAutoClearVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetClipboardAutoRefreshImpl
import com.artemchep.keyguard.common.usecase.impl.GetClipboardAutoRefreshVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetCloseToTrayImpl
import com.artemchep.keyguard.common.usecase.impl.GetStartInBackgroundImpl
import com.artemchep.keyguard.common.usecase.impl.GetGlobalShortcutsImpl
import com.artemchep.keyguard.common.usecase.impl.GetColorsImpl
import com.artemchep.keyguard.common.usecase.impl.GetColorsVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetConcealFieldsImpl
import com.artemchep.keyguard.common.usecase.impl.GetDebugScreenDelayImpl
import com.artemchep.keyguard.common.usecase.impl.GetFontImpl
import com.artemchep.keyguard.common.usecase.impl.GetFontVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentApprovalCachePolicyImpl
import com.artemchep.keyguard.common.usecase.impl.GetAgentApprovalTimeoutVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetEnvironmentsApprovalWindowVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetEnvironmentsMcpApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.GetEnvironmentsMcpApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentApprovalWindowVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentDisplayKeyNamesImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentFilterImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentImpl
import com.artemchep.keyguard.common.usecase.impl.GetGpgAgentStatusImpl
import com.artemchep.keyguard.common.usecase.impl.GetGravatarImpl
import com.artemchep.keyguard.common.usecase.impl.GetGravatarUrlImpl
import com.artemchep.keyguard.common.usecase.impl.GetInMemoryLogsEnabledImpl
import com.artemchep.keyguard.common.usecase.impl.GetInMemoryLogsImpl
import com.artemchep.keyguard.common.usecase.impl.GetJustDeleteMeByUrlImpl
import com.artemchep.keyguard.common.usecase.impl.GetJustGetMyDataByUrlImpl
import com.artemchep.keyguard.common.usecase.impl.GetKeepScreenOnImpl
import com.artemchep.keyguard.common.usecase.impl.GetLocaleVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetMarkdownImpl
import com.artemchep.keyguard.common.usecase.impl.GetMinimizeOnCopyImpl
import com.artemchep.keyguard.common.usecase.impl.GetNavAnimationImpl
import com.artemchep.keyguard.common.usecase.impl.GetNavAnimationVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetNavLabelImpl
import com.artemchep.keyguard.common.usecase.impl.GetOnboardingLastVisitInstantImpl
import com.artemchep.keyguard.common.usecase.impl.GetPasskeyRelayServerImpl
import com.artemchep.keyguard.common.usecase.impl.GetPasskeysImpl
import com.artemchep.keyguard.common.usecase.impl.GetPersistedNavItemsConfigImpl
import com.artemchep.keyguard.common.usecase.impl.GetPinCodeImpl
import com.artemchep.keyguard.common.usecase.impl.GetProductsImpl
import com.artemchep.keyguard.common.usecase.impl.GetScreenStateImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentApprovalCachePolicyImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentApprovalWindowVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentBookmarksConfigImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentDisplayKeyNamesImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentFilterImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentImpl
import com.artemchep.keyguard.common.usecase.impl.GetSshAgentStatusImpl
import com.artemchep.keyguard.common.usecase.impl.GetSubscriptionsImpl
import com.artemchep.keyguard.common.usecase.impl.GetThemeExpressiveImpl
import com.artemchep.keyguard.common.usecase.impl.GetThemeImpl
import com.artemchep.keyguard.common.usecase.impl.GetThemeUseAmoledDarkImpl
import com.artemchep.keyguard.common.usecase.impl.GetThemeVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.GetTwoFaImpl
import com.artemchep.keyguard.common.usecase.impl.GetUiScaleImpl
import com.artemchep.keyguard.common.usecase.impl.GetUseExternalBrowserImpl
import com.artemchep.keyguard.common.usecase.impl.GetVersionLogImpl
import com.artemchep.keyguard.common.usecase.impl.GetWebDavTransactionsImpl
import com.artemchep.keyguard.common.usecase.impl.GetWebsiteIconsImpl
import com.artemchep.keyguard.common.usecase.impl.GetWriteAccessImpl
import com.artemchep.keyguard.common.usecase.impl.PasswordGeneratorDiceware
import com.artemchep.keyguard.common.usecase.impl.PutAllowScreenshotsImpl
import com.artemchep.keyguard.common.usecase.impl.PutAllowTwoPanelLayoutInLandscapeImpl
import com.artemchep.keyguard.common.usecase.impl.PutAllowTwoPanelLayoutInPortraitImpl
import com.artemchep.keyguard.common.usecase.impl.PutAppIconsImpl
import com.artemchep.keyguard.common.usecase.impl.PutAttachmentsOfflineAllImpl
import com.artemchep.keyguard.common.usecase.impl.PutAttachmentsOfflineMaxSizeImpl
import com.artemchep.keyguard.common.usecase.impl.PutAttachmentsOfflineNetworkImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillDefaultMatchDetectionImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillInlineSuggestionsImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillKeyboardMoveToNextFieldImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillKeyboardSwitchBackImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillManualSelectionImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillPasskeysEnabledImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillRespectAutofillOffImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillSaveRequestImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutofillSaveUriImpl
import com.artemchep.keyguard.common.usecase.impl.PutAutotypeSpeedImpl
import com.artemchep.keyguard.common.usecase.impl.PutCheckPasskeysImpl
import com.artemchep.keyguard.common.usecase.impl.PutCheckPinPasswordsImpl
import com.artemchep.keyguard.common.usecase.impl.PutCheckPwnedServicesImpl
import com.artemchep.keyguard.common.usecase.impl.PutCheckTwoFAImpl
import com.artemchep.keyguard.common.usecase.impl.PutCliApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.PutCliApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.PutAgentHistoryRetentionImpl
import com.artemchep.keyguard.common.usecase.impl.PutGeneratorHistoryRetentionImpl
import com.artemchep.keyguard.common.usecase.impl.PutAppUpdateDelayImpl
import com.artemchep.keyguard.common.usecase.impl.PutAppUpdateLevelImpl
import com.artemchep.keyguard.common.usecase.impl.PutBrowserExtensionApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.PutBrowserExtensionApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.PutBrowserExtensionEnabledImpl
import com.artemchep.keyguard.common.usecase.impl.PutBrowserExtensionWebSocketImpl
import com.artemchep.keyguard.common.usecase.impl.PutBrowserExtensionRemovedConnectorsImpl
import com.artemchep.keyguard.common.usecase.impl.PutClipboardAutoClearImpl
import com.artemchep.keyguard.common.usecase.impl.PutClipboardAutoRefreshImpl
import com.artemchep.keyguard.common.usecase.impl.PutCloseToTrayImpl
import com.artemchep.keyguard.common.usecase.impl.PutStartInBackgroundImpl
import com.artemchep.keyguard.common.usecase.impl.PutColorsImpl
import com.artemchep.keyguard.common.usecase.impl.PutConcealFieldsImpl
import com.artemchep.keyguard.common.usecase.impl.PutDebugScreenDelayImpl
import com.artemchep.keyguard.common.usecase.impl.PutFontImpl
import com.artemchep.keyguard.common.usecase.impl.PutGpgAgentApprovalCachePolicyImpl
import com.artemchep.keyguard.common.usecase.impl.PutEnvironmentsMcpApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.PutEnvironmentsMcpApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.PutGpgAgentApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.PutGpgAgentApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.PutGpgAgentDisplayKeyNamesImpl
import com.artemchep.keyguard.common.usecase.impl.PutGpgAgentFilterImpl
import com.artemchep.keyguard.common.usecase.impl.PutGpgAgentImpl
import com.artemchep.keyguard.common.usecase.impl.PutGravatarImpl
import com.artemchep.keyguard.common.usecase.impl.PutInMemoryLogsEnabledImpl
import com.artemchep.keyguard.common.usecase.impl.PutKeepScreenOnImpl
import com.artemchep.keyguard.common.usecase.impl.PutMarkdownImpl
import com.artemchep.keyguard.common.usecase.impl.PutMinimizeOnCopyImpl
import com.artemchep.keyguard.common.usecase.impl.PutNavAnimationImpl
import com.artemchep.keyguard.common.usecase.impl.PutNavItemsConfigImpl
import com.artemchep.keyguard.common.usecase.impl.PutNavLabelImpl
import com.artemchep.keyguard.common.usecase.impl.PutPasskeyRelayServerImpl
import com.artemchep.keyguard.common.usecase.impl.PutOnboardingLastVisitInstantImpl
import com.artemchep.keyguard.common.usecase.impl.PutScreenStateImpl
import com.artemchep.keyguard.common.usecase.impl.PutSshAgentApprovalCachePolicyImpl
import com.artemchep.keyguard.common.usecase.impl.PutSshAgentApprovalTimeoutImpl
import com.artemchep.keyguard.common.usecase.impl.PutSshAgentApprovalWindowImpl
import com.artemchep.keyguard.common.usecase.impl.PutSshAgentBookmarksConfigImpl
import com.artemchep.keyguard.common.usecase.impl.PutSshAgentDisplayKeyNamesImpl
import com.artemchep.keyguard.common.usecase.impl.PutSshAgentFilterImpl
import com.artemchep.keyguard.common.usecase.impl.PutSshAgentImpl
import com.artemchep.keyguard.common.usecase.impl.PutThemeExpressiveImpl
import com.artemchep.keyguard.common.usecase.impl.PutThemeImpl
import com.artemchep.keyguard.common.usecase.impl.PutThemeUseAmoledDarkImpl
import com.artemchep.keyguard.common.usecase.impl.PutUiScaleImpl
import com.artemchep.keyguard.common.usecase.impl.PutUserExternalBrowserImpl
import com.artemchep.keyguard.common.usecase.impl.PutWebDavTransactionsImpl
import com.artemchep.keyguard.common.usecase.impl.PutWebsiteIconsImpl
import com.artemchep.keyguard.common.usecase.impl.PutWriteAccessImpl
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.plugin.module.dsl.factory
import org.koin.plugin.module.dsl.single

internal class ApplicationSettingsModule {
    val module = module {
        single<GetTwoFaImpl>() bind GetTwoFa::class

        single<GetPasskeysImpl>() bind GetPasskeys::class
        single<GetPasskeyRelayServerImpl>() bind GetPasskeyRelayServer::class

        single<GetPinCodeImpl>() bind GetPinCode::class

        single<GetScreenStateImpl>() bind GetScreenState::class

        single<GetConcealFieldsImpl>() bind GetConcealFields::class

        single<GetKeepScreenOnImpl>() bind GetKeepScreenOn::class

        single<GetAutofillBlockedUrisExposedImpl>() bind GetAutofillBlockedUrisExposed::class

        single<GetAutofillDefaultMatchDetectionImpl>() bind GetAutofillDefaultMatchDetection::class

        single<GetAutofillInlineSuggestionsImpl>() bind GetAutofillInlineSuggestions::class

        single<GetAutofillKeyboardMoveToNextFieldImpl>() bind GetAutofillKeyboardMoveToNextField::class

        single<GetAutofillKeyboardSwitchBackImpl>() bind GetAutofillKeyboardSwitchBack::class

        single<GetAutofillManualSelectionImpl>() bind GetAutofillManualSelection::class

        single<GetAutofillRespectAutofillOffImpl>() bind GetAutofillRespectAutofillOff::class

        single<GetAutofillPasskeysEnabledImpl>() bind GetAutofillPasskeysEnabled::class

        single<GetAutofillSaveRequestImpl>() bind GetAutofillSaveRequest::class

        single<GetAutofillSaveUriImpl>() bind GetAutofillSaveUri::class

        single<GetCheckPwnedServicesImpl>() bind GetCheckPwnedServices::class

        single<GetCheckTwoFAImpl>() bind GetCheckTwoFA::class

        single<GetCheckPinPasswordsImpl>() bind GetCheckPinPasswords::class

        single<GetCheckPasskeysImpl>() bind GetCheckPasskeys::class

        single<PutCheckPwnedServicesImpl>() bind PutCheckPwnedServices::class

        single<PutCheckTwoFAImpl>() bind PutCheckTwoFA::class

        single<PutCheckPinPasswordsImpl>() bind PutCheckPinPasswords::class

        single<PutCheckPasskeysImpl>() bind PutCheckPasskeys::class

        single<PutKeepScreenOnImpl>() bind PutKeepScreenOn::class

        single<PutNavAnimationImpl>() bind PutNavAnimation::class

        single<PutNavLabelImpl>() bind PutNavLabel::class
        single<PutPasskeyRelayServerImpl>() bind PutPasskeyRelayServer::class

        single<PutNavItemsConfigImpl>() bind PutNavItemsConfig::class

        single<PutThemeImpl>() bind PutTheme::class

        single<PutThemeUseAmoledDarkImpl>() bind PutThemeUseAmoledDark::class

        single<PutThemeExpressiveImpl>() bind PutThemeExpressive::class

        single<PutColorsImpl>() bind PutColors::class

        single<PutScreenStateImpl>() bind PutScreenState::class

        single<PutSshAgentImpl>() bind PutSshAgent::class

        single<PutSshAgentApprovalWindowImpl>() bind PutSshAgentApprovalWindow::class

        single<PutSshAgentApprovalTimeoutImpl>() bind PutSshAgentApprovalTimeout::class

        single<PutSshAgentApprovalCachePolicyImpl>() bind PutSshAgentApprovalCachePolicy::class

        single<PutSshAgentDisplayKeyNamesImpl>() bind PutSshAgentDisplayKeyNames::class

        single<PutSshAgentBookmarksConfigImpl>() bind PutSshAgentBookmarksConfig::class

        single<PutSshAgentFilterImpl>() bind PutSshAgentFilter::class

        single<GetSshAgentImpl>() bind GetSshAgent::class

        single<GetSshAgentApprovalWindowImpl>() bind GetSshAgentApprovalWindow::class

        single<GetSshAgentApprovalTimeoutImpl>() bind GetSshAgentApprovalTimeout::class

        single<GetSshAgentApprovalCachePolicyImpl>() bind GetSshAgentApprovalCachePolicy::class

        single<GetSshAgentApprovalWindowVariantsImpl>() bind GetSshAgentApprovalWindowVariants::class

        single<GetSshAgentDisplayKeyNamesImpl>() bind GetSshAgentDisplayKeyNames::class

        single<GetSshAgentBookmarksConfigImpl>() bind GetSshAgentBookmarksConfig::class

        single<GetSshAgentFilterImpl>() bind GetSshAgentFilter::class

        single<GetSshAgentStatusImpl>() bind GetSshAgentStatus::class

        single<PutGpgAgentImpl>() bind PutGpgAgent::class

        single<PutBrowserExtensionEnabledImpl>() bind PutBrowserExtensionEnabled::class

        single<PutBrowserExtensionWebSocketImpl>() bind PutBrowserExtensionWebSocket::class

        single<PutBrowserExtensionRemovedConnectorsImpl>() bind PutBrowserExtensionRemovedConnectors::class

        single<PutGpgAgentApprovalWindowImpl>() bind PutGpgAgentApprovalWindow::class

        single<PutGpgAgentApprovalTimeoutImpl>() bind PutGpgAgentApprovalTimeout::class

        single<PutGpgAgentApprovalCachePolicyImpl>() bind PutGpgAgentApprovalCachePolicy::class

        single<PutGpgAgentDisplayKeyNamesImpl>() bind PutGpgAgentDisplayKeyNames::class

        single<PutGpgAgentFilterImpl>() bind PutGpgAgentFilter::class

        single<GetGpgAgentImpl>() bind GetGpgAgent::class

        single<GetBrowserExtensionEnabledImpl>() bind GetBrowserExtensionEnabled::class

        single<GetBrowserExtensionWebSocketImpl>() bind GetBrowserExtensionWebSocket::class

        single<GetBrowserExtensionRemovedConnectorsImpl>() bind GetBrowserExtensionRemovedConnectors::class

        single<GetGpgAgentApprovalWindowImpl>() bind GetGpgAgentApprovalWindow::class

        single<GetGpgAgentApprovalTimeoutImpl>() bind GetGpgAgentApprovalTimeout::class

        single<GetGpgAgentApprovalCachePolicyImpl>() bind GetGpgAgentApprovalCachePolicy::class

        single<GetGpgAgentApprovalWindowVariantsImpl>() bind GetGpgAgentApprovalWindowVariants::class

        single<PutEnvironmentsMcpApprovalWindowImpl>() bind PutEnvironmentsMcpApprovalWindow::class

        single<PutEnvironmentsMcpApprovalTimeoutImpl>() bind PutEnvironmentsMcpApprovalTimeout::class

        single<GetEnvironmentsMcpApprovalWindowImpl>() bind GetEnvironmentsMcpApprovalWindow::class

        single<GetEnvironmentsMcpApprovalTimeoutImpl>() bind GetEnvironmentsMcpApprovalTimeout::class

        single<PutCliApprovalWindowImpl>() bind PutCliApprovalWindow::class

        single<PutCliApprovalTimeoutImpl>() bind PutCliApprovalTimeout::class

        single<GetCliApprovalWindowImpl>() bind GetCliApprovalWindow::class

        single<GetCliApprovalTimeoutImpl>() bind GetCliApprovalTimeout::class

        single<PutBrowserExtensionApprovalWindowImpl>() bind PutBrowserExtensionApprovalWindow::class

        single<PutBrowserExtensionApprovalTimeoutImpl>() bind PutBrowserExtensionApprovalTimeout::class

        single<GetBrowserExtensionApprovalWindowImpl>() bind GetBrowserExtensionApprovalWindow::class

        single<GetBrowserExtensionApprovalTimeoutImpl>() bind GetBrowserExtensionApprovalTimeout::class

        single<GetEnvironmentsApprovalWindowVariantsImpl>() bind GetEnvironmentsApprovalWindowVariants::class

        single<GetAgentApprovalTimeoutVariantsImpl>() bind GetAgentApprovalTimeoutVariants::class

        single<GetGpgAgentDisplayKeyNamesImpl>() bind GetGpgAgentDisplayKeyNames::class

        single<GetGpgAgentFilterImpl>() bind GetGpgAgentFilter::class

        single<GetGpgAgentStatusImpl>() bind GetGpgAgentStatus::class

        single<GetAllowScreenshotsImpl>() bind GetAllowScreenshots::class

        single<GetAllowTwoPanelLayoutInLandscapeImpl>() bind GetAllowTwoPanelLayoutInLandscape::class

        single<GetAllowTwoPanelLayoutInPortraitImpl>() bind GetAllowTwoPanelLayoutInPortrait::class

        single<PutAllowScreenshotsImpl>() bind PutAllowScreenshots::class

        single<GetUseExternalBrowserImpl>() bind GetUseExternalBrowser::class

        single<PutUserExternalBrowserImpl>() bind PutUseExternalBrowser::class

        single<GetGlobalShortcutsImpl>() bind GetGlobalShortcuts::class

        single<GetCloseToTrayImpl>() bind GetCloseToTray::class

        single<GetStartInBackgroundImpl>() bind GetStartInBackground::class

        single<PutCloseToTrayImpl>() bind PutCloseToTray::class

        single<PutStartInBackgroundImpl>() bind PutStartInBackground::class

        single<GetMinimizeOnCopyImpl>() bind GetMinimizeOnCopy::class

        single<PutMinimizeOnCopyImpl>() bind PutMinimizeOnCopy::class

        single<GetUiScaleImpl>() bind GetUiScale::class

        single<PutUiScaleImpl>() bind PutUiScale::class

        single<PutAllowTwoPanelLayoutInLandscapeImpl>() bind PutAllowTwoPanelLayoutInLandscape::class

        single<PutAllowTwoPanelLayoutInPortraitImpl>() bind PutAllowTwoPanelLayoutInPortrait::class

        single<PutAutofillDefaultMatchDetectionImpl>() bind PutAutofillDefaultMatchDetection::class

        single<PutAutofillInlineSuggestionsImpl>() bind PutAutofillInlineSuggestions::class

        single<PutAutofillKeyboardMoveToNextFieldImpl>() bind PutAutofillKeyboardMoveToNextField::class

        single<PutAutofillKeyboardSwitchBackImpl>() bind PutAutofillKeyboardSwitchBack::class

        single<PutAutofillManualSelectionImpl>() bind PutAutofillManualSelection::class

        single<PutAutofillRespectAutofillOffImpl>() bind PutAutofillRespectAutofillOff::class

        single<PutAutofillPasskeysEnabledImpl>() bind PutAutofillPasskeysEnabled::class

        single<PutAutofillSaveRequestImpl>() bind PutAutofillSaveRequest::class

        single<PutAutofillSaveUriImpl>() bind PutAutofillSaveUri::class

        single<GetThemeVariantsImpl>() bind GetThemeVariants::class

        single<GetColorsVariantsImpl>() bind GetColorsVariants::class

        single<GetNavAnimationImpl>() bind GetNavAnimation::class

        single<GetNavLabelImpl>() bind GetNavLabel::class

        single<GetPersistedNavItemsConfigImpl>() bind GetPersistedNavItemsConfig::class

        single<GetNavAnimationVariantsImpl>() bind GetNavAnimationVariants::class

        single<GetFontImpl>() bind GetFont::class

        single<GetFontVariantsImpl>() bind GetFontVariants::class

        single<PutFontImpl>() bind PutFont::class

        single<GetLocaleVariantsImpl>() bind GetLocaleVariants::class

        single<GetThemeImpl>() bind GetTheme::class

        single<GetThemeUseAmoledDarkImpl>() bind GetThemeUseAmoledDark::class

        single<GetThemeExpressiveImpl>() bind GetThemeExpressive::class

        single<GetColorsImpl>() bind GetColors::class

        single<GetSubscriptionsImpl>() bind GetSubscriptions::class

        single<GetProductsImpl>() bind GetProducts::class

        single<GetCanWriteImpl>() bind GetCanWrite::class

        single<PutConcealFieldsImpl>() bind PutConcealFields::class

        single<PutClipboardAutoRefreshImpl>() bind PutClipboardAutoRefresh::class

        single<PutClipboardAutoClearImpl>() bind PutClipboardAutoClear::class

        single<GetClipboardAutoClearImpl>() bind GetClipboardAutoClear::class

        single<GetClipboardAutoClearVariantsImpl>() bind GetClipboardAutoClearVariants::class

        single<GetAgentHistoryRetentionImpl>() bind GetAgentHistoryRetention::class

        single<GetGeneratorHistoryRetentionImpl>() bind GetGeneratorHistoryRetention::class

        single<GetHistoryRetentionVariantsImpl>() bind GetHistoryRetentionVariants::class

        single<PutAgentHistoryRetentionImpl>() bind PutAgentHistoryRetention::class

        single<PutGeneratorHistoryRetentionImpl>() bind PutGeneratorHistoryRetention::class

        single<GetAppUpdateLevelImpl>() bind GetAppUpdateLevel::class

        single<PutAppUpdateLevelImpl>() bind PutAppUpdateLevel::class

        single<GetAppUpdateDelayImpl>() bind GetAppUpdateDelay::class

        single<PutAppUpdateDelayImpl>() bind PutAppUpdateDelay::class

        single<GetAppUpdateDelayVariantsImpl>() bind GetAppUpdateDelayVariants::class

        single<GetAppUpdate> {
            GetAppUpdateImpl(
                settingsReadRepository = get(),
                getAppUpdateLevel = get(),
                getAppUpdateDelay = get(),
                appDistribution = get(),
            )
        }

        single<GetClipboardAutoRefreshImpl>() bind GetClipboardAutoRefresh::class

        single<GetClipboardAutoRefreshVariantsImpl>() bind GetClipboardAutoRefreshVariants::class

        single<GetAllowScreenshotsVariantsImpl>() bind GetAllowScreenshotsVariants::class

        single<GetWriteAccessImpl>() bind GetWriteAccess::class

        single<GetDebugScreenDelayImpl>() bind GetDebugScreenDelay::class

        single<GetAppIconsImpl>() bind GetAppIcons::class

        single<GetWebsiteIconsImpl>() bind GetWebsiteIcons::class

        single<GetMarkdownImpl>() bind GetMarkdown::class

        single<GetWebDavTransactionsImpl>() bind GetWebDavTransactions::class

        single<GetAttachmentsOfflineAllImpl>() bind GetAttachmentsOfflineAll::class

        single<GetAttachmentsOfflineMaxSizeImpl>() bind GetAttachmentsOfflineMaxSize::class

        single<GetAttachmentsOfflineMaxSizeVariantsImpl>() bind GetAttachmentsOfflineMaxSizeVariants::class

        single<GetAttachmentsOfflineNetworkImpl>() bind GetAttachmentsOfflineNetwork::class

        single<GetAttachmentsOfflinePolicyImpl>() bind GetAttachmentsOfflinePolicy::class

        single<GetAutotypeSpeedImpl>() bind GetAutotypeSpeed::class

        single<GetGravatarUrlImpl>() bind GetGravatarUrl::class

        single<GetGravatarImpl>() bind GetGravatar::class

        single<PutGravatarImpl>() bind PutGravatar::class

        single<GetInMemoryLogsEnabledImpl>() bind GetInMemoryLogsEnabled::class

        single<GetInMemoryLogsImpl>() bind GetInMemoryLogs::class

        single<PutInMemoryLogsEnabledImpl>() bind PutInMemoryLogsEnabled::class

        single<InMemoryLogRepositoryImpl>() bind InMemoryLogRepository::class

        single<LogSinkRegistry> {
            LogSinkRegistry(
                listOf(get<InMemoryLogRepository>()) + get<PlatformLogSinkRegistry>().values,
            )
        }

        single<LogRepository> {
            LogRepositoryBridge(
                logRepositoryList = get<LogSinkRegistry>().values,
            )
        }

        single<GetJustDeleteMeByUrlImpl>() bind GetJustDeleteMeByUrl::class

        single<GetJustGetMyDataByUrlImpl>() bind GetJustGetMyDataByUrl::class

        single<PutWriteAccessImpl>() bind PutWriteAccess::class

        single<PutDebugScreenDelayImpl>() bind PutDebugScreenDelay::class

        single<PutAppIconsImpl>() bind PutAppIcons::class

        single<PutWebsiteIconsImpl>() bind PutWebsiteIcons::class

        single<PutMarkdownImpl>() bind PutMarkdown::class

        single<PutWebDavTransactionsImpl>() bind PutWebDavTransactions::class

        single<PutAttachmentsOfflineAllImpl>() bind PutAttachmentsOfflineAll::class

        single<PutAttachmentsOfflineMaxSizeImpl>() bind PutAttachmentsOfflineMaxSize::class

        single<PutAttachmentsOfflineNetworkImpl>() bind PutAttachmentsOfflineNetwork::class

        single<PutAutotypeSpeedImpl>() bind PutAutotypeSpeed::class

        single<PutOnboardingLastVisitInstantImpl>() bind PutOnboardingLastVisitInstant::class

        single<GetOnboardingLastVisitInstantImpl>() bind GetOnboardingLastVisitInstant::class

        single<GetAppVersionImpl>() bind GetAppVersion::class

        single<GetVersionLogImpl>() bind GetVersionLog::class

        single<PasswordGeneratorDiceware>() bind GetPassphrase::class

        single<JustGetMyDataServiceImpl>() bind JustGetMyDataService::class

        single<IdRepository> {
            val store = get<KeyValueStoreFactory>().get(Files.DEVICE_ID)
            IdRepositoryImpl(
                store = store,
            )
        }

        single<StateRepository> {
            val store = get<KeyValueStoreFactory>().get(Files.UI_STATE)
            StateRepositoryImpl(
                store = store,
                json = get(),
            )
        }

        single<GetAppVersionCodeImpl>() bind GetAppVersionCode::class

        single<GetAppVersionNameImpl>() bind GetAppVersionName::class

        single<GetAppBuildTypeImpl>() bind GetAppBuildType::class

        factory<KeyReadRepository> {
            get<KeyRepositoryImpl>()
        }

        factory<KeyReadWriteRepository> {
            get<KeyRepositoryImpl>()
        }

        single {
            SettingsRepositoryImpl(
                store = get<KeyValueStoreFactory>().get(Files.SETTINGS),
                json = get(),
                base64Service = get(),
            )
        }

        factory<SettingsReadRepository> {
            get<SettingsRepositoryImpl>()
        }

        factory<SettingsReadWriteRepository> {
            get<SettingsRepositoryImpl>()
        }

        single<ExposedAccountRepository> {
            ExposedAccountRepositoryImpl(
                exposedDatabaseManager = get(),
                cryptoGenerator = get(),
                dispatcher = databaseDispatcher(),
            )
        }

        single<UrlBlockRepositoryExposed> {
            UrlBlockRepositoryExposed(
                exposedDatabaseManager = get(),
                dispatcher = databaseDispatcher(),
            )
        }
    }
}
