package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.feature.home.vault.screen.content.create
import com.artemchep.keyguard.feature.home.vault.screen.content.createExpDate
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentContext
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentDisplay
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentSecrecy
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentServices
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentVaultContext
import com.artemchep.keyguard.feature.home.vault.screen.content.EnvironmentMountsSection
import com.artemchep.keyguard.feature.home.vault.screen.content.Holder
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherContentItems
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherTagItems
import com.artemchep.keyguard.feature.home.vault.screen.content.cipherUriHoldersIo
import com.artemchep.keyguard.feature.home.vault.screen.content.sshBookmarkConnectableUrlsIo
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Directions
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Textsms
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import arrow.core.Either
import arrow.core.getOrElse
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.shared
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import com.artemchep.keyguard.common.model.BarcodeImageFormat
import com.artemchep.keyguard.common.model.CheckPasswordLeakRequest
import com.artemchep.keyguard.common.model.CipherFieldSwitchToggleRequest
import com.artemchep.keyguard.common.model.CipherId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DFolderTree
import com.artemchep.keyguard.common.model.DGpgKeyserverState
import com.artemchep.keyguard.common.model.DOrganization
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilder
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.GpgKeyserverVerificationStatus
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.LinkInfoAndroid
import com.artemchep.keyguard.common.model.LinkInfoExecute
import com.artemchep.keyguard.common.model.LinkInfoLaunch
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.model.RemoveAttachmentRequest
import com.artemchep.keyguard.common.model.UsernameVariation2
import com.artemchep.keyguard.ui.UsernameVariationIcon
import com.artemchep.keyguard.common.model.alertScore
import com.artemchep.keyguard.common.model.canDelete
import com.artemchep.keyguard.common.model.canEdit
import com.artemchep.keyguard.common.model.firstOrNull
import com.artemchep.keyguard.common.model.formatH
import com.artemchep.keyguard.common.model.ignores
import com.artemchep.keyguard.common.model.isWatchtowerEligible
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.service.app.parser.AndroidAppFDroidParser
import com.artemchep.keyguard.common.service.app.parser.AndroidAppGooglePlayParser
import com.artemchep.keyguard.common.service.app.parser.IosAppAppStoreParser
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.environment.EnvironmentMount
import com.artemchep.keyguard.common.service.environment.EnvironmentMountStatus
import com.artemchep.keyguard.common.service.environment.EnvironmentAccess
import com.artemchep.keyguard.common.service.environment.EnvironmentMounts
import com.artemchep.keyguard.common.service.environment.EnvironmentServiceException
import com.artemchep.keyguard.common.service.environment.ensureElevatedAccess
import com.artemchep.keyguard.common.service.environment.environmentReferenceLookup
import com.artemchep.keyguard.common.service.environment.environmentReferenceTargets
import com.artemchep.keyguard.feature.environments.EnvironmentFieldReference
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.environments.EnvironmentReferenceResolution
import com.artemchep.keyguard.feature.environments.mounts.createDisableEnvironmentMount
import com.artemchep.keyguard.feature.environments.mounts.createEnvironmentMountDropdown
import com.artemchep.keyguard.feature.environments.mounts.titleH
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.feature.environments.editableDefinition
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator
import com.artemchep.keyguard.common.service.crypto.SshCertificate
import com.artemchep.keyguard.common.service.crypto.SshCertificateParser
import com.artemchep.keyguard.common.service.crypto.parsePrimaryKeyInfo
import com.artemchep.keyguard.common.service.crypto.problemAt
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.service.download.DownloadManager
import com.artemchep.keyguard.common.service.dragout.dragOutFileName
import com.artemchep.keyguard.common.service.execute.ExecuteCommand
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractorRegistry
import com.artemchep.keyguard.common.service.extract.LinkInfoRegistry
import com.artemchep.keyguard.common.service.gpgagent.canEditGpgCertificate
import com.artemchep.keyguard.common.service.gpgagent.chunkedGpgFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPrivateKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPublicKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgFingerprint
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgKeygrip
import com.artemchep.keyguard.common.service.gpgagent.parseGpgAgentMetadataOrNull
import com.artemchep.keyguard.common.service.gpgagent.toGpgFingerprintUriOrNull
import com.artemchep.keyguard.common.service.gpgkeyserver.isEligibleForGpgKeyserverRefresh
import com.artemchep.keyguard.common.service.placeholder.Placeholder
import com.artemchep.keyguard.common.service.placeholder.PlaceholderFactoryRegistry
import com.artemchep.keyguard.common.service.placeholder.PlaceholderScope
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.service.placeholder.placeholderFormat
import com.artemchep.keyguard.common.service.sshagent.bookmarks.SshBookmark
import com.artemchep.keyguard.common.service.sshagent.bookmarks.displayHostRange
import com.artemchep.keyguard.common.service.sshagent.bookmarks.parseSshBookmark
import com.artemchep.keyguard.common.service.sshagent.bookmarks.toDisplayString
import com.artemchep.keyguard.common.service.sshagent.bookmarks.toSshCommand
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.AddCipherOpenedHistory
import com.artemchep.keyguard.common.usecase.ArchiveCipherById
import com.artemchep.keyguard.common.usecase.CanPreviewAttachment
import com.artemchep.keyguard.common.usecase.ChangeCipherNameById
import com.artemchep.keyguard.common.usecase.ChangeCipherPasswordById
import com.artemchep.keyguard.common.usecase.ChangeGpgKeyExpirationById
import com.artemchep.keyguard.common.usecase.CheckPasswordLeak
import com.artemchep.keyguard.common.usecase.CipherExpiringCheck
import com.artemchep.keyguard.common.usecase.CipherFieldSwitchToggle
import com.artemchep.keyguard.common.usecase.CipherIncompleteCheck
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlAutoFix
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.CopyCipherById
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.DownloadAttachment
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.common.usecase.FavouriteCipherById
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewRoute
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCheckPinPasswords
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetConcealFields
import com.artemchep.keyguard.common.usecase.GetFolderTreeById
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetGpgKeyserverConfig
import com.artemchep.keyguard.common.usecase.GetGpgKeyserverState
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetJustDeleteMeByUrl
import com.artemchep.keyguard.common.usecase.GetJustGetMyDataByUrl
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetPasskeys
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetTwoFa
import com.artemchep.keyguard.common.usecase.GetUrlOverrides
import com.artemchep.keyguard.common.usecase.GetWatchtowerUnreadAlerts
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.GpgKeyExport
import com.artemchep.keyguard.common.usecase.GpgKeyPrivateExport
import com.artemchep.keyguard.common.usecase.GpgKeyPublicExport
import com.artemchep.keyguard.common.usecase.KeyCertificateExport
import com.artemchep.keyguard.common.usecase.KeyPrivateExport
import com.artemchep.keyguard.common.usecase.KeyPublicExport
import com.artemchep.keyguard.common.usecase.MarkWatchtowerAlertAsRead
import com.artemchep.keyguard.common.usecase.MoveCipherToFolderById
import com.artemchep.keyguard.common.usecase.PasskeyTargetCheck
import com.artemchep.keyguard.common.usecase.PatchWatchtowerAlertCipher
import com.artemchep.keyguard.common.usecase.RePromptCipherById
import com.artemchep.keyguard.common.usecase.RefreshGpgPublicKeys
import com.artemchep.keyguard.common.usecase.RemoveAttachment
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.RemoveCipherById
import com.artemchep.keyguard.common.usecase.RestoreCipherById
import com.artemchep.keyguard.common.usecase.RetryCipher
import com.artemchep.keyguard.common.usecase.TrashCipherById
import com.artemchep.keyguard.common.usecase.UnarchiveCipherById
import com.artemchep.keyguard.common.usecase.UploadGpgPublicKey
import com.artemchep.keyguard.common.usecase.VerifyGpgPublicKey
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.impl.WatchtowerInactivePasskey
import com.artemchep.keyguard.common.usecase.impl.WatchtowerInactiveTfa
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.canRetry
import com.artemchep.keyguard.core.store.bitwarden.expired
import com.artemchep.keyguard.core.store.bitwarden.message
import com.artemchep.keyguard.feature.attachmentpreview.AttachmentPreviewRouteFactory
import com.artemchep.keyguard.feature.attachments.model.AttachmentDragPreparer
import com.artemchep.keyguard.feature.attachments.model.AttachmentOffline
import com.artemchep.keyguard.feature.dragout.model.DragOutSource
import com.artemchep.keyguard.feature.dragout.model.draggableUrl
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.attachments.util.attachmentOfflineAllFlow
import com.artemchep.keyguard.feature.attachments.util.createAttachmentItem
import com.artemchep.keyguard.feature.attachments.util.createPendingAttachmentItem
import com.artemchep.keyguard.feature.auth.common.util.REGEX_EMAIL
import com.artemchep.keyguard.feature.barcodetype.BarcodeTypeRoute
import com.artemchep.keyguard.feature.barcodetype.createBarcodeTypeHistoryKey
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.createElevatedAccessVerify
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.runVerified
import com.artemchep.keyguard.feature.crashlytics.crashlyticsTap
import com.artemchep.keyguard.feature.emailleak.EmailLeakRoute
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.generator.gpgkey.GpgKeyActions
import com.artemchep.keyguard.feature.generator.sshkey.SshKeyActions
import com.artemchep.keyguard.feature.gpgkey.createGpgKeyCapabilitiesRow
import com.artemchep.keyguard.feature.gpgkey.createGpgKeyDateRows
import com.artemchep.keyguard.feature.gpgkey.createGpgKeyStatusInfoItem
import com.artemchep.keyguard.feature.gpgkey.createGpgSubKeyItems
import com.artemchep.keyguard.feature.gpgkey.displayUserIds
import com.artemchep.keyguard.feature.gpgkey.formatGpgAlgorithm
import com.artemchep.keyguard.feature.gpgkey.primaryUserId
import com.artemchep.keyguard.feature.home.settings.component.cliPlatformClasses
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.LeAddRoute
import com.artemchep.keyguard.feature.home.vault.by
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRoute
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsRouteFactory
import com.artemchep.keyguard.feature.home.vault.component.UrlAppStoreListings
import com.artemchep.keyguard.feature.home.vault.component.formatCardNumber
import com.artemchep.keyguard.feature.home.vault.link.CipherRelations
import com.artemchep.keyguard.feature.home.vault.link.resolveCipherRelations
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.VaultUriIcon
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.home.vault.search.sort.PasswordSort
import com.artemchep.keyguard.feature.home.vault.util.cipherArchiveAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangeGpgKeyExpiryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangeNameAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangePasswordAction
import com.artemchep.keyguard.feature.home.vault.util.cipherCopyToAction
import com.artemchep.keyguard.feature.home.vault.util.cipherDeleteAction
import com.artemchep.keyguard.feature.home.vault.util.cipherDisableConfirmAccessAction
import com.artemchep.keyguard.feature.home.vault.util.cipherEnableConfirmAccessAction
import com.artemchep.keyguard.feature.home.vault.util.cipherExportAction
import com.artemchep.keyguard.feature.home.vault.util.cipherMoveToFolderAction
import com.artemchep.keyguard.feature.home.vault.util.cipherRefreshGpgPublicKeyAction
import com.artemchep.keyguard.feature.home.vault.util.cipherRestoreAction
import com.artemchep.keyguard.feature.home.vault.util.cipherSendAction
import com.artemchep.keyguard.feature.home.vault.util.cipherTrashAction
import com.artemchep.keyguard.feature.home.vault.util.cipherUnarchiveAction
import com.artemchep.keyguard.feature.home.vault.util.cipherUploadGpgPublicKeyAction
import com.artemchep.keyguard.feature.home.vault.util.cipherVerifyGpgPublicKeyAction
import com.artemchep.keyguard.feature.home.vault.util.cipherViewPasswordHistoryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherCreateEnvironmentMountAction
import com.artemchep.keyguard.feature.home.vault.util.cipherViewCliAgentHistoryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherViewSshAgentHistoryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherWatchtowerAlerts
import com.artemchep.keyguard.feature.home.vault.util.formatSshCertificateProblem
import com.artemchep.keyguard.feature.home.vault.util.formatSshCertificateTime
import com.artemchep.keyguard.feature.home.vault.watchtower
import com.artemchep.keyguard.feature.justdeleteme.directory.JustDeleteMeServiceViewDialogRoute
import com.artemchep.keyguard.feature.justgetdata.directory.JustGetMyDataViewDialogRoute
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvents
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.passkeys.PasskeysCredentialViewRoute
import com.artemchep.keyguard.feature.passkeys.PasskeysCredentialViewRouteFactory
import com.artemchep.keyguard.feature.passkeys.passkeyPickAction
import com.artemchep.keyguard.feature.passkeys.directory.PasskeysServiceViewDialogRoute
import com.artemchep.keyguard.feature.passwordleak.PasswordLeakRoute
import com.artemchep.keyguard.feature.passwordmemory.PasswordMemoryRoute
import com.artemchep.keyguard.feature.send.action.createSendActionOrNull
import com.artemchep.keyguard.feature.send.action.createShareAction
import com.artemchep.keyguard.feature.tfa.directory.TwoFaServiceViewDialogRoute
import com.artemchep.keyguard.feature.websiteleak.WebsiteLeakRoute
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.ContextItemBuilder
import com.artemchep.keyguard.ui.FingerprintPlaneta
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.autoclose.launchAutoPopSelfHandler
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.colorizePassword
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.IconBoxContainer
import com.artemchep.keyguard.ui.icons.KeyguardConflicts
import com.artemchep.keyguard.ui.icons.KeyguardTwoFa
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.icons.iconSmall
import com.artemchep.keyguard.ui.markdown.MarkdownParser
import com.artemchep.keyguard.ui.selection.SelectionHandle
import com.artemchep.keyguard.ui.selection.selectionHandle
import com.artemchep.keyguard.ui.text.annotate
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.totp.formatCode2
import io.ktor.http.Url
import kotlin.jvm.JvmName
import kotlin.time.Clock
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.currentKoinScope

typealias RevealConcealFlow = Flow<Unit>

@Composable
fun vaultViewScreenState(
    mode: AppMode,
    contentColor: Color,
    disabledContentColor: Color,
    itemId: String,
    accountId: String,
) = with(currentKoinScope()) {
    vaultViewScreenState(
        getAccounts = get(),
        getCanWrite = get(),
        getCiphers = get(),
        getCollections = get(),
        getOrganizations = get(),
        getFolders = get(),
        getFolderTreeById = get(),
        getConcealFields = get(),
        getMarkdown = get(),
        getAppIcons = get(),
        getWebsiteIcons = get(),
        getPasskeys = get(),
        getTwoFa = get(),
        getTotpCode = get(),
        getPasswordStrength = get(),
        getUrlOverrides = get(),
        passkeyTargetCheck = get(),
        getWatchtowerUnreadAlerts = get(),
        markWatchtowerAlertAsRead = get(),
        cryptoGenerator = get(),
        keyPairGenerator = get(),
        gpgPublicKeyParser = getOrNull<GpgPublicKeyParser>()
            ?: GpgPublicKeyParserUnsupported,
        keyPrivateExport = get(),
        keyPublicExport = get(),
        keyCertificateExport = get(),
        sshCertificateParser = get(),
        gpgKeyExport = get(),
        gpgPublicKeyExport = get(),
        gpgPrivateKeyExport = get(),
        cipherUnsecureUrlCheck = get(),
        cipherUnsecureUrlAutoFix = get(),
        cipherFieldSwitchToggle = get(),
        moveCipherToFolderById = get(),
        tldService = get(),
        equivalentDomainsBuilderFactory = get(),
        patchWatchtowerAlertCipher = get(),
        rePromptCipherById = get(),
        changeCipherNameById = get(),
        changeCipherPasswordById = get(),
        changeGpgKeyExpirationById = get(),
        checkPasswordLeak = get(),
        getCheckPinPasswords = get(),
        uploadGpgPublicKey = get(),
        getGpgKeyserverConfig = get(),
        getGpgKeyserverState = get(),
        refreshGpgPublicKeys = get(),
        verifyGpgPublicKey = get(),
        retryCipher = get(),
        executeCommand = get(),
        copyCipherById = get(),
        restoreCipherById = get(),
        trashCipherById = get(),
        unarchiveCipherById = get(),
        archiveCipherById = get(),
        removeCipherById = get(),
        confirmAccessByPassword = get(),
        favouriteCipherById = get(),
        downloadManager = get(),
        downloadAttachment = get(),
        prepareAttachmentDrag = AttachmentDragPreparer(get()),
        removeAttachment = get(),
        attachmentOffline = AttachmentOffline(get(), get(), get(), get(), get()),
        canPreviewAttachment = get(),
        attachmentPreviewRouteFactory = get(),
        passkeysCredentialViewRouteFactory = get(),
        vaultViewRouteFactory = get(),
        vaultRouteFactory = get(),
        collectionsRouteFactory = get(),
        cipherExpiringCheck = get(),
        cipherIncompleteCheck = get(),
        clipboardService = get(),
        getGravatarUrl = get(),
        dateFormatter = get(),
        addCipherOpenedHistory = get(),
        getJustDeleteMeByUrl = get(),
        getJustGetMyDataByUrl = get(),
        windowCoroutineScope = get(),
        placeholderFactories = get<PlaceholderFactoryRegistry>().values,
        linkInfoExtractors = get<LinkInfoExtractorRegistry>().values,
        iosAppAppStoreParser = get(),
        androidAppGooglePlayParser = get(),
        androidAppFDroidParser = get(),
        confirmationRouteFactory = get(),
        environmentAccess = get(),
        environmentMounts = get(),
        mode = mode,
        contentColor = contentColor,
        disabledContentColor = disabledContentColor,
        itemId = itemId,
        accountId = accountId,
    )
}

private class CipherSauce(
    val cipher: DSecret,
    val cipherUrisIo: IO<List<Holder>>,
    /** The SSH bookmarks that an app can open. */
    val sshBookmarkConnectableUrlsIo: IO<Set<String>>,
    val canEdit: Boolean,
    val canDelete: Boolean,
)

@Composable
fun vaultViewScreenState(
    mode: AppMode,
    contentColor: Color,
    disabledContentColor: Color,
    getAccounts: GetAccounts,
    getCanWrite: GetCanWrite,
    getCiphers: GetCiphers,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getFolders: GetFolders,
    getFolderTreeById: GetFolderTreeById,
    getConcealFields: GetConcealFields,
    getMarkdown: GetMarkdown,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getPasskeys: GetPasskeys,
    getTwoFa: GetTwoFa,
    getTotpCode: GetTotpCode,
    getPasswordStrength: GetPasswordStrength,
    getUrlOverrides: GetUrlOverrides,
    passkeyTargetCheck: PasskeyTargetCheck,
    getWatchtowerUnreadAlerts: GetWatchtowerUnreadAlerts,
    markWatchtowerAlertAsRead: MarkWatchtowerAlertAsRead,
    cryptoGenerator: CryptoGenerator,
    keyPairGenerator: KeyPairGenerator,
    gpgPublicKeyParser: GpgPublicKeyParser,
    keyPrivateExport: KeyPrivateExport,
    keyPublicExport: KeyPublicExport,
    keyCertificateExport: KeyCertificateExport,
    sshCertificateParser: SshCertificateParser,
    gpgKeyExport: GpgKeyExport,
    gpgPublicKeyExport: GpgKeyPublicExport,
    gpgPrivateKeyExport: GpgKeyPrivateExport,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    cipherUnsecureUrlAutoFix: CipherUnsecureUrlAutoFix,
    cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    moveCipherToFolderById: MoveCipherToFolderById,
    tldService: TldService,
    equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
    patchWatchtowerAlertCipher: PatchWatchtowerAlertCipher,
    rePromptCipherById: RePromptCipherById,
    changeCipherNameById: ChangeCipherNameById,
    changeCipherPasswordById: ChangeCipherPasswordById,
    changeGpgKeyExpirationById: ChangeGpgKeyExpirationById,
    checkPasswordLeak: CheckPasswordLeak,
    getCheckPinPasswords: GetCheckPinPasswords,
    uploadGpgPublicKey: UploadGpgPublicKey,
    getGpgKeyserverConfig: GetGpgKeyserverConfig,
    getGpgKeyserverState: GetGpgKeyserverState,
    refreshGpgPublicKeys: RefreshGpgPublicKeys,
    verifyGpgPublicKey: VerifyGpgPublicKey,
    retryCipher: RetryCipher,
    executeCommand: ExecuteCommand,
    copyCipherById: CopyCipherById,
    restoreCipherById: RestoreCipherById,
    trashCipherById: TrashCipherById,
    unarchiveCipherById: UnarchiveCipherById,
    archiveCipherById: ArchiveCipherById,
    removeCipherById: RemoveCipherById,
    confirmAccessByPassword: ConfirmAccessByPasswordUseCase,
    favouriteCipherById: FavouriteCipherById,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    prepareAttachmentDrag: AttachmentDragPreparer,
    removeAttachment: RemoveAttachment,
    attachmentOffline: AttachmentOffline,
    canPreviewAttachment: CanPreviewAttachment,
    attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
    passkeysCredentialViewRouteFactory: PasskeysCredentialViewRouteFactory,
    vaultViewRouteFactory: VaultViewRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
    collectionsRouteFactory: CollectionsRouteFactory,
    cipherExpiringCheck: CipherExpiringCheck,
    cipherIncompleteCheck: CipherIncompleteCheck,
    clipboardService: ClipboardService,
    getGravatarUrl: GetGravatarUrl,
    dateFormatter: DateFormatter,
    addCipherOpenedHistory: AddCipherOpenedHistory,
    getJustDeleteMeByUrl: GetJustDeleteMeByUrl,
    getJustGetMyDataByUrl: GetJustGetMyDataByUrl,
    iosAppAppStoreParser: IosAppAppStoreParser,
    androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    androidAppFDroidParser: AndroidAppFDroidParser,
    windowCoroutineScope: WindowCoroutineScope,
    placeholderFactories: List<Placeholder.Factory>,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    environmentAccess: EnvironmentAccess,
    environmentMounts: EnvironmentMounts,
    itemId: String,
    accountId: String,
) = produceScreenState(
    key = "vault_view",
    initial = VaultViewState(),
    args = arrayOf(
        getAccounts,
        getCiphers,
        getCollections,
        getOrganizations,
        getFolders,
        getFolderTreeById,
        getConcealFields,
        getWebsiteIcons,
        getPasswordStrength,
        downloadAttachment,
        clipboardService,
        dateFormatter,
        gpgPublicKeyParser,
        verifyGpgPublicKey,
        windowCoroutineScope,
        linkInfoExtractors,
        itemId,
        accountId,
    ),
) {
    vaultViewScreenStateProducer(
        mode = mode,
        contentColor = contentColor,
        disabledContentColor = disabledContentColor,
        getAccounts = getAccounts,
        getCanWrite = getCanWrite,
        getCiphers = getCiphers,
        getCollections = getCollections,
        getOrganizations = getOrganizations,
        getFolders = getFolders,
        getFolderTreeById = getFolderTreeById,
        getConcealFields = getConcealFields,
        getMarkdown = getMarkdown,
        getAppIcons = getAppIcons,
        getWebsiteIcons = getWebsiteIcons,
        getPasskeys = getPasskeys,
        getTwoFa = getTwoFa,
        getTotpCode = getTotpCode,
        getPasswordStrength = getPasswordStrength,
        getUrlOverrides = getUrlOverrides,
        passkeyTargetCheck = passkeyTargetCheck,
        getWatchtowerUnreadAlerts = getWatchtowerUnreadAlerts,
        markWatchtowerAlertAsRead = markWatchtowerAlertAsRead,
        cryptoGenerator = cryptoGenerator,
        keyPairGenerator = keyPairGenerator,
        gpgPublicKeyParser = gpgPublicKeyParser,
        keyPrivateExport = keyPrivateExport,
        keyPublicExport = keyPublicExport,
        keyCertificateExport = keyCertificateExport,
        sshCertificateParser = sshCertificateParser,
        gpgKeyExport = gpgKeyExport,
        gpgPublicKeyExport = gpgPublicKeyExport,
        gpgPrivateKeyExport = gpgPrivateKeyExport,
        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
        cipherUnsecureUrlAutoFix = cipherUnsecureUrlAutoFix,
        cipherFieldSwitchToggle = cipherFieldSwitchToggle,
        moveCipherToFolderById = moveCipherToFolderById,
        tldService = tldService,
        equivalentDomainsBuilderFactory = equivalentDomainsBuilderFactory,
        patchWatchtowerAlertCipher = patchWatchtowerAlertCipher,
        rePromptCipherById = rePromptCipherById,
        changeCipherNameById = changeCipherNameById,
        changeCipherPasswordById = changeCipherPasswordById,
        changeGpgKeyExpirationById = changeGpgKeyExpirationById,
        checkPasswordLeak = checkPasswordLeak,
        getCheckPinPasswords = getCheckPinPasswords,
        uploadGpgPublicKey = uploadGpgPublicKey,
        getGpgKeyserverConfig = getGpgKeyserverConfig,
        getGpgKeyserverState = getGpgKeyserverState,
        refreshGpgPublicKeys = refreshGpgPublicKeys,
        verifyGpgPublicKey = verifyGpgPublicKey,
        retryCipher = retryCipher,
        executeCommand = executeCommand,
        copyCipherById = copyCipherById,
        restoreCipherById = restoreCipherById,
        trashCipherById = trashCipherById,
        unarchiveCipherById = unarchiveCipherById,
        archiveCipherById = archiveCipherById,
        removeCipherById = removeCipherById,
        confirmAccessByPassword = confirmAccessByPassword,
        favouriteCipherById = favouriteCipherById,
        downloadManager = downloadManager,
        downloadAttachment = downloadAttachment,
        prepareAttachmentDrag = prepareAttachmentDrag,
        removeAttachment = removeAttachment,
        attachmentOffline = attachmentOffline,
        canPreviewAttachment = canPreviewAttachment,
        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
        passkeysCredentialViewRouteFactory = passkeysCredentialViewRouteFactory,
        vaultViewRouteFactory = vaultViewRouteFactory,
        vaultRouteFactory = vaultRouteFactory,
        collectionsRouteFactory = collectionsRouteFactory,
        cipherExpiringCheck = cipherExpiringCheck,
        cipherIncompleteCheck = cipherIncompleteCheck,
        clipboardService = clipboardService,
        getGravatarUrl = getGravatarUrl,
        dateFormatter = dateFormatter,
        addCipherOpenedHistory = addCipherOpenedHistory,
        getJustDeleteMeByUrl = getJustDeleteMeByUrl,
        getJustGetMyDataByUrl = getJustGetMyDataByUrl,
        iosAppAppStoreParser = iosAppAppStoreParser,
        androidAppGooglePlayParser = androidAppGooglePlayParser,
        androidAppFDroidParser = androidAppFDroidParser,
        windowCoroutineScope = windowCoroutineScope,
        placeholderFactories = placeholderFactories,
        linkInfoExtractors = linkInfoExtractors,
        confirmationRouteFactory = confirmationRouteFactory,
        environmentAccess = environmentAccess,
        environmentMounts = environmentMounts,
        itemId = itemId,
        accountId = accountId,
    )
}

suspend fun RememberStateFlowScope.vaultViewScreenStateProducer(
    mode: AppMode,
    contentColor: Color,
    disabledContentColor: Color,
    getAccounts: GetAccounts,
    getCanWrite: GetCanWrite,
    getCiphers: GetCiphers,
    getCollections: GetCollections,
    getOrganizations: GetOrganizations,
    getFolders: GetFolders,
    getFolderTreeById: GetFolderTreeById,
    getConcealFields: GetConcealFields,
    getMarkdown: GetMarkdown,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getPasskeys: GetPasskeys,
    getTwoFa: GetTwoFa,
    getTotpCode: GetTotpCode,
    getPasswordStrength: GetPasswordStrength,
    getUrlOverrides: GetUrlOverrides,
    passkeyTargetCheck: PasskeyTargetCheck,
    getWatchtowerUnreadAlerts: GetWatchtowerUnreadAlerts,
    markWatchtowerAlertAsRead: MarkWatchtowerAlertAsRead,
    cryptoGenerator: CryptoGenerator,
    keyPairGenerator: KeyPairGenerator,
    gpgPublicKeyParser: GpgPublicKeyParser,
    keyPrivateExport: KeyPrivateExport,
    keyPublicExport: KeyPublicExport,
    keyCertificateExport: KeyCertificateExport,
    sshCertificateParser: SshCertificateParser,
    gpgKeyExport: GpgKeyExport,
    gpgPublicKeyExport: GpgKeyPublicExport,
    gpgPrivateKeyExport: GpgKeyPrivateExport,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    cipherUnsecureUrlAutoFix: CipherUnsecureUrlAutoFix,
    cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    moveCipherToFolderById: MoveCipherToFolderById,
    tldService: TldService,
    equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
    patchWatchtowerAlertCipher: PatchWatchtowerAlertCipher,
    rePromptCipherById: RePromptCipherById,
    changeCipherNameById: ChangeCipherNameById,
    changeCipherPasswordById: ChangeCipherPasswordById,
    changeGpgKeyExpirationById: ChangeGpgKeyExpirationById,
    checkPasswordLeak: CheckPasswordLeak,
    getCheckPinPasswords: GetCheckPinPasswords,
    uploadGpgPublicKey: UploadGpgPublicKey,
    getGpgKeyserverConfig: GetGpgKeyserverConfig,
    getGpgKeyserverState: GetGpgKeyserverState,
    refreshGpgPublicKeys: RefreshGpgPublicKeys,
    verifyGpgPublicKey: VerifyGpgPublicKey,
    retryCipher: RetryCipher,
    executeCommand: ExecuteCommand,
    copyCipherById: CopyCipherById,
    restoreCipherById: RestoreCipherById,
    trashCipherById: TrashCipherById,
    unarchiveCipherById: UnarchiveCipherById,
    archiveCipherById: ArchiveCipherById,
    removeCipherById: RemoveCipherById,
    confirmAccessByPassword: ConfirmAccessByPasswordUseCase,
    favouriteCipherById: FavouriteCipherById,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    prepareAttachmentDrag: AttachmentDragPreparer,
    removeAttachment: RemoveAttachment,
    attachmentOffline: AttachmentOffline,
    canPreviewAttachment: CanPreviewAttachment,
    attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
    passkeysCredentialViewRouteFactory: PasskeysCredentialViewRouteFactory,
    vaultViewRouteFactory: VaultViewRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
    collectionsRouteFactory: CollectionsRouteFactory,
    cipherExpiringCheck: CipherExpiringCheck,
    cipherIncompleteCheck: CipherIncompleteCheck,
    clipboardService: ClipboardService,
    getGravatarUrl: GetGravatarUrl,
    dateFormatter: DateFormatter,
    addCipherOpenedHistory: AddCipherOpenedHistory,
    getJustDeleteMeByUrl: GetJustDeleteMeByUrl,
    getJustGetMyDataByUrl: GetJustGetMyDataByUrl,
    iosAppAppStoreParser: IosAppAppStoreParser,
    androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    androidAppFDroidParser: AndroidAppFDroidParser,
    windowCoroutineScope: WindowCoroutineScope,
    placeholderFactories: List<Placeholder.Factory>,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    environmentAccess: EnvironmentAccess,
    environmentMounts: EnvironmentMounts,
    itemId: String,
    accountId: String,
): Flow<VaultViewState> {
    addCipherOpenedHistory(
        AddCipherOpenedHistoryRequest(
            accountId = accountId,
            cipherId = itemId,
        ),
    )
        .attempt()
        .launchIn(windowCoroutineScope)

    val copy = copier()
    val contentServices = CipherContentServices(
        cryptoGenerator = cryptoGenerator,
        dateFormatter = dateFormatter,
        getTotpCode = getTotpCode,
        getPasswordStrength = getPasswordStrength,
        getGravatarUrl = getGravatarUrl,
        keyPairGenerator = keyPairGenerator,
        sshCertificateParser = sshCertificateParser,
        gpgPublicKeyParser = gpgPublicKeyParser,
        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
        cipherUnsecureUrlAutoFix = cipherUnsecureUrlAutoFix,
        cipherFieldSwitchToggle = cipherFieldSwitchToggle,
        getJustDeleteMeByUrl = getJustDeleteMeByUrl,
        getJustGetMyDataByUrl = getJustGetMyDataByUrl,
        iosAppAppStoreParser = iosAppAppStoreParser,
        androidAppGooglePlayParser = androidAppGooglePlayParser,
        androidAppFDroidParser = androidAppFDroidParser,
        executeCommand = executeCommand,
        vaultViewRouteFactory = vaultViewRouteFactory,
        vaultRouteFactory = vaultRouteFactory,
        placeholderFactories = placeholderFactories,
    )

    val equivalentDomainsBuilder = equivalentDomainsBuilderFactory.build()
    val selectionHandle = selectionHandle("selection")
    val markdownParser = MarkdownParser()
    // The items are built again on each change, the
    // setting is read once for the screen.
    val attachmentOfflineAll = attachmentOfflineAllFlow(attachmentOffline)

    val accountFlow = getAccounts()
        .map { accounts ->
            accounts
                .firstOrNull { it.id.id == accountId }
        }
        .distinctUntilChanged()
    val secretFlow = getCiphers()
        .map { secrets ->
            secrets
                .firstOrNull { it.id == itemId && it.accountId == accountId }
        }
        .distinctUntilChanged()
        .shareInScreenScope()
    launchAutoPopSelfHandler(secretFlow)

    // Mark watchtower alert as read if the screen
    // is currently visible.
    launchUi {
        getWatchtowerUnreadAlerts()
            .map { alerts ->
                val cipherId = CipherId(itemId)
                val alert = alerts.firstOrNull(cipherId)
                cipherId.takeIf { alert != null }
            }
            .onEach { cipherId ->
                if (cipherId != null) {
                    markWatchtowerAlertAsRead(cipherId)
                        .launchIn(appScope)
                }
            }
            .launchIn(this)
    }

    val ciphersFlow = getCiphers()
        .map { secrets ->
            secrets
                .filter { it.isWatchtowerEligible }
        }
    val folderFlow = secretFlow
        .flatMapLatest { secret ->
            val folderId = secret?.folderId
                ?: return@flatMapLatest flowOf(null)
            getFolderTreeById(folderId)
        }
        .distinctUntilChanged()
    val collectionsFlow = getCollections()
        .combine(
            secretFlow
                .map { secret -> secret?.collectionIds.orEmpty() }
                .distinctUntilChanged(),
        ) { collections, collectionIds ->
            collectionIds
                .mapNotNull { collectionId ->
                    collections
                        .firstOrNull { it.id == collectionId && it.accountId == accountId }
                }
                .sortedWith(StringComparatorIgnoreCase(descending = true) { it.name })
        }
        .distinctUntilChanged()
    val organizationFlow = getOrganizations()
        .combine(
            secretFlow
                .map { secret -> secret?.organizationId }
                .distinctUntilChanged(),
        ) { organizations, organizationIdOrNull ->
            organizationIdOrNull?.let { organizationId ->
                organizations
                    .firstOrNull { it.id == organizationId && it.accountId == accountId }
            }
        }
        .distinctUntilChanged()

    val cipherExtraFlow = combine(
        secretFlow,
        collectionsFlow,
        getUrlOverrides(),
        getCanWrite(),
    ) { cipher, collections, urlOverrides, hasWriteAccess ->
        cipher
            ?: return@combine null
        val now = Clock.System.now()

        // Find ciphers that have some limitations
        val belongsToReadOnlyCollection by lazy {
            collections.any { it.readOnly }
        }
        val canEdit = hasWriteAccess && cipher.canEdit() && !belongsToReadOnlyCollection
        val canDelete = hasWriteAccess && cipher.canDelete() && !belongsToReadOnlyCollection

        val hasCanNotSeePassword =
            collections.all { it.hidePasswords } && collections.isNotEmpty()

        // Process URL placeholders and extract the link info.
        // We share the underlying job, so separate parts can
        // re-use the processing result.
        val cipherUrisIo = cipherUriHoldersIo(
            linkInfoExtractors = linkInfoExtractors,
            placeholderFactories = placeholderFactories,
            now = now,
            cipher = cipher,
            urlOverrides = urlOverrides,
        ).shared(tag = "Cipher URIs")
        val sshBookmarkConnectableUrlsIo = sshBookmarkConnectableUrlsIo(
            linkInfoExtractors = linkInfoExtractors,
            cipher = cipher,
        ).shared(tag = "Cipher SSH bookmarks")

        CipherSauce(
            cipher = cipher,
            cipherUrisIo = cipherUrisIo,
            sshBookmarkConnectableUrlsIo = sshBookmarkConnectableUrlsIo,
            canEdit = canEdit,
            canDelete = canDelete,
        )
    }

    val fff = MutableStateFlow(false)
    val bbb = fff
        .combine(secretFlow) { elevatedAccess, cipher ->
            elevatedAccess || cipher?.reprompt != true
        }
        .stateIn(appScope)

    var defaultReprompt = false

    // Observe the cipher pilling the
    // information whether we should or
    // should not show the reprompt.
    secretFlow
        .onEach { cipher ->
            // We disable the re-prompt feature for the watches as
            // it's very unlikely to be useful + it's super annoying
            // to perform an unlock on a watch.
            defaultReprompt = cipher?.reprompt == true &&
                    !CurrentPlatform.hasWatch()
        }
        .launchIn(appScope)

    fun executeWithRePrompt(
        reprompt: Boolean = defaultReprompt,
        block: () -> Unit,
    ) {
        createElevatedAccessVerify(
            required = reprompt,
            granted = fff,
        ).runVerified(block)
    }

    fun onLaunchEdit(
        cipher: DSecret,
    ) {
        val route = LeAddRoute(
            args = AddRoute.Args(
                behavior = AddRoute.Args.Behavior(
                    // When you edit a cipher, you do not know what field
                    // user is targeting, so it's better to not show the
                    // keyboard automatically.
                    autoShowKeyboard = false,
                    launchEditedCipher = false,
                ),
                initialValue = cipher,
            ),
        )
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    // The environment editor confirms the access itself, through the
    // environment service. Hand it the access already confirmed on
    // this screen, so that the user is not asked twice.
    fun onLaunchEnvironmentEdit(
        cipher: DSecret,
    ) = action {
        if (cipher.reprompt && fff.value) {
            try {
                environmentAccess.ensureElevatedAccess(cipher.id) { true }
            } catch (_: EnvironmentServiceException) {
                // The editor asks to confirm the access instead.
            }
        }
        onLaunchEdit(cipher)
    }

    // Returns the action that opens the editor of the item.
    fun createEditAction(
        cipher: DSecret,
    ): () -> Unit = if (cipher.type == DSecret.Type.Environment) {
        // lambda
        {
            onLaunchEnvironmentEdit(cipher)
        }
    } else {
        // lambda
        {
            executeWithRePrompt(cipher.reprompt) {
                onLaunchEdit(cipher)
            }
        }
    }

    val visibilityGlobalSink = mutablePersistedFlow("reveal") {
        Visibility.Event(
            value = false,
            timestamp = Clock.System.now(),
        )
    }
    val visibilityGlobalUserTransform: (Boolean, (Boolean) -> Unit) -> Unit =
        argh@{ newValue, setter ->
            if (!newValue) {
                visibilityGlobalSink.value = Visibility.Event(
                    value = false,
                    timestamp = Clock.System.now(),
                )
                return@argh Unit
            }

            // Handle the re-prompt protection
            return@argh executeWithRePrompt {
                setter(true)
            }
        }
    val visibilityGlobalConfig = Visibility.Global(
        globalRevealStateFlow = visibilityGlobalSink,
    )

    fun pairUnlessEmpty(
        value: String?,
        type: CopyText.Type,
    ): Pair<String, CopyText.Type>? {
        if (value.isNullOrEmpty()) {
            return null
        }
        return value to type
    }

    interceptKeyEvents(
        // Ctrl+C: Copy the primary field value
        KeyShortcut(
            key = GlobalShortcutKey.C,
            isCtrlPressed = true,
        ) to secretFlow
            .map { cipher ->
                if (cipher == null) {
                    return@map null
                }
                val primaryCopy = vaultViewPrimaryCopy(cipher)
                    ?: return@map null

                val performCopy = {
                    copy.copy(primaryCopy.value, primaryCopy.secret, primaryCopy.type)
                }
                val needsRePrompt = cipher.reprompt && primaryCopy.secret
                // lambda
                shortcut@{
                    executeWithRePrompt(needsRePrompt, performCopy)
                }
            },
        // Ctrl+Shift+C: Copy the secret field value
        KeyShortcut(
            key = GlobalShortcutKey.C,
            isCtrlPressed = true,
            isShiftPressed = true,
        ) to secretFlow
            .map { cipher ->
                val secretFieldPair =
                    pairUnlessEmpty(cipher?.login?.password, CopyText.Type.PASSWORD)
                        ?: pairUnlessEmpty(cipher?.card?.code, CopyText.Type.CARD_CVV)
                        ?: pairUnlessEmpty(cipher?.bankAccount?.pin, CopyText.Type.VALUE)
                        ?: pairUnlessEmpty(cipher?.driversLicense?.licenseNumber, CopyText.Type.LICENSE_NUMBER)
                        ?: pairUnlessEmpty(cipher?.passport?.passportNumber, CopyText.Type.PASSPORT_NUMBER)
                        ?: pairUnlessEmpty(cipher?.sshKey?.privateKey, CopyText.Type.PRIVATE_KEY)
                        ?: pairUnlessEmpty(cipher?.getGpgAgentPrivateKeyArmored(), CopyText.Type.PRIVATE_KEY)
                if (secretFieldPair == null) {
                    return@map null
                }

                val performCopy = {
                    val (value, type) = secretFieldPair
                    copy.copy(value, true, type)
                }
                val needsRePrompt = cipher?.reprompt != false
                // lambda
                shortcut@{
                    executeWithRePrompt(needsRePrompt, performCopy)
                }
            },
        // Ctrl+Alt+C: Copy the one time password value
        KeyShortcut(
            key = GlobalShortcutKey.C,
            isCtrlPressed = true,
            isAltPressed = true,
        ) to secretFlow
            .map { cipher ->
                val totpField = cipher?.login?.totp?.token
                    ?: return@map null
                // lambda
                {
                    // Generate the TOTP code and
                    // copy it.
                    appScope.launch {
                        val code = getTotpCode(totpField)
                            .firstOrNull()
                            ?.getOrNull()
                            ?.code
                        if (code != null) {
                            val copyType = CopyText.Type.OTP
                            copy.copy(code, false, copyType)
                        }
                    }
                }
            },
        // Ctrl+Shift+F: Open website
        KeyShortcut(
            key = GlobalShortcutKey.F,
            isCtrlPressed = true,
            isShiftPressed = true,
        ) to cipherExtraFlow
            .map { cipherExtra ->
                cipherExtra
                    ?: return@map null

                val uris = cipherExtra.cipherUrisIo
                    .attempt()
                    .bind()
                    .getOrElse {
                        return@map null
                    }

                fun getIntentForWebLinkInfo(info: LinkInfo): NavigationIntent? {
                    if (info !is LinkInfoPlatform.Web)
                        return null
                    return NavigationIntent.NavigateToBrowser(info.url.toString())
                }

                fun getIntentForAndroidLinkInfo(info: LinkInfo): NavigationIntent? {
                    if (info !is LinkInfoPlatform.Android)
                        return null
                    return NavigationIntent.NavigateToApp(info.packageName)
                }

                val handlers = buildList<(LinkInfo) -> NavigationIntent?> {
                    add(::getIntentForWebLinkInfo)
                    // On Android we can also open the app directly.
                    if (CurrentPlatform is Platform.Mobile.Android) {
                        add(::getIntentForAndroidLinkInfo)
                    }
                }

                fun findFirstIntentOrNull(
                    info: List<LinkInfo>,
                ): NavigationIntent? {
                    return info
                        .firstNotNullOfOrNull { linkInfo ->
                            handlers.firstNotNullOfOrNull { handler -> handler(linkInfo) }
                        }
                }

                val shortcutIntent = uris
                    .firstNotNullOfOrNull { uri ->
                        findFirstIntentOrNull(uri.info)
                            ?: uri.overrides
                                .firstNotNullOfOrNull { override ->
                                    val overrideContent = override.contentOrException
                                        .getOrNull()
                                        ?: return@firstNotNullOfOrNull null
                                    findFirstIntentOrNull(overrideContent.info)
                                }
                    }
                    ?: return@map null
                // lambda
                {
                    navigate(shortcutIntent)
                }
            },
        // Ctrl+R: Reveal/conceal th secret values
        KeyShortcut(
            key = GlobalShortcutKey.R,
            isCtrlPressed = true,
        ) to secretFlow
            .map { cipher ->
                val needsRePrompt = cipher?.reprompt != false
                // lambda
                shortcut@{
                    val visible = !visibilityGlobalSink.value.value
                    executeWithRePrompt(
                        reprompt = visible && needsRePrompt,
                    ) {
                        visibilityGlobalSink.value = Visibility.Event(
                            value = visible,
                            timestamp = Clock.System.now(),
                        )
                    }
                }
            },
        // Ctrl+E: Edit an item
        KeyShortcut(
            key = GlobalShortcutKey.E,
            isCtrlPressed = true,
        ) to cipherExtraFlow
            .map { cipherExtra ->
                if (cipherExtra == null || !cipherExtra.canEdit) {
                    return@map null
                }

                createEditAction(cipherExtra.cipher)
            },
        // Delete: Ask to move an item to trash
        KeyShortcut(
            key = GlobalShortcutKey.Delete,
        ) to cipherExtraFlow
            .map { cipherExtra ->
                if (cipherExtra == null || !cipherExtra.canDelete) {
                    return@map null
                }

                val cipher = cipherExtra.cipher
                val action = flow<FlatItemAction> {
                    if (cipher.deletedDate == null && cipher.service.remote != null) {
                        val trashAction = cipherTrashAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            trashCipherById = trashCipherById,
                            ciphers = listOf(cipher),
                        )
                        emit(trashAction)
                    }
                    if (cipher.deletedDate != null ||
                        cipher.service.remote == null ||
                        cipher.hasError
                    ) {
                        val deleteAction = cipherDeleteAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            removeCipherById = removeCipherById,
                            confirmAccessByPassword = confirmAccessByPassword,
                            ciphers = listOf(cipher),
                        )
                        emit(deleteAction)
                    }
                }.firstOrNull()
                    ?.onClick
                    ?: return@map null
                // lambda
                shortcut@{
                    action()
                }
            },
        // Ctrl+Delete: Ask to delete an item
        KeyShortcut(
            key = GlobalShortcutKey.Delete,
            isCtrlPressed = true,
        ) to cipherExtraFlow
            .map { cipherExtra ->
                if (cipherExtra == null || !cipherExtra.canDelete) {
                    return@map null
                }

                val cipher = cipherExtra.cipher
                val action = flow<FlatItemAction> {
                    val deleteAction = cipherDeleteAction(
                        confirmationRouteFactory = confirmationRouteFactory,
                        removeCipherById = removeCipherById,
                        confirmAccessByPassword = confirmAccessByPassword,
                        ciphers = listOf(cipher),
                    )
                    emit(deleteAction)
                }.firstOrNull()
                    ?.onClick
                    ?: return@map null
                // lambda
                shortcut@{
                    action()
                }
            },
    )

    val disableEnvironmentMount = createDisableEnvironmentMount(
        environmentMounts = environmentMounts,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    // Only an environment shows its local .env files and the
    // values of the items it references, so other items do
    // not depend on them.
    val isEnvironmentFlow = secretFlow
        .map { cipher -> cipher?.type == DSecret.Type.Environment }
        .distinctUntilChanged()
    // The local .env files are device-local, so they
    // change independently of the item itself.
    val environmentMountsFlow = isEnvironmentFlow
        .flatMapLatest { isEnvironment ->
            if (!isEnvironment) {
                val mounts = EnvironmentMountsSection(
                    mounts = emptyList(),
                    statuses = emptyMap(),
                    onDisable = disableEnvironmentMount,
                )
                return@flatMapLatest flowOf(mounts)
            }
            environmentMounts.state
                .map { state ->
                    val mounts = state.mounts
                        .filter { it.enabled && it.environmentId == itemId }
                    val mountIds = mounts
                        .mapTo(mutableSetOf()) { it.id }
                    EnvironmentMountsSection(
                        mounts = mounts,
                        statuses = state.statuses
                            .filterKeys { it in mountIds },
                        onDisable = disableEnvironmentMount,
                    )
                }
        }
        .distinctUntilChanged()
    // The values of the items an environment references
    // depend on the collections of those items.
    val environmentCollectionsFlow = isEnvironmentFlow
        .flatMapLatest { isEnvironment ->
            if (!isEnvironment) {
                return@flatMapLatest flowOf(emptyList<DCollection>())
            }
            getCollections()
        }
    // The keyserver results are stored apart from the
    // item, so they change independently of it.
    val gpgKeyserverStateFlow = secretFlow
        .map { cipher ->
            cipher
                ?.takeIf { it.type == DSecret.Type.GpgKey }
                ?.getGpgAgentFingerprint()
                ?.normalizeGpgFingerprint()
                ?.takeIf { it.isNotEmpty() }
        }
        .distinctUntilChanged()
        .flatMapLatest { fingerprint ->
            if (fingerprint == null) {
                return@flatMapLatest flowOf(null)
            }
            getGpgKeyserverState(fingerprint)
        }
    return combine(
        accountFlow,
        cipherExtraFlow,
        folderFlow,
        ciphersFlow,
        collectionsFlow,
        organizationFlow,
        getConcealFields(),
        getAppIcons(),
        getWebsiteIcons(),
        getCanWrite(),
        getMarkdown(),
        environmentMountsFlow,
        environmentCollectionsFlow,
        gpgKeyserverStateFlow,
        getCheckPinPasswords(),
    ) { array ->
        val accountOrNull = array[0] as DAccount?
        val secretSauceOrNull = array[1] as CipherSauce?
        val secretOrNull = secretSauceOrNull?.cipher
        val folderOrNull = array[2] as DFolderTree?
        val ciphers = array[3] as List<DSecret>
        val collections = array[4] as List<DCollection>
        val organizationOrNull = array[5] as DOrganization?
        val concealFields = array[6] as Boolean
        val appIcons = array[7] as Boolean
        val websiteIcons = array[8] as Boolean
        val canAddSecret = array[9] as Boolean
        val markdown = array[10] as Boolean
        val mountsSection = array[11] as EnvironmentMountsSection
        val allCollections = array[12] as List<DCollection>
        val gpgKeyserverState = array[13] as DGpgKeyserverState?
        val checkPinPasswords = array[14] as Boolean

        val content = when {
            accountOrNull == null || secretOrNull == null -> VaultViewState.Content.NotFound
            else -> {
                val verify = createElevatedAccessVerify(
                    required = secretOrNull.reprompt,
                    granted = fff,
                )

                // Find ciphers that have some limitations
                val hasCanNotWriteCiphers = collections.any { it.readOnly }
                val hasCanNotSeePassword =
                    collections.all { it.hidePasswords } && collections.isNotEmpty()
                val canEdit = canAddSecret && secretOrNull.canEdit() && !hasCanNotWriteCiphers
                val canDelete = canAddSecret && secretOrNull.canDelete() && !hasCanNotWriteCiphers

                val cipherUris = secretSauceOrNull
                    .cipherUrisIo.attempt().bind().getOrNull().orEmpty()
                val contentContext = CipherContentContext(
                    services = contentServices,
                    copy = copy,
                    sharingScope = screenScope, // FIXME: must not be a screen scope!!
                    now = Clock.System.now(),
                    account = accountOrNull,
                    ciphers = ciphers,
                    allCollections = allCollections,
                    cipherUris = cipherUris,
                    sshBookmarkConnectableUrlsIo = secretSauceOrNull.sshBookmarkConnectableUrlsIo,
                    display = CipherContentDisplay(
                        markdownParser = markdownParser,
                        markdown = markdown,
                        contentColor = contentColor,
                        disabledContentColor = disabledContentColor,
                        appIcons = appIcons,
                        websiteIcons = websiteIcons,
                        keyShortcuts = true,
                        idPrefix = "",
                    ),
                    secrecy = CipherContentSecrecy(
                        concealFields = concealFields || secretOrNull.reprompt,
                        hasCanNotSeePassword = hasCanNotSeePassword,
                        verify = verify,
                        globalConfig = visibilityGlobalConfig,
                        transformUserEvent = visibilityGlobalUserTransform,
                    ),
                    vault = CipherContentVaultContext(
                        mode = mode,
                        checkPasswordLeak = checkPasswordLeak,
                        checkPinPasswords = checkPinPasswords,
                        getTwoFa = getTwoFa,
                        getPasskeys = getPasskeys,
                        tldService = tldService,
                        equivalentDomainsBuilder = equivalentDomainsBuilder,
                        passkeyTargetCheck = passkeyTargetCheck,
                        passkeysCredentialViewRouteFactory = passkeysCredentialViewRouteFactory,
                        elevatedAccessGranted = fff,
                        canEdit = canEdit,
                        keyPublicExport = keyPublicExport,
                        keyPrivateExport = keyPrivateExport,
                        keyCertificateExport = keyCertificateExport,
                        gpgPublicKeyExport = gpgPublicKeyExport,
                        gpgPrivateKeyExport = gpgPrivateKeyExport,
                        gpgKeyserverState = gpgKeyserverState,
                        mountsSection = mountsSection,
                    ),
                )
                val icon = secretOrNull.toVaultItemIcon(
                    appIcons = appIcons,
                    websiteIcons = websiteIcons,
                )
                val primaryAction = if (
                    mode is AppMode.HasType &&
                    mode.type != null &&
                    mode.type != secretOrNull.type
                ) {
                    null
                } else when (mode) {
                    is AppMode.PickPasskey -> null
                    is AppMode.Main -> null
                    is AppMode.QuickSearch -> null
                    is AppMode.Pick -> {
                        FlatItemAction(
                            id = "cipher.primary.autofill",
                            title = Res.string.autofill.wrap(),
                            leading = icon(Icons.Outlined.AutoAwesome),
                            onClick = {
                                val cipher = secretOrNull
                                val extra = AppMode.Pick.Extra()
                                mode.onAutofill(cipher, extra)
                            },
                        )
                    }

                    is AppMode.Save -> null
                    is AppMode.SavePasskey -> {
                        FlatItemAction(
                            id = "cipher.primary.savePasskey",
                            title = Res.string.passkey_save.wrap(),
                            leading = icon(Icons.Outlined.Save),
                            onClick = {
                                val cipher = secretOrNull
                                mode.onComplete(cipher)
                            },
                        )
                    }
                    is AppMode.SavePassword -> {
                        FlatItemAction(
                            id = "cipher.primary.savePassword",
                            title = Res.string.password_save.wrap(),
                            leading = icon(Icons.Outlined.Save),
                            onClick = {
                                val cipher = secretOrNull
                                mode.onComplete(cipher)
                            },
                        )
                    }
                }
                VaultViewState.Content.Cipher(
                    locked = bbb,
                    data = secretOrNull,
                    icon = icon,
                    synced = secretOrNull.synced,
                    onFavourite = if (canEdit) {
                        // lambda
                        {
                            val cipherIds = setOf(secretOrNull.id)
                            favouriteCipherById(cipherIds, it)
                                .launchIn(windowCoroutineScope)
                        }
                    } else {
                        null
                    },
                    onEdit = if (canEdit) {
                        createEditAction(secretOrNull)
                    } else {
                        null
                    },
                    actions = listOfNotNull(
                        if (accountOrNull.type == AccountType.NATIVE && !hasCanNotSeePassword) {
                            FlatItemAction(
                                id = "cipher.native.conflicts",
                                icon = Icons.Outlined.KeyguardConflicts,
                                title = Res.string.native_conflicts_title.wrap(),
                                onClick = {
                                    val route = NativeReviewRoute.Item(accountId, itemId, canEdit)
                                    navigate(NavigationIntent.NavigateToRoute(route))
                                },
                            ).verify(verify)
                        } else {
                            null
                        },
                        cipherEnableConfirmAccessAction(
                            rePromptCipherById = rePromptCipherById,
                            ciphers = listOf(secretOrNull),
                        )
                            .takeIf { !secretOrNull.reprompt },
                        cipherDisableConfirmAccessAction(
                            rePromptCipherById = rePromptCipherById,
                            ciphers = listOf(secretOrNull),
                        )
                            .takeIf { secretOrNull.reprompt }
                            ?.verify(verify),
                        cipherViewPasswordHistoryAction(
                            cipher = secretOrNull,
                        )
                            .takeIf { secretOrNull.passwordHistory.isNotEmpty() }
                            ?.verify(verify),
                        cipherViewSshAgentHistoryAction(
                            cipher = secretOrNull,
                        )
                            .takeIf { secretOrNull.type == DSecret.Type.SshKey }
                            ?.verify(verify),
                        cipherViewCliAgentHistoryAction(
                            cipher = secretOrNull,
                        )
                            .takeIf {
                                secretOrNull.type == DSecret.Type.Environment &&
                                    cliPlatformClasses.any { it.isInstance(CurrentPlatform) }
                            }
                            ?.verify(verify),
                        cipherCreateEnvironmentMountAction(
                            cipher = secretOrNull,
                        )
                            .takeIf {
                                secretOrNull.type == DSecret.Type.Environment &&
                                    environmentMounts.state.value.supported &&
                                    // The native macOS app creates local .env
                                    // files in its own environment editor.
                                    CurrentPlatform !is Platform.Desktop.MacOS.Native
                            },
                        cipherChangeNameAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            changeCipherNameById = changeCipherNameById,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canEdit },
                        cipherChangePasswordAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            changeCipherPasswordById = changeCipherPasswordById,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canEdit && secretOrNull.login != null }
                            ?.verify(verify),
                        cipherSendAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canAddSecret }?.verify(verify),
                        cipherCopyToAction(
                            copyCipherById = copyCipherById,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canAddSecret },
                        cipherMoveToFolderAction(
                            moveCipherToFolderById = moveCipherToFolderById,
                            accountId = AccountId(accountId),
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canEdit },
                        cipherWatchtowerAlerts(
                            confirmationRouteFactory = confirmationRouteFactory,
                            patchWatchtowerAlertCipher = patchWatchtowerAlertCipher,
                            ciphers = listOf(secretOrNull),
                        ),
                        cipherChangeGpgKeyExpiryAction(
                            gpgPublicKeyParser = gpgPublicKeyParser,
                            changeGpgKeyExpirationById = changeGpgKeyExpirationById,
                            cipher = secretOrNull,
                        )
                            .takeIf {
                                canEdit &&
                                        secretOrNull.type == DSecret.Type.GpgKey &&
                                        canEditGpgCertificate(
                                            privateKeyArmored = secretOrNull.getGpgAgentPrivateKeyArmored(),
                                            fingerprint = secretOrNull.getGpgAgentFingerprint(),
                                            metadata = secretOrNull.parseGpgAgentMetadataOrNull(),
                                        ) &&
                                        secretOrNull.getGpgAgentPublicKeyArmored()?.isNotBlank() == true &&
                                        gpgPublicKeyParser.isSupported &&
                                        changeGpgKeyExpirationById.isSupported
                            }
                            ?.verify(verify),
                        cipherVerifyGpgPublicKeyAction(
                            verifyGpgPublicKey = verifyGpgPublicKey,
                            cipher = secretOrNull,
                        )
                            .takeIf {
                                secretOrNull.getGpgAgentPublicKeyArmored()?.isNotBlank() == true &&
                                        secretOrNull.getGpgAgentFingerprint()?.isNotBlank() == true
                            }
                            ?.verify(verify),
                        cipherRefreshGpgPublicKeyAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            refreshGpgPublicKeys = refreshGpgPublicKeys,
                            cipher = secretOrNull,
                        )
                            .takeIf {
                                canEdit &&
                                        secretOrNull.isEligibleForGpgKeyserverRefresh()
                            }
                            ?.verify(verify),
                        cipherUploadGpgPublicKeyAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            uploadGpgPublicKey = uploadGpgPublicKey,
                            getGpgKeyserverConfig = getGpgKeyserverConfig,
                            gpgPublicKeyParser = gpgPublicKeyParser,
                            cipher = secretOrNull,
                        )
                            .takeIf { secretOrNull.getGpgAgentPublicKeyArmored()?.isNotBlank() == true }
                            ?.verify(verify),
                        kotlin.run {
                            val publicKeyArmored = secretOrNull.getGpgAgentPublicKeyArmored()
                                ?.takeIf { it.isNotBlank() }
                                ?: return@run null
                            val privateKeyArmored = secretOrNull.getGpgAgentPrivateKeyArmored()
                                ?.takeIf { it.isNotBlank() }
                                ?: return@run null
                            GpgKeyActions.saveKeys(
                                request = GpgKeyExport.Request(
                                    fingerprint = secretOrNull.getGpgAgentFingerprint().orEmpty(),
                                    publicKeyArmored = publicKeyArmored,
                                    privateKeyArmored = privateKeyArmored,
                                ),
                                gpgKeyExport = gpgKeyExport,
                            ).verify(verify)
                        },
                        // The remote ID is the same on every device.
                        copy.FlatItemAction(
                            id = "cipher.copyId",
                            title = Res.string.copy_id.wrap(),
                            value = secretOrNull.service.remote?.id ?: secretOrNull.id,
                            type = CopyText.Type.ID,
                        ),
                        cipherExportAction(
                            ciphers = listOf(secretOrNull),
                        ),
                        cipherArchiveAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            archiveCipherById = archiveCipherById,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canEdit && secretOrNull.archivedDate == null },
                        cipherUnarchiveAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            unarchiveCipherById = unarchiveCipherById,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canEdit && secretOrNull.archivedDate != null },
                        cipherTrashAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            trashCipherById = trashCipherById,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canDelete && (secretOrNull.deletedDate == null && secretOrNull.service.remote != null) },
                        cipherRestoreAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            restoreCipherById = restoreCipherById,
                            ciphers = listOf(secretOrNull),
                        ).takeIf { canDelete && secretOrNull.deletedDate != null },
                        cipherDeleteAction(
                            confirmationRouteFactory = confirmationRouteFactory,
                            removeCipherById = removeCipherById,
                            confirmAccessByPassword = confirmAccessByPassword,
                            ciphers = listOf(secretOrNull),
                        ).takeIf {
                            canDelete &&
                                    (secretOrNull.deletedDate != null ||
                                            secretOrNull.service.remote == null ||
                                            secretOrNull.hasError)
                        },
                    ),
                    primaryAction = primaryAction,
                    items = oh(
                        content = contentContext,
                        cipher = secretOrNull,
                        folder = folderOrNull,
                        organization = organizationOrNull,
                        collections = collections,
                        collectionsRouteFactory = collectionsRouteFactory,
                        selectionHandle = selectionHandle,
                        downloadManager = downloadManager,
                        downloadAttachment = downloadAttachment,
                        prepareAttachmentDrag = prepareAttachmentDrag,
                        removeAttachment = removeAttachment,
                        attachmentOffline = attachmentOffline,
                        attachmentOfflineAll = attachmentOfflineAll,
                        canPreviewAttachment = canPreviewAttachment,
                        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
                        retryCipher = retryCipher,
                        cipherExpiringCheck = cipherExpiringCheck,
                        cipherIncompleteCheck = cipherIncompleteCheck,
                    ).toList().transformShapes(),
                )
            }
        }
        VaultViewState(
            content = content,
        )
    }
}

/** The rows of [cipher]: its alerts, content, attachments, places and dates. */
private fun RememberStateFlowScope.oh(
    content: CipherContentContext,
    cipher: DSecret,
    folder: DFolderTree?,
    organization: DOrganization?,
    collections: List<DCollection>,
    collectionsRouteFactory: CollectionsRouteFactory,
    selectionHandle: SelectionHandle,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    prepareAttachmentDrag: AttachmentDragPreparer,
    removeAttachment: RemoveAttachment,
    attachmentOffline: AttachmentOffline,
    attachmentOfflineAll: Flow<AttachmentsOfflineAll>,
    canPreviewAttachment: CanPreviewAttachment,
    attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
    retryCipher: RetryCipher,
    cipherExpiringCheck: CipherExpiringCheck,
    cipherIncompleteCheck: CipherIncompleteCheck,
) = flow<VaultViewItem> {
    val hasWiFi = kotlin.run {
        val ssid = cipher.login?.username
            ?: cipher.fields
                .firstNotNullOfOrNull { field ->
                    field.value?.takeIf { field.name == "WiFi SSID" }
                        ?: field.value?.takeIf { field.name == "SSID" }
                }
        if (ssid.isNullOrBlank()) {
            return@run false
        }

        val password = cipher.login?.password
        val auth = cipher.fields
            .firstNotNullOfOrNull { field ->
                field.value
                    ?.takeIf { field.name == "WiFi Authentication Type" }
            }
        val hidden = cipher.fields
            .firstNotNullOfOrNull { field ->
                field.value
                    ?.takeIf { field.name == "WiFi Hidden" }
            }
        if (auth == null && hidden == null) {
            return@run false
        }

        val specialChars = listOf(
            '\\',
            ';',
            ',',
            '"',
            ':',
        )
        val payload = listOf(
            "S" to ssid,
            "T" to auth,
            "P" to password,
            "H" to hidden,
        )
            .mapNotNull { (key, value) ->
                // Ignore empty value
                if (value == null) {
                    return@mapNotNull null
                }

                key to value
            }
            .joinToString(separator = ";") { (key, value) ->
                val escapedValue = specialChars
                    .fold(value) { v, char ->
                        v.replace("$char", "\\$char")
                    }
                "$key:$escapedValue"
            }
        val qr = VaultViewItem.Qr(
            id = "qr",
            data = "WIFI:$payload;;",
        )
        emit(qr)
        return@run true
    }

    if (cipher.isKeptCopy) {
        emit(
            VaultViewItem.Info(
                id = "info.kept_copy",
                name = translate(Res.string.native_kept_copy_title),
                message = translate(Res.string.native_kept_copy_text),
            ),
        )
    }

    val cipherError = cipher.service.error
    if (cipherError != null && !cipherError.expired(cipher.revisionDate)) {
        val time = content.services.dateFormatter.formatDateTime(cipherError.revisionDate)
        val model = VaultViewItem.Error(
            id = "error",
            name = "Couldn't sync the item",
            message = if (cipherError.code == BitwardenService.Error.CODE_CONTENT_MISSING) {
                translate(Res.string.item_content_missing_text)
            } else {
                cipherError.message()
            },
            blob = cipherError.blob,
            timestamp = time,
            onRetry = if (cipherError.canRetry(cipher.revisionDate)) {
                // lambda
                {
                    val cipherIds = setOf(cipher.id)
                    retryCipher(cipherIds)
                        .launchIn(appScope)
                }
            } else {
                null
            },
            onCopyBlob = if (cipherError.blob != null) {
                // lambda
                {
                    content.copy.copy(
                        text = cipherError.blob,
                        hidden = false,
                    )
                }
            } else {
                null
            },
        )
        emit(model)
    }

    val incomplete by lazy {
        cipherIncompleteCheck.invoke(cipher)
    }
    if (
        !cipher.ignores(DWatchtowerAlertType.INCOMPLETE) &&
        incomplete
    ) {
        val model = VaultViewItem.Info(
            id = "info.incomplete",
            name = translate(Res.string.item_incomplete_title),
            message = translate(Res.string.item_incomplete_text),
        )
        emit(model)
    }

    val now = content.now
    val expiring = cipherExpiringCheck.invoke(cipher, now)
    if (
        !cipher.ignores(DWatchtowerAlertType.EXPIRING) &&
        expiring != null
    ) {
        val expired = expiring <= now
        val expiringTitle = if (expired) {
            translate(Res.string.expired)
        } else {
            translate(Res.string.expiring_soon)
        }

        val expiringDate = content.services.dateFormatter.formatDate(expiring)
        val expiringMessage = when (cipher.type) {
            DSecret.Type.Card -> listOf(
                translate(Res.string.expiry_tips_card_line1, expiringDate),
                translate(Res.string.expiry_tips_card_line2, expiringDate),
                translate(Res.string.expiry_tips_card_line3, expiringDate),
                translate(Res.string.expiry_tips_card_line4, expiringDate),
            ).joinToString(separator = "\n")

            else -> translate(Res.string.expiry_tips_item_line1, expiringDate)
        }
        val model = VaultViewItem.Info(
            id = "info.expiring",
            name = expiringTitle,
            message = expiringMessage,
        )
        emit(model)
    }

    emitAll(
        cipherContentItems(
            context = content,
            cipher = cipher,
            hasWiFi = hasWiFi,
        ),
    )
    if (cipher.attachments.isNotEmpty()) {
        val section = VaultViewItem.Section(
            id = "attachment",
            text = translate(Res.string.attachments),
        )
        emit(section)
        // items
        cipher.attachments.forEachIndexed { index, attachment ->
            when (attachment) {
                is DSecret.Attachment.Remote -> {
                    val downloadIo = kotlin.run {
                        val request = DownloadAttachmentRequest.ByLocalCipherAttachment(
                            cipher = cipher,
                            attachment = attachment,
                        )
                        downloadAttachment(listOf(request))
                    }
                    val removeIo = kotlin.run {
                        val request = RemoveAttachmentRequest.ByLocalCipherAttachment(
                            cipher = cipher,
                            attachment = attachment,
                        )
                        removeAttachment(listOf(request))
                    }

                    val actualItem = createAttachmentItem(
                        tag = DownloadInfoEntity.AttachmentDownloadTag(
                            localCipherId = cipher.id,
                            remoteCipherId = cipher.service.remote?.id,
                            attachmentId = attachment.id,
                        ),
                        selectionHandle = selectionHandle,
                        vaultViewRouteFactory = content.services.vaultViewRouteFactory,
                        sharingScope = content.sharingScope,
                        attachment = attachment,
                        launchViewCipherData = null,
                        downloadManager = downloadManager,
                        canPreviewAttachment = canPreviewAttachment,
                        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
                        downloadIo = downloadIo,
                        removeIo = removeIo,
                        verify = content.secrecy.verify,
                        offline = attachmentOffline,
                        offlineAll = attachmentOfflineAll,
                    )
                    val dragFileName = dragOutFileName(actualItem.name)
                    val wrapperItem = VaultViewItem.Attachment(
                        id = actualItem.key,
                        item = actualItem,
                        drag = if (prepareAttachmentDrag.canPrepare(attachment.size)) DragOutSource(
                            scope = content.sharingScope,
                            label = dragFileName,
                            // A re-prompt dialog cannot appear while a native drag is in flight.
                            promisedFileName = dragFileName.takeIf { content.secrecy.verify == null },
                            errorTitle = TextHolder.Res(Res.string.attachment_drag_error),
                            registerCancellation = { cancel ->
                                interceptKeyEvent(flowOf { event ->
                                    if (event.key == GlobalShortcutKey.Escape) {
                                        cancel()
                                        true
                                    } else false
                                })
                            },
                            prepare = { onProgress ->
                                // Native drags cannot wait through an authentication dialog.
                                // Remember authorization, then let the user start a fresh gesture.
                                var authorized = content.secrecy.verify == null
                                content.secrecy.verify?.invoke { authorized = true }
                                if (authorized) {
                                    val status = actualItem.statusState.value
                                    prepareAttachmentDrag(
                                        PrepareAttachmentContent.Request(
                                            attachment = DownloadAttachmentRequest.ByLocalCipherAttachment(
                                                cipher, attachment,
                                            ),
                                            name = actualItem.name,
                                            localUri = (status as? AttachmentItem.Status.Downloaded)?.localUrl,
                                        ),
                                        onProgress,
                                    )
                                } else null
                            },
                            onError = ::message,
                        ) else null,
                    )
                    emit(wrapperItem)
                }

                is DSecret.Attachment.Local -> {
                    val actualItem = createPendingAttachmentItem(
                        selectionHandle = selectionHandle,
                        attachment = attachment,
                    )
                    val wrapperItem = VaultViewItem.Attachment(
                        id = actualItem.key,
                        item = actualItem,
                    )
                    emit(wrapperItem)
                }
            }
        }
    }

    emitAll(
        cipherTagItems(
            context = content,
            tags = cipher.tags,
        ),
    )

    if (folder != null) {
        val section = VaultViewItem.Section(
            id = "folder",
            text = translate(Res.string.folder),
        )
        emit(section)

        val f = VaultViewItem.Folder(
            id = "folder.0",
            nodes = folder.hierarchy
                .map {
                    VaultViewItem.Folder.FolderNode(
                        name = it.name,
                        onClick = onClick {
                            val route = content.services.vaultRouteFactory.by(
                                folder = it.folder,
                            )
                            val intent = NavigationIntent.NavigateToRoute(route)
                            navigate(intent)
                        },
                    )
                },
            onClick = onClick {
                val route = content.services.vaultRouteFactory.by(
                    folder = folder.folder,
                )
                val intent = NavigationIntent.NavigateToRoute(route)
                navigate(intent)
            },
        )
        emit(f)
    }

    // A private vault's item is in its hidden collection,
    // which only holds the item's permissions.
    val shownCollections = collections.filterNot { it.hidden }
    if (shownCollections.isNotEmpty()) {
        val section = VaultViewItem.Section(
            id = "collection",
            text =
                if (shownCollections.size == 1) {
                    translate(Res.string.collection)
                } else {
                    translate(Res.string.collections)
                },
        )
        emit(section)
        shownCollections.forEach { collection ->
            val f = VaultViewItem.Collection(
                id = "collection.${collection.id}",
                title = collection.name,
                onClick = onClick {
                    val route = content.services.vaultRouteFactory.by(
                        collection = collection,
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                },
            )
            emit(f)
        }
    }

    if (organization != null) {
        val section = VaultViewItem.Section(
            id = "organization",
            text = translate(Res.string.organization),
        )
        emit(section)
        val f = VaultViewItem.Organization(
            id = "organization.0",
            title = organization.name,
            onClick = {
                val route = collectionsRouteFactory.create(
                    args = CollectionsRoute.Args(
                        accountId = organization.accountId.let(::AccountId),
                        organizationId = organization.id,
                    ),
                )
                val intent = NavigationIntent.NavigateToRoute(route)
                navigate(intent)
            },
        )
        emit(f)
    }

    val s = VaultViewItem.Spacer(
        id = "end.spacer",
        height = 24.dp,
    )
    emit(s)
    val x = VaultViewItem.Label(
        id = "account",
        text = if (content.account.username != null) {
            annotate(
                Res.string.vault_view_saved_to_label,
                content.account.username to SpanStyle(
                    color = content.display.contentColor,
                ),
                content.account.host to SpanStyle(
                    color = content.display.contentColor,
                ),
            )
        } else {
            annotate(
                Res.string.vault_view_saved_to_account_name_label,
                content.account.host to SpanStyle(
                    color = content.display.contentColor,
                ),
            )
        },
    )
    emit(x)
    val createdDate = cipher.createdDate
    if (createdDate != null) {
        val w = VaultViewItem.Label(
            id = "created",
            text = AnnotatedString(
                translate(
                    Res.string.vault_view_created_at_label,
                    content.services.dateFormatter.formatDateTime(createdDate),
                ),
            ),
        )
        emit(w)
    }

    val a = VaultViewItem.Label(
        id = "revision",
        text = AnnotatedString(
            translate(
                Res.string.vault_view_revision_label,
                content.services.dateFormatter.formatDateTime(cipher.revisionDate),
            ),
        ),
    )
    emit(a)
    val archivedDate = cipher.archivedDate
    if (archivedDate != null) {
        val b = VaultViewItem.Label(
            id = "archived",
            text = AnnotatedString(
                translate(
                    Res.string.vault_view_archived_at_label,
                    content.services.dateFormatter.formatDateTime(archivedDate),
                ),
            ),
        )
        emit(b)
    }
    val deletedDate = cipher.deletedDate
    if (deletedDate != null) {
        val b = VaultViewItem.Label(
            id = "deleted",
            text = AnnotatedString(
                translate(
                    Res.string.vault_view_deleted_at_label,
                    content.services.dateFormatter.formatDateTime(deletedDate),
                ),
            ),
        )
        emit(b)
    }

    if (!isRelease && false) {
        val debugSpacer = VaultViewItem.Spacer(
            id = "debug.spacer",
            height = 24.dp,
        )
        emit(debugSpacer)
        val debugSection = VaultViewItem.Section(
            id = "debug.section",
            text = "Debug",
        )
        emit(debugSection)

        // IDs
        val localId = create(
            copy = content.copy,
            cryptoGenerator = content.services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "debug.local_id",
            accountId = content.account.id,
            title = "Local ID",
            value = cipher.id,
        )
        emit(localId)
        val remoteId = create(
            copy = content.copy,
            cryptoGenerator = content.services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "debug.remote_id",
            accountId = content.account.id,
            title = "Remote ID",
            value = cipher.service.remote?.id.orEmpty(),
        )
        emit(remoteId)
        val remoteRevDate = create(
            copy = content.copy,
            cryptoGenerator = content.services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "debug.remote_rev_date",
            accountId = content.account.id,
            title = "Remote revision date",
            value = cipher.service.remote?.revisionDate
                ?.let { date ->
                    content.services.dateFormatter.formatDateTime(date)
                }
                .orEmpty(),
        )
        emit(remoteRevDate)
    }
}

internal data class VaultViewPrimaryCopy(
    val value: String,
    val type: CopyText.Type,
    /**
     * `true` if the value is a secret: it gets copied as
     * sensitive and is protected by the re-prompt.
     */
    val secret: Boolean,
)

/**
 * Picks the value that the Ctrl+C shortcut copies,
 * or `null` if the cipher has none.
 */
internal fun vaultViewPrimaryCopy(
    cipher: DSecret,
): VaultViewPrimaryCopy? {
    fun of(
        value: String?,
        type: CopyText.Type,
        secret: Boolean = false,
    ) = value
        ?.takeIf { it.isNotEmpty() }
        ?.let {
            VaultViewPrimaryCopy(
                value = it,
                type = type,
                secret = secret,
            )
        }

    return of(cipher.login?.username, CopyText.Type.USERNAME)
        ?: of(cipher.card?.number, CopyText.Type.CARD_NUMBER, secret = true)
        ?: of(cipher.bankAccount?.accountNumber, CopyText.Type.VALUE, secret = true)
        ?: of(cipher.driversLicense?.licenseNumber, CopyText.Type.LICENSE_NUMBER, secret = true)
        ?: of(cipher.passport?.passportNumber, CopyText.Type.PASSPORT_NUMBER, secret = true)
        ?: of(cipher.identity?.email, CopyText.Type.EMAIL)
        ?: of(cipher.identity?.phone, CopyText.Type.PHONE_NUMBER)
        ?: of(cipher.sshKey?.publicKey, CopyText.Type.PUBLIC_KEY)
        ?: of(cipher.getGpgAgentPublicKeyArmored(), CopyText.Type.PUBLIC_KEY)
        ?: of(cipher.notes, CopyText.Type.VALUE, secret = true)
}

@JvmName("verifyContextItemList")
fun List<ContextItem>.verify(
    verify: ((() -> Unit) -> Unit)? = null,
): List<ContextItem> = this
    .map {
        when (it) {
            is ContextItem.Section -> it
            is ContextItem.Custom -> it
            is FlatItemAction -> it.verify(verify)
        }
    }

fun List<FlatItemAction>.verify(
    verify: ((() -> Unit) -> Unit)? = null,
) = this
    .map {
        it.verify(verify)
    }

fun FlatItemAction.verify(
    verify: ((() -> Unit) -> Unit)? = null,
) = if (verify != null) {
    val defaultOnClick = onClick
    val protectedOnClick = if (defaultOnClick != null) {
        // lambda
        {
            verify.invoke {
                defaultOnClick()
            }
        }
    } else {
        null
    }
    this.copy(
        onClick = protectedOnClick,
    )
} else {
    this
}
