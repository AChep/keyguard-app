package com.artemchep.keyguard.feature.home.vault.screen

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
import com.artemchep.keyguard.common.model.DGlobalUrlOverride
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
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetCanWrite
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
import kotlin.time.Instant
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

private class Holder(
    val uri: DSecret.Uri,
    val info: List<LinkInfo>,
    val overrides: List<Override> = emptyList(),
) {
    data class Override(
        val override: DGlobalUrlOverride,
        val contentOrException: Either<Throwable, Content>,
    ) {
        data class Content(
            val uri: String,
            val info: List<LinkInfo>,
        )
    }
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

    fun getCipherUrisIo(
        now: Instant,
        cipher: DSecret,
        urlOverrides: List<DGlobalUrlOverride>,
    ) = ioEffect {
        val extractors = LinkInfoRegistry(linkInfoExtractors)

        // Processes a single URI
        suspend fun processUri(
            uri: DSecret.Uri,
        ) = when (uri.match) {
            // Regular expressions may use the {} control
            // symbols already. Since we do not want to break
            // existing data we ignore the placeholders and overrides.
            DSecret.Uri.MatchType.RegularExpression -> {
                val extra = extractors.process(uri)
                Holder(
                    uri = uri,
                    info = extra,
                )
            }

            else -> {
                val newUriPlaceholders = placeholderFactories
                    .create(
                        scope = PlaceholderScope(
                            now = now,
                            cipher = cipher,
                        ),
                    )
                val newUriString = kotlin.runCatching {
                    uri.uri.placeholderFormat(newUriPlaceholders)
                }.getOrElse { uri.uri }
                val newUri = uri.copy(uri = newUriString)

                // Process URL overrides
                val urlOverridePlaceholders by lazy {
                    placeholderFactories
                        .create(
                            scope = PlaceholderScope(
                                now = now,
                                cipher = cipher,
                                url = newUriString,
                            ),
                        )
                }
                val urlOverrideList = urlOverrides
                    .filter { override ->
                        override.enabled &&
                                override.regex.matches(newUriString)
                    }
                    .map { override ->
                        val contentOrException = Either.catch {
                            val command = override.command
                                .placeholderFormat(
                                    placeholders = urlOverridePlaceholders,
                                )
                            val extra = extractors.process(
                                DSecret.Uri(
                                    uri = command,
                                    match = DSecret.Uri.MatchType.Exact,
                                ),
                            )
                            Holder.Override.Content(
                                uri = command,
                                info = extra,
                            )
                        }
                        Holder.Override(
                            override = override,
                            contentOrException = contentOrException,
                        )
                    }

                val extra = extractors.process(newUri)
                Holder(
                    uri = newUri,
                    info = extra,
                    overrides = urlOverrideList,
                )
            }
        }

        cipher
            .uris
            .map { uri ->
                processUri(uri)
            }
    }

    // Android tells if no app opens the URL; other
    // platforms leave it to the system.
    fun getSshBookmarkConnectableUrlsIo(
        cipher: DSecret,
    ) = ioEffect {
        val extractors = LinkInfoRegistry(linkInfoExtractors)
        cipher.sshKey?.bookmarks.orEmpty()
            .map { it.url.trim() }
            .filter { url ->
                parseSshBookmark(url) != null && extractors
                    .process(DSecret.Uri(uri = url))
                    .none { it is LinkInfoLaunch.Deny }
            }
            .toSet()
    }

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
        val cipherUrisIo = getCipherUrisIo(
            now = now,
            cipher = cipher,
            urlOverrides = urlOverrides,
        ).shared(tag = "Cipher URIs")
        val sshBookmarkConnectableUrlsIo = getSshBookmarkConnectableUrlsIo(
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
                                        secretOrNull.getGpgAgentPrivateKeyArmored()?.isNotBlank() == true &&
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
                        mode = mode,
                        markdownParser = markdownParser,
                        vaultViewRouteFactory = vaultViewRouteFactory,
                        vaultRouteFactory = vaultRouteFactory,
                        collectionsRouteFactory = collectionsRouteFactory,
                        sharingScope = screenScope, // FIXME: must not be a screen scope!!
                        selectionHandle = selectionHandle,
                        canEdit = canEdit,
                        contentColor = contentColor,
                        disabledContentColor = disabledContentColor,
                        hasCanNotSeePassword = hasCanNotSeePassword,
                        downloadManager = downloadManager,
                        downloadAttachment = downloadAttachment,
                        prepareAttachmentDrag = prepareAttachmentDrag,
                        removeAttachment = removeAttachment,
                        attachmentOffline = attachmentOffline,
                        attachmentOfflineAll = attachmentOfflineAll,
                        canPreviewAttachment = canPreviewAttachment,
                        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
                        getPasskeys = getPasskeys,
                        getTwoFa = getTwoFa,
                        getTotpCode = getTotpCode,
                        getPasswordStrength = getPasswordStrength,
                        passkeyTargetCheck = passkeyTargetCheck,
                        passkeysCredentialViewRouteFactory = passkeysCredentialViewRouteFactory,
                        cryptoGenerator = cryptoGenerator,
                        keyPairGenerator = keyPairGenerator,
                        gpgPublicKeyParser = gpgPublicKeyParser,
                        keyPrivateExport = keyPrivateExport,
                        keyPublicExport = keyPublicExport,
                        keyCertificateExport = keyCertificateExport,
                        sshCertificateParser = sshCertificateParser,
                        gpgPublicKeyExport = gpgPublicKeyExport,
                        gpgPrivateKeyExport = gpgPrivateKeyExport,
                        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
                        cipherUnsecureUrlAutoFix = cipherUnsecureUrlAutoFix,
                        cipherFieldSwitchToggle = cipherFieldSwitchToggle,
                        checkPasswordLeak = checkPasswordLeak,
                        retryCipher = retryCipher,
                        executeCommand = executeCommand,
                        markdown = markdown,
                        concealFields = concealFields || secretOrNull.reprompt,
                        appIcons = appIcons,
                        websiteIcons = websiteIcons,
                        getGravatarUrl = getGravatarUrl,
                        copy = copy,
                        dateFormatter = dateFormatter,
                        sshBookmarkConnectableUrlsIo = secretSauceOrNull.sshBookmarkConnectableUrlsIo,
                        visibilityGlobalConfig = visibilityGlobalConfig,
                        visibilityGlobalUserTransform = visibilityGlobalUserTransform,
                        account = accountOrNull,
                        cipher = secretOrNull,
                        folder = folderOrNull,
                        organization = organizationOrNull,
                        tldService = tldService,
                        equivalentDomainsBuilder = equivalentDomainsBuilder,
                        ciphers = ciphers,
                        collections = collections,
                        allCollections = allCollections,
                        cipherUris = cipherUris,
                        cipherExpiringCheck = cipherExpiringCheck,
                        cipherIncompleteCheck = cipherIncompleteCheck,
                        getJustDeleteMeByUrl = getJustDeleteMeByUrl,
                        getJustGetMyDataByUrl = getJustGetMyDataByUrl,
                        iosAppAppStoreParser = iosAppAppStoreParser,
                        androidAppGooglePlayParser = androidAppGooglePlayParser,
                        androidAppFDroidParser = androidAppFDroidParser,
                        mountsSection = mountsSection,
                        gpgKeyserverState = gpgKeyserverState,
                        verify = verify,
                        elevatedAccessGranted = fff,
                    ).toList().transformShapes(),
                )
            }
        }
        VaultViewState(
            content = content,
        )
    }
}

private fun RememberStateFlowScope.oh(
    mode: AppMode,
    markdownParser: MarkdownParser,
    vaultViewRouteFactory: VaultViewRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
    collectionsRouteFactory: CollectionsRouteFactory,
    sharingScope: CoroutineScope,
    selectionHandle: SelectionHandle,
    canEdit: Boolean,
    contentColor: Color,
    disabledContentColor: Color,
    hasCanNotSeePassword: Boolean,
    downloadManager: DownloadManager,
    downloadAttachment: DownloadAttachment,
    prepareAttachmentDrag: AttachmentDragPreparer,
    removeAttachment: RemoveAttachment,
    attachmentOffline: AttachmentOffline,
    attachmentOfflineAll: Flow<AttachmentsOfflineAll>,
    canPreviewAttachment: CanPreviewAttachment,
    attachmentPreviewRouteFactory: AttachmentPreviewRouteFactory,
    getPasskeys: GetPasskeys,
    getTwoFa: GetTwoFa,
    getTotpCode: GetTotpCode,
    getPasswordStrength: GetPasswordStrength,
    passkeyTargetCheck: PasskeyTargetCheck,
    passkeysCredentialViewRouteFactory: PasskeysCredentialViewRouteFactory,
    cryptoGenerator: CryptoGenerator,
    keyPairGenerator: KeyPairGenerator,
    gpgPublicKeyParser: GpgPublicKeyParser,
    keyPrivateExport: KeyPrivateExport,
    keyPublicExport: KeyPublicExport,
    keyCertificateExport: KeyCertificateExport,
    sshCertificateParser: SshCertificateParser,
    gpgPublicKeyExport: GpgKeyPublicExport,
    gpgPrivateKeyExport: GpgKeyPrivateExport,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    cipherUnsecureUrlAutoFix: CipherUnsecureUrlAutoFix,
    cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    checkPasswordLeak: CheckPasswordLeak,
    retryCipher: RetryCipher,
    executeCommand: ExecuteCommand,
    markdown: Boolean,
    concealFields: Boolean,
    appIcons: Boolean,
    websiteIcons: Boolean,
    getGravatarUrl: GetGravatarUrl,
    copy: CopyText,
    dateFormatter: DateFormatter,
    sshBookmarkConnectableUrlsIo: IO<Set<String>>,
    visibilityGlobalConfig: Visibility.Global,
    visibilityGlobalUserTransform: (Boolean, (Boolean) -> Unit) -> Unit,
    account: DAccount,
    cipher: DSecret,
    folder: DFolderTree?,
    organization: DOrganization?,
    tldService: TldService,
    equivalentDomainsBuilder: EquivalentDomainsBuilder,
    ciphers: List<DSecret>,
    collections: List<DCollection>,
    allCollections: List<DCollection>,
    cipherUris: List<Holder>,
    cipherExpiringCheck: CipherExpiringCheck,
    cipherIncompleteCheck: CipherIncompleteCheck,
    getJustDeleteMeByUrl: GetJustDeleteMeByUrl,
    getJustGetMyDataByUrl: GetJustGetMyDataByUrl,
    iosAppAppStoreParser: IosAppAppStoreParser,
    androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    androidAppFDroidParser: AndroidAppFDroidParser,
    mountsSection: EnvironmentMountsSection,
    gpgKeyserverState: DGpgKeyserverState?,
    verify: ((() -> Unit) -> Unit)?,
    elevatedAccessGranted: MutableStateFlow<Boolean>,
) = flow<VaultViewItem> {
    val cipherRelations = resolveCipherRelations(
        cipher = cipher,
        ciphers = ciphers,
    )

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

    val cipherError = cipher.service.error
    if (cipherError != null && !cipherError.expired(cipher.revisionDate)) {
        val time = dateFormatter.formatDateTime(cipherError.revisionDate)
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
                    copy.copy(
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

    val now = Clock.System.now()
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

        val expiringDate = dateFormatter.formatDate(expiring)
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

    val gpgFingerprint = cipher.getGpgAgentFingerprint()
        ?.normalizeGpgFingerprint()
        ?.takeIf { it.isNotEmpty() }

    createGpgKeyItems(
        copy = copy,
        cryptoGenerator = cryptoGenerator,
        cipher = cipher,
        accountId = account.id,
        gpgFingerprint = gpgFingerprint,
        keyserverState = gpgKeyserverState,
        now = now,
        gpgPublicKeyParser = gpgPublicKeyParser,
        gpgPublicKeyExport = gpgPublicKeyExport,
        gpgPrivateKeyExport = gpgPrivateKeyExport,
        dateFormatter = dateFormatter,
        concealFields = concealFields,
        hasCanNotSeePassword = hasCanNotSeePassword,
        visibilityGlobalConfig = visibilityGlobalConfig,
        visibilityGlobalUserTransform = visibilityGlobalUserTransform,
        verify = verify,
    ).forEach { item ->
        emit(item)
    }

    if (cipher.type == DSecret.Type.Environment) {
        val items = environmentItems(
            cipher = cipher,
            ciphers = ciphers,
            collections = allCollections,
            account = account,
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            verify = verify,
            hasCanNotSeePassword = hasCanNotSeePassword,
            visibilityGlobalConfig = visibilityGlobalConfig,
            visibilityGlobalUserTransform = visibilityGlobalUserTransform,
            vaultViewRouteFactory = vaultViewRouteFactory,
            mountsSection = mountsSection,
            appIcons = appIcons,
            websiteIcons = websiteIcons,
        )
        emitAll(items)
    }

    val sshKey = cipher.sshKey
    if (sshKey != null) {
        val keyPair = kotlin.run {
            if (sshKey.publicKey == null ||
                sshKey.privateKey == null
            ) {
                return@run null
            }

            ioEffect(Dispatchers.Default) {
                val gen = keyPairGenerator.parse(
                    privateKey = sshKey.privateKey,
                    publicKey = sshKey.publicKey,
                )
                keyPairGenerator.populate(gen)
            }
                .attempt()
                .bind()
                .getOrNull()
        }
        if (sshKey.publicKey != null) {
            val publicKeyItem = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "sshKey.publicKey",
                accountId = account.id,
                title = translate(Res.string.public_key),
                value = sshKey.publicKey,
                shortcut = KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                ),
                maxLines = 4, // public key is too long to always show
                monospace = true,
                colorize = true,
                elevated = true,
                onBuildActions = {
                    if (keyPair == null) {
                        return@create
                    }

                    this += SshKeyActions.savePublicKey(
                        keyPair = keyPair,
                        publicKeyExport = keyPublicExport,
                    )
                },
            )
            emit(publicKeyItem)
        }
        if (sshKey.fingerprint != null) {
            val fingerprintItem = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "sshKey.fingerprint",
                accountId = account.id,
                trailing = {
                    Box(
                        modifier = Modifier
                            .size(72.dp),
                    ) {
                        FingerprintPlaneta(
                            fingerprint = sshKey.fingerprint,
                            modifier = Modifier
                                .wrapContentSize(unbounded = true)
                                .size(96.dp),
                        )
                    }
                },
                title = translate(Res.string.fingerprint),
                value = sshKey.fingerprint,
                monospace = true,
                colorize = true,
                elevated = true,
            )
            emit(fingerprintItem)
        }
        if (sshKey.privateKey != null) {
            val privateKeyItem = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "sshKey.privateKey",
                accountId = account.id,
                title = translate(Res.string.private_key),
                value = sshKey.privateKey,
                shortcut = KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                    isShiftPressed = true,
                ),
                verify = verify.takeIf { concealFields },
                // Private key might be too long to show if you
                // select a 4096-bit RSA. There's no point in
                // torturing the device rendering that string.
                maxLines = 24,
                monospace = true,
                colorize = true,
                elevated = true,
                visibility = Visibility(
                    concealed = concealFields,
                    hidden = hasCanNotSeePassword,
                    transformUserEvent = visibilityGlobalUserTransform,
                    globalConfig = visibilityGlobalConfig,
                ),
                onBuildActions = {
                    if (keyPair == null) {
                        return@create
                    }

                    this += SshKeyActions.savePrivateKey(
                        keyPair = keyPair,
                        privateKeyExport = keyPrivateExport,
                    )
                },
            )
            emit(privateKeyItem)
        }
        if (keyPair != null) {
            val keyLength = keyPairGenerator.getPrivateKeyLengthOrNull(keyPair)
            val rows = mutableListOf<VaultViewItem.Table.Row>()
            rows += VaultViewItem.Table.Row(
                title = translate(Res.string.key_type),
                value = keyPair.type.title,
            )
            if (keyLength != null) {
                rows += VaultViewItem.Table.Row(
                    title = translate(Res.string.length),
                    value = translate(Res.string.generator_key_length_item, keyLength),
                )
            }
            val typeItem = VaultViewItem.Table(
                id = "sshKey.keyType",
                elevation = 1.dp,
                rows = rows,
            )
            emit(typeItem)
        }
        val certificate = sshKey.certificate
        if (certificate != null) {
            val section = VaultViewItem.Section(
                id = "sshKey.certificate.section",
                text = translate(Res.string.ssh_certificate),
            )
            emit(section)

            val description = withContext(Dispatchers.Default) {
                sshCertificateParser.parse(
                    certificate = certificate,
                    publicKey = sshKey.publicKey,
                )
            }
            val problem = description.problemAt(
                epochSeconds = now.epochSeconds,
                hasPublicKey = !sshKey.publicKey.isNullOrBlank(),
            )
            if (problem != null) {
                val problemItem = VaultViewItem.Info(
                    id = "sshKey.certificate.problem",
                    name = translate(Res.string.ssh_certificate),
                    message = formatSshCertificateProblem(
                        problem = problem,
                        dateFormatter = dateFormatter,
                    ),
                )
                emit(problemItem)
            }
            val certificateItem = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "sshKey.certificate",
                accountId = account.id,
                title = translate(Res.string.ssh_certificate),
                value = certificate,
                maxLines = 4, // a certificate is too long to always show
                monospace = true,
                colorize = true,
                elevated = true,
                onBuildActions = {
                    this += SshKeyActions.saveCertificate(
                        certificate = certificate,
                        certificateExport = keyCertificateExport,
                    )
                },
            )
            emit(certificateItem)
            if (description != null) {
                val detailsItem = VaultViewItem.Table(
                    id = "sshKey.certificate.details",
                    elevation = 1.dp,
                    rows = createSshCertificateRows(
                        certificate = description,
                        dateFormatter = dateFormatter,
                    ),
                )
                emit(detailsItem)
            }
        }
    }

    val cipherCard = cipher.card
    if (cipherCard != null) {
        val model = create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            copyShortcut = KeyShortcut(
                GlobalShortcutKey.C,
                isCtrlPressed = true,
            ),
            id = "card",
            verify = verify.takeIf { concealFields },
            visibility = Visibility(
                concealed = concealFields,
                transformUserEvent = visibilityGlobalUserTransform,
                globalConfig = visibilityGlobalConfig,
            ),
            name = cipher.name,
            data = cipherCard,
        )
        emit(model)
        val cipherCardFromYear = cipherCard.fromYear
        val cipherCardFromMonth = cipherCard.fromMonth
        if (cipherCardFromYear != null || cipherCardFromMonth != null) {
            val item = createExpDate(
                copy = copy,
                id = "card.from_date",
                title = translate(Res.string.card_valid_from),
                year = cipherCardFromYear,
                month = cipherCardFromMonth,
                elevated = true,
            )
            emit(item)
        }
        val cipherCardExpYear = cipherCard.expYear
        val cipherCardExpMonth = cipherCard.expMonth
        if (cipherCardExpYear != null || cipherCardExpMonth != null) {
            val item = createExpDate(
                copy = copy,
                id = "card.exp_date",
                title = translate(Res.string.card_valid_to),
                year = cipherCardExpYear,
                month = cipherCardExpMonth,
                elevated = true,
            )
            emit(item)
        }
        val cipherCardCode = cipherCard.code
        if (cipherCardCode != null) {
            val cvv = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "card.cvv",
                accountId = account.id,
                title = translate(Res.string.vault_view_card_cvv_label),
                value = cipherCardCode,
                shortcut = KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                    isShiftPressed = true,
                ),
                verify = verify.takeIf { concealFields },
                visibility = Visibility(
                    concealed = concealFields,
                    hidden = hasCanNotSeePassword,
                    transformUserEvent = visibilityGlobalUserTransform,
                    globalConfig = visibilityGlobalConfig,
                ),
                monospace = true,
                elevated = true,
            )
            emit(cvv)
        }
    }
    val cipherLogin = cipher.login
    if (cipherLogin != null) {
        val cipherLoginUsername = cipherLogin.username
        if (cipherLoginUsername != null) {
            val usernameVariation = if (hasWiFi) {
                UsernameVariation2.Ssid
            } else {
                UsernameVariation2.of(
                    getGravatarUrl,
                    cipherLoginUsername,
                )
            }
            val title = if (hasWiFi) {
                translate(Res.string.ssid)
            } else translate(Res.string.username)
            val model = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "login.username",
                accountId = account.id,
                title = title,
                value = cipherLoginUsername,
                shortcut = KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                ),
                username = !hasWiFi,
                elevated = true,
                leading = {
                    UsernameVariationIcon(usernameVariation = usernameVariation)
                },
            )
            emit(model)
        }
        val cipherLoginPassword = cipherLogin.password
        if (cipherLoginPassword != null) {
            val scoreRaw =
                getPasswordStrength(cipherLoginPassword).attempt().bind().getOrNull()?.score

            val pwnage = checkPasswordLeak(CheckPasswordLeakRequest(cipherLoginPassword))
                .attempt()
                .asFlow()
                .map {
                    val occurrences = it.getOrElse { 0 }
                    if (
                        occurrences > 0 &&
                        !cipher.ignores(DWatchtowerAlertType.PWNED_PASSWORD)
                    )
                        VaultViewItem.Value.Badge(
                            text = translate(Res.string.password_pwned_label),
                            score = 0f,
                        )
                    else null
                }
                .stateIn(sharingScope, SharingStarted.Eagerly, null)
            val model = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "login.password",
                accountId = account.id,
                title = translate(Res.string.password),
                value = cipherLoginPassword,
                shortcut = KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                    isShiftPressed = true,
                ),
                verify = verify.takeIf { concealFields },
                visibility = Visibility(
                    concealed = concealFields,
                    hidden = hasCanNotSeePassword,
                    transformUserEvent = visibilityGlobalUserTransform,
                    globalConfig = visibilityGlobalConfig,
                ),
                password = true,
                monospace = true,
                colorize = true,
                elevated = true,
                badge = scoreRaw
                    ?.takeUnless { hasCanNotSeePassword }
                    ?.let {
                        val text = translate(it.formatH())
                        val score = it.alertScore()
                        VaultViewItem.Value.Badge(
                            text = text,
                            score = score,
                        )
                    },
                badge2 = listOf(pwnage),
                leading = {
                    IconBox(main = Icons.Outlined.Password)
                },
                onBuildTrailingActions = {
                    this += PasswordMemoryRoute.testPasswordMemoryActionOrNull(
                        password = cipherLoginPassword,
                        navigate = ::navigate,
                    )
                },
            )
            emit(model)

            val reusedPasswords by lazy {
                ciphers
                    .count {
                        it.login?.password == cipherLoginPassword
                    }
            }
            if (
                cipher.isWatchtowerEligible &&
                !cipher.ignores(DWatchtowerAlertType.REUSED_PASSWORD) &&
                reusedPasswords > 1
            ) {
                val reusedPasswordsModel = VaultViewItem.ReusedPassword(
                    id = "login.password.reused",
                    count = reusedPasswords,
                    onClick = onClick {
                        val intent = NavigationIntent.NavigateToRoute(
                            vaultRouteFactory.watchtower(
                                title = translate(Res.string.reused_passwords),
                                subtitle = translate(Res.string.watchtower_header_title),
                                filter = DFilter.ByPasswordValue(cipherLoginPassword),
                                sort = PasswordSort,
                            ),
                        )
                        navigate(intent)
                    },
                )
                emit(reusedPasswordsModel)
            }

            val passwordDate = cipherLogin.passwordRevisionDate
            if (passwordDate != null) {
                // vault_view_password_revision_label
                val b = VaultViewItem.Label(
                    id = "login.password.revision",
                    text = AnnotatedString(
                        translate(
                            Res.string.vault_view_password_revision_label,
                            dateFormatter.formatDateTime(passwordDate),
                        ),
                    ),
                )
                emit(b)
            }
        }
        val cipherLoginTotp = cipherLogin.totp
        if (cipherLoginTotp != null) {
            val sharing = SharingStarted.WhileSubscribed(1000L)
            val localStateFlow = getTotpCode(cipherLoginTotp.token)
                .map { result ->
                    when (result) {
                        is Either.Left -> result
                        is Either.Right -> {
                            val code = result.value
                            // Format the totp code, so it's easier to
                            // read for the user.
                            val codes = code.formatCode2()
                            val dropdown = buildContextItems {
                                section {
                                    this += copy.FlatItemAction(
                                        id = "cipher.totp.copyCode",
                                        title = Res.string.copy_otp_code.wrap(),
                                        value = code.code,
                                    )
                                    this += copy.FlatItemAction(
                                        id = "cipher.totp.copySecret",
                                        leading = iconSmall(Icons.Outlined.ContentCopy, Icons.Outlined.Key),
                                        title = Res.string.copy_otp_secret_code.wrap(),
                                        value = cipherLoginTotp.token.raw,
                                        hidden = true,
                                    ).verify(verify)
                                }
                                section {
                                    this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                                        translator = this@oh,
                                        data = cipherLoginTotp.token.raw,
                                        text = translate(Res.string.barcodetype_copy_otp_secret_code_note),
                                        disallowFormatSelection = true,
                                        navigate = ::navigate,
                                    )
                                    this += createShareAction(
                                        translator = this@oh,
                                        text = code.code,
                                        navigate = ::navigate,
                                    )
                                }
                            }

                            Either.Right(
                                VaultViewItem.Totp.LocalState(
                                    codes = codes,
                                    dropdown = dropdown,
                                ),
                            )
                        }
                    }
                }
                .map { result ->
                    result
                        .getOrElse {
                            VaultViewItem.Totp.LocalState(
                                codes = persistentListOf(),
                                dropdown = persistentListOf(),
                            )
                        }
                }
                .persistingStateIn(sharingScope, sharing)
            val model = VaultViewItem.Totp(
                id = "login.totp",
                elevation = 1.dp,
                title = translate(Res.string.one_time_password),
                shortcut = KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                    isAltPressed = true,
                ),
                copy = copy,
                totp = cipherLoginTotp.token,
                localStateFlow = localStateFlow,
            )
            emit(model)
        } else if (cipherLogin.totpUnsupported != null) {
            // Show the value Keyguard can not generate codes
            // from, so the user knows it is there.
            if (!cipher.ignores(DWatchtowerAlertType.TWO_FA_UNUSABLE)) {
                val info = VaultViewItem.Info(
                    id = "info.totp.unsupported",
                    name = translate(Res.string.item_totp_unsupported_title),
                    message = translate(Res.string.item_totp_unsupported_text),
                )
                emit(info)
            }
            val model = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "login.totp",
                accountId = account.id,
                title = translate(Res.string.one_time_password),
                value = cipherLogin.totpUnsupported,
                verify = verify.takeIf { concealFields },
                visibility = Visibility(
                    concealed = concealFields,
                    hidden = hasCanNotSeePassword,
                    transformUserEvent = visibilityGlobalUserTransform,
                    globalConfig = visibilityGlobalConfig,
                ),
                monospace = true,
                elevated = true,
                badge = VaultViewItem.Value.Badge(
                    text = translate(Res.string.item_totp_unsupported_badge),
                    score = 0.5f,
                ),
                leading = {
                    IconBox(main = Icons.Outlined.KeyguardTwoFa)
                },
            )
            emit(model)
        } else {
            kotlin.run {
                if (
                    cipherLogin.fido2Credentials.isNotEmpty() &&
                    cipherLogin.password.isNullOrEmpty() ||
                    cipher.ignores(DWatchtowerAlertType.TWO_FA_WEBSITE)
                ) {
                    return@run
                }

                val tfa = getTwoFa()
                    .crashlyticsTap()
                    .attempt()
                    .bind()
                    .getOrNull()
                    .orEmpty()

                val isUnsecure = with(tldService) {
                    val equivalentDomains = equivalentDomainsBuilder
                        .getAndCache(cipher.accountId)
                    WatchtowerInactiveTfa.match(
                        cipher = cipher,
                        tfaLibrary = tfa,
                        equivalentDomains = equivalentDomains,
                    ).firstOrNull()
                }
                if (isUnsecure != null) {
                    val model = VaultViewItem.InactiveTotp(
                        id = "error2",
                        chevron = false,
                        onClick = {
                            val route = TwoFaServiceViewDialogRoute(
                                args = TwoFaServiceViewDialogRoute.Args(isUnsecure),
                            )
                            val intent = NavigationIntent.NavigateToRoute(route)
                            navigate(intent)
                        },
                    )
                    emit(model)
                }
            }
        }
        if (
            cipher.login.fido2Credentials.isEmpty() &&
            !cipher.ignores(DWatchtowerAlertType.PASSKEY_WEBSITE)
        ) {
            val passkeyLibrary = getPasskeys()
                .crashlyticsTap()
                .attempt()
                .bind()
                .getOrNull()
                .orEmpty()

            val isUnsecure = with(tldService) {
                val equivalentDomains = equivalentDomainsBuilder
                    .getAndCache(cipher.accountId)
                WatchtowerInactivePasskey.match(
                    cipher = cipher,
                    passkeyLibrary = passkeyLibrary,
                    equivalentDomains = equivalentDomains,
                ).firstOrNull()
            }
            if (isUnsecure != null) {
                val model = VaultViewItem.InactivePasskey(
                    id = "error2.passkeys",
                    info = isUnsecure,
                    onClick = {
                        val route = PasskeysServiceViewDialogRoute(
                            args = PasskeysServiceViewDialogRoute.Args(isUnsecure),
                        )
                        val intent = NavigationIntent.NavigateToRoute(route)
                        navigate(intent)
                    },
                )
                emit(model)
            }
        }
        val fido2Credentials = cipherLogin.fido2Credentials
        if (fido2Credentials.isNotEmpty()) {
            val loginPasskeysItem = VaultViewItem.Section(
                id = "login.passkey.header",
                text = translate(Res.string.passkeys),
            )
            emit(loginPasskeysItem)
            fido2Credentials.forEachIndexed { index, item ->
                val onUse = when (mode) {
                    is AppMode.PickPasskey -> passkeyPickAction(
                        mode = mode,
                        cipher = cipher,
                        credential = item,
                        passkeyTargetCheck = passkeyTargetCheck,
                        granted = elevatedAccessGranted,
                    )

                    else -> null
                }
                val model = VaultViewItem.Passkey(
                    id = "login.passkey.index$index",
                    value = item.userDisplayName
                        .takeIf { !it.isNullOrEmpty() },
                    source = item,
                    onUse = onUse,
                    onClick = {
                        val route = passkeysCredentialViewRouteFactory.create(
                            args = PasskeysCredentialViewRoute.Args(
                                cipherId = cipher.id,
                                credentialId = item.credentialId,
                                model = item,
                            ),
                        )
                        val intent = NavigationIntent.NavigateToRoute(route)
                        navigate(intent)
                    },
                )
                emit(model)
            }
        }
    }

    val cipherIdentity = cipher.identity
    if (cipherIdentity != null) {
        val identityItem = kotlin.run {
            val actions = mutableListOf<FlatItemAction>()
            if (cipherIdentity.phone != null) {
                actions += FlatItemAction(
                    id = "cipher.identity.callPhone",
                    icon = Icons.Outlined.Call,
                    title = Res.string.vault_view_call_phone_action.wrap(),
                    onClick = {
                        val intent = NavigationIntent.NavigateToPhone(
                            phoneNumber = cipherIdentity.phone,
                        )
                        navigate(intent)
                    },
                )
                actions += FlatItemAction(
                    id = "cipher.identity.textPhone",
                    icon = Icons.Outlined.Textsms,
                    title = Res.string.vault_view_text_phone_action.wrap(),
                    onClick = {
                        val intent = NavigationIntent.NavigateToSms(
                            phoneNumber = cipherIdentity.phone,
                        )
                        navigate(intent)
                    },
                )
            }
            if (cipherIdentity.email != null) {
                actions += FlatItemAction(
                    id = "cipher.identity.email",
                    icon = Icons.Outlined.Email,
                    title = Res.string.vault_view_email_action.wrap(),
                    onClick = {
                        val intent = NavigationIntent.NavigateToEmail(
                            email = cipherIdentity.email,
                        )
                        navigate(intent)
                    },
                )
            }
            if (
                cipherIdentity.address1 != null ||
                cipherIdentity.address2 != null ||
                cipherIdentity.address3 != null ||
                cipherIdentity.city != null ||
                cipherIdentity.state != null ||
                cipherIdentity.postalCode != null ||
                cipherIdentity.country != null
            ) {
                actions += FlatItemAction(
                    id = "cipher.identity.navigate",
                    icon = Icons.Outlined.Directions,
                    title = Res.string.vault_view_navigate_action.wrap(),
                    onClick = {
                        val intent = NavigationIntent.NavigateToMaps(
                            address1 = cipherIdentity.address1,
                            address2 = cipherIdentity.address2,
                            address3 = cipherIdentity.address3,
                            city = cipherIdentity.city,
                            state = cipherIdentity.state,
                            postalCode = cipherIdentity.postalCode,
                            country = cipherIdentity.country,
                        )
                        navigate(intent)
                    },
                )
            }

            VaultViewItem.Identity(
                id = "identity",
                data = cipherIdentity,
                actions = actions,
            )
        }
        emit(identityItem)

        suspend fun yieldContactField(
            key: String,
            value: String?,
            title: String? = null,
            username: Boolean = false,
        ) {
            if (value == null) {
                return
            }

            val contactFieldItem = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "identity.contact.$key",
                accountId = account.id,
                title = title,
                value = value,
                monospace = false,
                elevated = true,
                username = username,
            )
            emit(contactFieldItem)
        }

        if (
            cipherIdentity.phone != null ||
            cipherIdentity.email != null ||
            cipherIdentity.username != null
        ) {
            val contactHeaderItem = VaultViewItem.Section(
                id = "identity.contact.header",
                text = translate(Res.string.contact_info),
            )
            emit(contactHeaderItem)
        }

        yieldContactField("phone", cipherIdentity.phone, translate(Res.string.phone_number))
        yieldContactField("email", cipherIdentity.email, translate(Res.string.email))
        yieldContactField(
            "username",
            value = cipherIdentity.username,
            title = translate(Res.string.username),
            username = true,
        )

        suspend fun yieldMiscField(
            key: String,
            value: String?,
            title: String? = null,
            conceal: Boolean = false,
        ) {
            if (value == null) {
                return
            }

            val miscFieldItem = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "identity.misc.$key",
                accountId = account.id,
                title = title,
                value = value,
                visibility = Visibility(
                    concealed = conceal,
                    transformUserEvent = visibilityGlobalUserTransform,
                    globalConfig = visibilityGlobalConfig,
                ),
                monospace = false,
                elevated = false,
            )
            emit(miscFieldItem)
        }

        if (
            cipherIdentity.company != null ||
            cipherIdentity.ssn != null ||
            cipherIdentity.passportNumber != null ||
            cipherIdentity.licenseNumber != null
        ) {
            val miscHeaderItem = VaultViewItem.Section(
                id = "identity.misc.header",
                text = translate(Res.string.misc),
            )
            emit(miscHeaderItem)
        }

        yieldMiscField("company", cipherIdentity.company, translate(Res.string.company))
        yieldMiscField(
            "ssn",
            cipherIdentity.ssn,
            title = translate(Res.string.ssn),
            conceal = concealFields,
        )
        yieldMiscField(
            "passportNumber",
            cipherIdentity.passportNumber,
            title = translate(Res.string.passport_number),
            conceal = concealFields,
        )
        yieldMiscField(
            "licenseNumber",
            cipherIdentity.licenseNumber,
            title = translate(Res.string.license_number),
            conceal = concealFields,
        )

        suspend fun yieldAddressField(
            key: String,
            value: String?,
            title: String? = null,
        ) {
            if (value == null) {
                return
            }

            val addressFieldModel = create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "identity.address.$key",
                accountId = account.id,
                title = title,
                value = value,
                monospace = false,
                elevated = false,
            )
            emit(addressFieldModel)
        }

        if (
            cipherIdentity.address1 != null ||
            cipherIdentity.address2 != null ||
            cipherIdentity.address3 != null ||
            cipherIdentity.city != null ||
            cipherIdentity.state != null ||
            cipherIdentity.postalCode != null ||
            cipherIdentity.country != null
        ) {
            val addressSectionModel = VaultViewItem.Section(
                id = "identity.address.header",
                text = translate(Res.string.address),
            )
            emit(addressSectionModel)
        }

        yieldAddressField("address1", cipherIdentity.address1)
        yieldAddressField("address2", cipherIdentity.address2)
        yieldAddressField("address3", cipherIdentity.address3)
        yieldAddressField("city", cipherIdentity.city, translate(Res.string.city))
        yieldAddressField("state", cipherIdentity.state, translate(Res.string.state))
        yieldAddressField(
            "postalCode",
            cipherIdentity.postalCode,
            translate(Res.string.postal_code),
        )
        yieldAddressField("country", cipherIdentity.country, translate(Res.string.country))
    }

    if (cipher.type == DSecret.Type.SecureNote && cipher.notes.isNotEmpty()) {
        val content = VaultViewItem.Note.Content.of(
            parser = markdownParser,
            markdown = markdown,
            text = cipher.notes,
        )
        val note = VaultViewItem.Note(
            id = "note.text",
            content = content,
            visibility = Visibility(
                concealed = verify != null,
                transformUserEvent = visibilityGlobalUserTransform,
                globalConfig = visibilityGlobalConfig,
            ),
        )
        emit(note)
    }

    val linkedApps = cipherUris
        .filter { holder ->
            holder
                .info
                .any { info ->
                    info is LinkInfoPlatform.Android ||
                            info is LinkInfoPlatform.IOS
                }
        }
    if (linkedApps.isNotEmpty()) {
        val sectionText = if (linkedApps.size > 1) {
            translate(Res.string.linked_apps)
        } else translate(Res.string.linked_app)
        val section = VaultViewItem.Section(
            id = "link.app",
            text = sectionText,
        )
        emit(section)
        // items
        linkedApps
            .mapIndexed { index, holder ->
                val id = "link.app.$index"
                val item = createUriItem(
                    sharingScope = sharingScope,
                    canEdit = canEdit,
                    contentColor = contentColor,
                    disabledContentColor = disabledContentColor,
                    appIcons = appIcons,
                    websiteIcons = websiteIcons,
                    cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
                    cipherUnsecureUrlAutoFix = cipherUnsecureUrlAutoFix,
                    getJustDeleteMeByUrl = getJustDeleteMeByUrl,
                    getJustGetMyDataByUrl = getJustGetMyDataByUrl,
                    iosAppAppStoreParser = iosAppAppStoreParser,
                    androidAppGooglePlayParser = androidAppGooglePlayParser,
                    androidAppFDroidParser = androidAppFDroidParser,
                    executeCommand = executeCommand,
                    holder = holder,
                    id = id,
                    accountId = account.accountId(),
                    cipher = cipher,
                    copy = copy,
                )
                item
            }
            .forEach { item ->
                emit(item)
            }
    }

    val linkedWebsites = cipherUris
        .filter { holder ->
            holder
                .info
                .any { info ->
                    info is LinkInfoPlatform.Web ||
                            info is LinkInfoPlatform.Other
                }
        }
    if (linkedWebsites.isNotEmpty()) {
        val sectionText = if (linkedWebsites.size > 1) {
            translate(Res.string.linked_uris)
        } else translate(Res.string.linked_uri)
        val section = VaultViewItem.Section(
            id = "link.website",
            text = sectionText,
        )
        emit(section)
        // items
        linkedWebsites
            .mapIndexed { index, holder ->
                val id = "link.website.$index"
                val item = createUriItem(
                    sharingScope = sharingScope,
                    canEdit = canEdit,
                    contentColor = contentColor,
                    disabledContentColor = disabledContentColor,
                    appIcons = appIcons,
                    websiteIcons = websiteIcons,
                    cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
                    cipherUnsecureUrlAutoFix = cipherUnsecureUrlAutoFix,
                    getJustDeleteMeByUrl = getJustDeleteMeByUrl,
                    getJustGetMyDataByUrl = getJustGetMyDataByUrl,
                    iosAppAppStoreParser = iosAppAppStoreParser,
                    androidAppGooglePlayParser = androidAppGooglePlayParser,
                    androidAppFDroidParser = androidAppFDroidParser,
                    executeCommand = executeCommand,
                    holder = holder,
                    id = id,
                    accountId = account.accountId(),
                    cipher = cipher,
                    copy = copy,
                )
                item
            }
            .forEach { item ->
                emit(item)
            }
    }
    emitAll(
        cipherFieldItems(
            canEdit = canEdit,
            contentColor = contentColor,
            disabledContentColor = disabledContentColor,
            cryptoGenerator = cryptoGenerator,
            cipherFieldSwitchToggle = cipherFieldSwitchToggle,
            concealFields = concealFields,
            copy = copy,
            sshBookmarkConnectableUrlsIo = sshBookmarkConnectableUrlsIo,
            visibilityGlobalConfig = visibilityGlobalConfig,
            visibilityGlobalUserTransform = visibilityGlobalUserTransform,
            account = account,
            cipher = cipher,
            verify = verify,
        ),
    )
    emitAll(
        cipherRelationItems(
            cipherRelations = cipherRelations,
            vaultViewRouteFactory = vaultViewRouteFactory,
            appIcons = appIcons,
            websiteIcons = websiteIcons,
        ),
    )
    if (cipher.type != DSecret.Type.SecureNote && cipher.notes.isNotEmpty()) {
        val section = VaultViewItem.Section(
            id = "note",
            text = translate(Res.string.notes),
        )
        emit(section)
        val content = VaultViewItem.Note.Content.of(
            parser = markdownParser,
            markdown = markdown,
            text = cipher.notes,
        )
        val note = VaultViewItem.Note(
            id = "note.text",
            content = content,
            visibility = Visibility(
                concealed = verify != null,
                transformUserEvent = visibilityGlobalUserTransform,
                globalConfig = visibilityGlobalConfig,
            ),
        )
        emit(note)
    }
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
                        vaultViewRouteFactory = vaultViewRouteFactory,
                        sharingScope = sharingScope,
                        attachment = attachment,
                        launchViewCipherData = null,
                        downloadManager = downloadManager,
                        canPreviewAttachment = canPreviewAttachment,
                        attachmentPreviewRouteFactory = attachmentPreviewRouteFactory,
                        downloadIo = downloadIo,
                        removeIo = removeIo,
                        verify = verify,
                        offline = attachmentOffline,
                        offlineAll = attachmentOfflineAll,
                    )
                    val dragFileName = dragOutFileName(actualItem.name)
                    val wrapperItem = VaultViewItem.Attachment(
                        id = actualItem.key,
                        item = actualItem,
                        drag = if (prepareAttachmentDrag.canPrepare(attachment.size)) DragOutSource(
                            scope = sharingScope,
                            label = dragFileName,
                            // A re-prompt dialog cannot appear while a native drag is in flight.
                            promisedFileName = dragFileName.takeIf { verify == null },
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
                                var authorized = verify == null
                                verify?.invoke { authorized = true }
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
                        sharingScope = sharingScope,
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

    if (cipher.tags.isNotEmpty()) {
        val sectionText = if (cipher.tags.size > 1) {
            translate(Res.string.tags)
        } else translate(Res.string.tag)
        val section = VaultViewItem.Section(
            id = "tags",
            text = sectionText,
        )
        emit(section)

        val f = VaultViewItem.Tags(
            id = "tag.0",
            tags = cipher.tags,
            onClick = { tag ->
                action {
                    val route = vaultRouteFactory.by(
                        tag = tag,
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                }
            },
        )
        emit(f)
    }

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
                            val route = vaultRouteFactory.by(
                                folder = it.folder,
                            )
                            val intent = NavigationIntent.NavigateToRoute(route)
                            navigate(intent)
                        },
                    )
                },
            onClick = onClick {
                val route = vaultRouteFactory.by(
                    folder = folder.folder,
                )
                val intent = NavigationIntent.NavigateToRoute(route)
                navigate(intent)
            },
        )
        emit(f)
    }

    if (collections.isNotEmpty()) {
        val section = VaultViewItem.Section(
            id = "collection",
            text =
                if (collections.size == 1) {
                    translate(Res.string.collection)
                } else {
                    translate(Res.string.collections)
                },
        )
        emit(section)
        collections.forEach { collection ->
            val f = VaultViewItem.Collection(
                id = "collection.${collection.id}",
                title = collection.name,
                onClick = onClick {
                    val route = vaultRouteFactory.by(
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
        text = if (account.username != null) {
            annotate(
                Res.string.vault_view_saved_to_label,
                account.username to SpanStyle(
                    color = contentColor,
                ),
                account.host to SpanStyle(
                    color = contentColor,
                ),
            )
        } else {
            annotate(
                Res.string.vault_view_saved_to_account_name_label,
                account.host to SpanStyle(
                    color = contentColor,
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
                    dateFormatter.formatDateTime(createdDate),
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
                dateFormatter.formatDateTime(cipher.revisionDate),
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
                    dateFormatter.formatDateTime(archivedDate),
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
                    dateFormatter.formatDateTime(deletedDate),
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
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "debug.local_id",
            accountId = account.id,
            title = "Local ID",
            value = cipher.id,
        )
        emit(localId)
        val remoteId = create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "debug.remote_id",
            accountId = account.id,
            title = "Remote ID",
            value = cipher.service.remote?.id.orEmpty(),
        )
        emit(remoteId)
        val remoteRevDate = create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "debug.remote_rev_date",
            accountId = account.id,
            title = "Remote revision date",
            value = cipher.service.remote?.revisionDate
                ?.let { date ->
                    dateFormatter.formatDateTime(date)
                }
                .orEmpty(),
        )
        emit(remoteRevDate)
    }
}

/** The variables of an environment. Kept apart, as the item flow is near the JVM method size limit. */
@Suppress("LongParameterList", "LongMethod")
private fun RememberStateFlowScope.environmentItems(
    cipher: DSecret,
    ciphers: List<DSecret>,
    collections: List<DCollection>,
    account: DAccount,
    copy: CopyText,
    cryptoGenerator: CryptoGenerator,
    verify: ((() -> Unit) -> Unit)?,
    hasCanNotSeePassword: Boolean,
    visibilityGlobalConfig: Visibility.Global,
    visibilityGlobalUserTransform: (Boolean, (Boolean) -> Unit) -> Unit,
    vaultViewRouteFactory: VaultViewRouteFactory,
    mountsSection: EnvironmentMountsSection,
    appIcons: Boolean,
    websiteIcons: Boolean,
) = flow<VaultViewItem> {
    if (cipher.environment.editableDefinition() == null) {
        emit(
            VaultViewItem.Info(
                id = "environment.unsupported",
                name = translate(Res.string.cipher_type_environment),
                message = translate(Res.string.environments_error_unsupported_format),
            ),
        )
    }
    val variables = (cipher.environment as? EnvironmentPayload.Decoded)?.definition?.variables.orEmpty()
    if (variables.isNotEmpty()) {
        val section = VaultViewItem.Section(
            id = "environment",
            text = translate(Res.string.environments_variables),
        )
        emit(section)
    }
    val unsetText = translate(Res.string.environments_unset)
    val referenceTargets = environmentReferenceTargets(
        environment = cipher,
        ciphers = ciphers,
    )
    // The value of an item that asks for the master password
    // stays behind that item, so it is never shown here.
    val referenceLookup = environmentReferenceLookup(
        targets = referenceTargets,
        collections = collections,
        denyReprompt = true,
    )
    val visibility = Visibility(
        concealed = true,
        hidden = hasCanNotSeePassword,
        transformUserEvent = visibilityGlobalUserTransform,
        globalConfig = visibilityGlobalConfig,
    )
    variables.forEachIndexed { index, variable ->
        val source = variable.source
        val reference = if (source is EnvironmentValueSource.Reference) {
            createEnvironmentReference(
                reference = source,
                target = referenceTargets[source.cipherId],
                appIcons = appIcons,
                websiteIcons = websiteIcons,
                vaultViewRouteFactory = vaultViewRouteFactory,
            )
        } else {
            null
        }
        val value = when (source) {
            is EnvironmentValueSource.Reference ->
                (referenceLookup.resolve(source) as? EnvironmentReferenceResolution.Value)
                    ?.value
                    ?.takeUnless { hasCanNotSeePassword }

            is EnvironmentValueSource.Literal -> source.value
            else -> null
        }
        val item = when {
            value != null -> create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "environment.$index",
                accountId = account.id,
                title = variable.name,
                value = value,
                verify = verify,
                monospace = true,
                visibility = visibility,
                reference = reference,
            )

            // A withheld value can not be revealed or copied, the
            // reference leads to the item that holds it.
            reference != null -> VaultViewItem.Value(
                id = "environment.$index",
                title = variable.name,
                value = "",
                monospace = true,
                visibility = Visibility(
                    concealed = true,
                    hidden = true,
                ),
                reference = reference,
            )

            // Variables without a value have nothing to copy, so
            // they only list the name, grouped with the others.
            else -> VaultViewItem.Value(
                id = "environment.$index",
                title = null,
                value = variable.name,
                monospace = true,
                badge = VaultViewItem.Value.Badge(
                    text = unsetText,
                    score = 0.5f,
                ).takeIf { source == EnvironmentValueSource.Unset },
            )
        }
        emit(item)
    }

    emitAll(
        environmentMountItems(
            copy = copy,
            mountsSection = mountsSection,
        ),
    )
}

/** The enabled local .env files of this device, with their delivery status. */
private data class EnvironmentMountsSection(
    val mounts: List<EnvironmentMount>,
    val statuses: Map<String, EnvironmentMountStatus>,
    val onDisable: (EnvironmentMount) -> Unit,
)

/** The local .env files that deliver this environment. */
private fun RememberStateFlowScope.environmentMountItems(
    copy: CopyText,
    mountsSection: EnvironmentMountsSection,
) = flow<VaultViewItem> {
    val mounts = mountsSection.mounts
    if (mounts.isEmpty()) {
        return@flow
    }
    val section = VaultViewItem.Section(
        id = "environment.mounts",
        text = translate(Res.string.environments_mounts),
    )
    emit(section)
    mounts.forEach { mount ->
        val status = mountsSection.statuses[mount.id] ?: EnvironmentMountStatus.Pending
        val item = VaultViewItem.Value(
            id = "environment.mount.${mount.id}",
            title = null,
            value = mount.path,
            monospace = true,
            leading = icon<RowScope>(Icons.Outlined.Description),
            badge = VaultViewItem.Value.Badge(
                text = translate(status.titleH()),
                score = when (status) {
                    EnvironmentMountStatus.Pending -> 0.5f
                    EnvironmentMountStatus.Ready -> 1f
                    EnvironmentMountStatus.Error -> 0f
                },
            ),
            // The view already shows the environment, so
            // there is no action to open it.
            dropdown = createEnvironmentMountDropdown(
                mount = mount,
                copier = copy,
                onOpen = null,
                onDisable = mountsSection.onDisable,
            ),
        )
        emit(item)
    }
}

/** The item and the field a variable reads its value from. */
private suspend fun RememberStateFlowScope.createEnvironmentReference(
    reference: EnvironmentValueSource.Reference,
    target: DSecret?,
    appIcons: Boolean,
    websiteIcons: Boolean,
    vaultViewRouteFactory: VaultViewRouteFactory,
): VaultViewItem.Value.Reference {
    val field = when (val field = reference.field) {
        EnvironmentFieldReference.Password -> translate(Res.string.password)
        is EnvironmentFieldReference.Custom -> field.name
    }
    return VaultViewItem.Value.Reference(
        item = target?.toVaultItemPresentation(
            appIcons = appIcons,
            websiteIcons = websiteIcons,
        ),
        field = field,
        onClick = if (target != null) {
            // lambda
            {
                val route = vaultViewRouteFactory.create(
                    itemId = target.id,
                    accountId = target.accountId,
                )
                navigate(NavigationIntent.NavigateToRoute(route))
            }
        } else {
            null
        },
    )
}

/** The SSH bookmarks of an SSH key, then the custom fields. */
private fun RememberStateFlowScope.cipherFieldItems(
    canEdit: Boolean,
    contentColor: Color,
    disabledContentColor: Color,
    cryptoGenerator: CryptoGenerator,
    cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    concealFields: Boolean,
    copy: CopyText,
    sshBookmarkConnectableUrlsIo: IO<Set<String>>,
    visibilityGlobalConfig: Visibility.Global,
    visibilityGlobalUserTransform: (Boolean, (Boolean) -> Unit) -> Unit,
    account: DAccount,
    cipher: DSecret,
    verify: ((() -> Unit) -> Unit)?,
) = flow<VaultViewItem> {
    val bookmarks = cipher.sshKey?.bookmarks.orEmpty()
    if (bookmarks.isNotEmpty()) {
        val sectionText = if (bookmarks.size > 1) {
            translate(Res.string.ssh_bookmarks)
        } else translate(Res.string.ssh_bookmark)
        val section = VaultViewItem.Section(
            id = "ssh.bookmark",
            text = sectionText,
        )
        emit(section)
        // items
        val connectableUrls = sshBookmarkConnectableUrlsIo
            .attempt().bind().getOrNull().orEmpty()
        bookmarks.forEachIndexed { index, bookmark ->
            val item = createSshBookmarkItem(
                id = "ssh.bookmark.$index",
                value = bookmark.url,
                disabledContentColor = disabledContentColor,
                connectableUrls = connectableUrls,
                copy = copy,
            )
            emit(item)
        }
    }
    val customFields = cipher.fields
    if (customFields.isNotEmpty()) {
        val sectionText = if (customFields.size > 1) {
            translate(Res.string.custom_fields)
        } else translate(Res.string.custom_field)
        val section = VaultViewItem.Section(
            id = "custom",
            text = sectionText,
        )
        emit(section)
        // items
        customFields.forEachIndexed { index, field ->
            val item = createCustomFieldItem(
                canEdit = canEdit,
                contentColor = contentColor,
                cryptoGenerator = cryptoGenerator,
                cipherFieldSwitchToggle = cipherFieldSwitchToggle,
                concealFields = concealFields,
                copy = copy,
                visibilityGlobalConfig = visibilityGlobalConfig,
                visibilityGlobalUserTransform = visibilityGlobalUserTransform,
                account = account,
                cipher = cipher,
                verify = verify,
                index = index,
                field = field,
            )
            emit(item)
        }
    }
}

private suspend fun RememberStateFlowScope.createCustomFieldItem(
    canEdit: Boolean,
    contentColor: Color,
    cryptoGenerator: CryptoGenerator,
    cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    concealFields: Boolean,
    copy: CopyText,
    visibilityGlobalConfig: Visibility.Global,
    visibilityGlobalUserTransform: (Boolean, (Boolean) -> Unit) -> Unit,
    account: DAccount,
    cipher: DSecret,
    verify: ((() -> Unit) -> Unit)?,
    index: Int,
    field: DSecret.Field,
): VaultViewItem {
    val id = "custom.$index"
    return when (field.type) {
        DSecret.Field.Type.Boolean -> createBooleanFieldItem(
            canEdit = canEdit,
            cipherFieldSwitchToggle = cipherFieldSwitchToggle,
            cipher = cipher,
            id = id,
            index = index,
            field = field,
        )

        DSecret.Field.Type.Linked -> VaultViewItem.Label(
            id = id,
            text = annotate(
                field.linkedId.linkedFieldTitle(),
                field.name.orEmpty() to SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    color = contentColor,
                ),
            ),
        )

        DSecret.Field.Type.Text,
        DSecret.Field.Type.Hidden,
        -> {
            val concealed = field.type == DSecret.Field.Type.Hidden && concealFields
            create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = id,
                accountId = account.id,
                title = field.name.orEmpty(),
                value = field.value.orEmpty(),
                verify = verify.takeIf { concealed },
                visibility = Visibility(
                    concealed = concealed,
                    transformUserEvent = visibilityGlobalUserTransform,
                    globalConfig = visibilityGlobalConfig,
                ),
            )
        }
    }
}

private fun RememberStateFlowScope.createBooleanFieldItem(
    canEdit: Boolean,
    cipherFieldSwitchToggle: CipherFieldSwitchToggle,
    cipher: DSecret,
    id: String,
    index: Int,
    field: DSecret.Field,
): VaultViewItem.Switch {
    fun createAction(
        value: Boolean,
    ) = FlatItemAction(
        id = "cipher.field.$index.toggleBoolean",
        title = TextHolder.Res(Res.string.custom_field_toggle_boolean_value),
        trailing = {
            SwitchExpressive(
                checked = !value,
                onCheckedChange = null,
                enabled = canEdit,
            )
        },
        onClick = if (canEdit) {
            // lambda
            {
                val request = mapOf(
                    cipher.id to listOf(
                        CipherFieldSwitchToggleRequest(
                            fieldIndex = index,
                            fieldName = field.name,
                            value = value,
                        ),
                    ),
                )
                cipherFieldSwitchToggle(request)
                    .launchIn(appScope)
            }
        } else {
            null
        },
    )

    val value = field.value?.toBooleanStrictOrNull() ?: false
    val actions = listOf(
        createAction(!value),
    )
    return VaultViewItem.Switch(
        id = id,
        title = field.name.orEmpty(),
        value = value,
        dropdown = actions,
    )
}

@Suppress("CyclomaticComplexMethod") // One branch per linked field.
private fun DSecret.Field.LinkedId?.linkedFieldTitle(): StringResource = when (this) {
    DSecret.Field.LinkedId.Login_Username -> Res.string.field_linked_to_username
    DSecret.Field.LinkedId.Login_Password -> Res.string.field_linked_to_password
    DSecret.Field.LinkedId.Card_CardholderName -> Res.string.field_linked_to_card_cardholdername
    DSecret.Field.LinkedId.Card_ExpMonth -> Res.string.field_linked_to_card_expmonth
    DSecret.Field.LinkedId.Card_ExpYear -> Res.string.field_linked_to_card_expyear
    DSecret.Field.LinkedId.Card_Code -> Res.string.field_linked_to_card_code
    DSecret.Field.LinkedId.Card_Brand -> Res.string.field_linked_to_card_brand
    DSecret.Field.LinkedId.Card_Number -> Res.string.field_linked_to_card_number
    DSecret.Field.LinkedId.Identity_Title -> Res.string.field_linked_to_identity_title
    DSecret.Field.LinkedId.Identity_MiddleName -> Res.string.field_linked_to_identity_middlename
    DSecret.Field.LinkedId.Identity_Address1 -> Res.string.field_linked_to_identity_address1
    DSecret.Field.LinkedId.Identity_Address2 -> Res.string.field_linked_to_identity_address2
    DSecret.Field.LinkedId.Identity_Address3 -> Res.string.field_linked_to_identity_address3
    DSecret.Field.LinkedId.Identity_City -> Res.string.field_linked_to_identity_city
    DSecret.Field.LinkedId.Identity_State -> Res.string.field_linked_to_identity_state
    DSecret.Field.LinkedId.Identity_PostalCode -> Res.string.field_linked_to_identity_postalcode
    DSecret.Field.LinkedId.Identity_Country -> Res.string.field_linked_to_identity_country
    DSecret.Field.LinkedId.Identity_Company -> Res.string.field_linked_to_identity_company
    DSecret.Field.LinkedId.Identity_Email -> Res.string.field_linked_to_identity_email
    DSecret.Field.LinkedId.Identity_Phone -> Res.string.field_linked_to_identity_phone
    DSecret.Field.LinkedId.Identity_Ssn -> Res.string.field_linked_to_identity_ssn
    DSecret.Field.LinkedId.Identity_Username -> Res.string.field_linked_to_identity_username
    DSecret.Field.LinkedId.Identity_PassportNumber -> Res.string.field_linked_to_identity_passportnumber
    DSecret.Field.LinkedId.Identity_LicenseNumber -> Res.string.field_linked_to_identity_licensenumber
    DSecret.Field.LinkedId.Identity_FirstName -> Res.string.field_linked_to_identity_firstname
    DSecret.Field.LinkedId.Identity_LastName -> Res.string.field_linked_to_identity_lastname
    DSecret.Field.LinkedId.Identity_FullName -> Res.string.field_linked_to_identity_fullname
    null -> Res.string.field_linked_to_unknown_field
}

private fun RememberStateFlowScope.cipherRelationItems(
    cipherRelations: CipherRelations,
    vaultViewRouteFactory: VaultViewRouteFactory,
    appIcons: Boolean,
    websiteIcons: Boolean,
) = flow<VaultViewItem> {
    if (cipherRelations.outgoingTargets.isNotEmpty()) {
        emit(
            VaultViewItem.Section(
                id = "cipher_links.outgoing",
                text = translate(Res.string.cipher_links_outgoing_title),
            ),
        )
        cipherRelations.outgoingTargets.forEachIndexed { index, target ->
            val presentation = target
                ?.toVaultItemPresentation(
                    appIcons = appIcons,
                    websiteIcons = websiteIcons,
                )
                ?: return@forEachIndexed
            emit(
                VaultViewItem.Link(
                    id = "cipher_links.outgoing.$index",
                    presentation = presentation,
                    onClick = {
                        val route = vaultViewRouteFactory.create(
                            itemId = target.id,
                            accountId = target.accountId,
                        )
                        navigate(NavigationIntent.NavigateToRoute(route))
                    },
                ),
            )
        }
    }
    if (cipherRelations.incomingSources.isNotEmpty()) {
        emit(
            VaultViewItem.Section(
                id = "cipher_links.incoming",
                text = translate(Res.string.cipher_links_incoming_title),
            ),
        )
        cipherRelations.incomingSources.forEach { source ->
            val presentation = source.toVaultItemPresentation(
                appIcons = appIcons,
                websiteIcons = websiteIcons,
            )
            emit(
                VaultViewItem.Link(
                    id = "cipher_links.incoming.${source.id}",
                    presentation = presentation,
                    onClick = {
                        val route = vaultViewRouteFactory.create(
                            itemId = source.id,
                            accountId = source.accountId,
                        )
                        navigate(NavigationIntent.NavigateToRoute(route))
                    },
                ),
            )
        }
    }
}

private suspend fun RememberStateFlowScope.createUriItem(
    sharingScope: CoroutineScope,
    canEdit: Boolean,
    contentColor: Color,
    disabledContentColor: Color,
    appIcons: Boolean,
    websiteIcons: Boolean,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    cipherUnsecureUrlAutoFix: CipherUnsecureUrlAutoFix,
    getJustDeleteMeByUrl: GetJustDeleteMeByUrl,
    getJustGetMyDataByUrl: GetJustGetMyDataByUrl,
    iosAppAppStoreParser: IosAppAppStoreParser,
    androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    androidAppFDroidParser: AndroidAppFDroidParser,
    executeCommand: ExecuteCommand,
    holder: Holder,
    id: String,
    accountId: String,
    cipher: DSecret,
    copy: CopyText,
): VaultViewItem.Uri {
    val cipherId = cipher.id
    val overrides = holder
        .overrides
        .map { data ->
            val title = data.override.name
            data.contentOrException.fold(
                ifLeft = { e ->
                    val parsedMessage = getErrorReadableMessage(
                        e,
                        translator = this,
                    )
                    val dropdown = buildContextItems {
                        this += ContextItem.Custom {
                            Column(
                                modifier = Modifier
                                    .padding(
                                        horizontal = Dimens.horizontalPadding,
                                        vertical = 8.dp,
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                                Spacer(
                                    modifier = Modifier
                                        .height(12.dp),
                                )
                                Text(
                                    text = stringResource(Res.string.error_failed_format_placeholder),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = parsedMessage.title,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = LocalContentColor.current
                                        .combineAlpha(MediumEmphasisAlpha),
                                )
                            }
                        }
                    }
                    VaultViewItem.Uri.Override(
                        title = title,
                        text = parsedMessage.title,
                        error = true,
                        dropdown = dropdown,
                    )
                },
                ifRight = { content ->
                    val text = content.uri
                    val dropdown = createUriItemContextItems(
                        canEdit = false,
                        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
                        cipherUnsecureUrlAutoFix = cipherUnsecureUrlAutoFix,
                        getJustDeleteMeByUrl = getJustDeleteMeByUrl,
                        getJustGetMyDataByUrl = getJustGetMyDataByUrl,
                        iosAppAppStoreParser = iosAppAppStoreParser,
                        androidAppGooglePlayParser = androidAppGooglePlayParser,
                        androidAppFDroidParser = androidAppFDroidParser,
                        executeCommand = executeCommand,
                        uri = content.uri,
                        info = content.info,
                        cipherId = cipherId,
                        copy = copy,
                    )
                    VaultViewItem.Uri.Override(
                        title = title,
                        text = text,
                        error = false,
                        dropdown = dropdown,
                    )
                },
            )
        }

    val uri = holder.uri

    val matchTypeTitle = holder.uri.match
        ?.titleH()
        ?.let {
            translate(it)
        }

    val dropdown = createUriItemContextItems(
        canEdit = canEdit,
        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
        cipherUnsecureUrlAutoFix = cipherUnsecureUrlAutoFix,
        getJustDeleteMeByUrl = getJustDeleteMeByUrl,
        getJustGetMyDataByUrl = getJustGetMyDataByUrl,
        iosAppAppStoreParser = iosAppAppStoreParser,
        androidAppGooglePlayParser = androidAppGooglePlayParser,
        androidAppFDroidParser = androidAppFDroidParser,
        executeCommand = executeCommand,
        uri = holder.uri.uri,
        info = holder.info,
        cipherId = cipherId,
        copy = copy,
    )

    // A store icon is both an app icon and a download from a website.
    val storeIcons = appIcons && websiteIcons
    val platformMarker = holder.info
        .firstOrNull { it is LinkInfoPlatform } as LinkInfoPlatform?
    when (platformMarker) {
        is LinkInfoPlatform.Android -> {
            val androidMarker = holder.info
                .firstOrNull { it is LinkInfoAndroid } as LinkInfoAndroid?
            when (androidMarker) {
                is LinkInfoAndroid.Installed -> {
                    return VaultViewItem.Uri(
                        id = id,
                        icon = {
                            Image(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape),
                                painter = androidMarker.icon,
                                contentDescription = null,
                            )
                        },
                        title = AnnotatedString(androidMarker.label),
                        iconSource = VaultUriIcon.AndroidApp(platformMarker.packageName, storeIcons),
                        matchTypeTitle = matchTypeTitle,
                        dropdown = dropdown,
                        overrides = overrides,
                    )
                }

                else -> {
                    return VaultViewItem.Uri(
                        id = id,
                        icon = {
                            Icon(
                                imageVector = Icons.Outlined.Android,
                                contentDescription = null,
                            )
                        },
                        title = AnnotatedString(platformMarker.packageName),
                        iconSource = VaultUriIcon.AndroidApp(platformMarker.packageName, storeIcons),
                        matchTypeTitle = matchTypeTitle,
                        dropdown = dropdown,
                        overrides = overrides,
                    )
                }
            }
        }

        is LinkInfoPlatform.IOS -> {
            return VaultViewItem.Uri(
                id = id,
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.PhoneIphone,
                        contentDescription = null,
                    )
                },
                title = AnnotatedString(platformMarker.bundleId),
                iconSource = VaultUriIcon.IosApp(platformMarker.bundleId, storeIcons),
                matchTypeTitle = matchTypeTitle,
                dropdown = dropdown,
                overrides = overrides,
            )
        }

        is LinkInfoPlatform.Web -> {
            val url = platformMarker.url.toString()

            val isUnsecure = cipherUnsecureUrlCheck(holder.uri.uri) &&
                    !cipher.ignores(DWatchtowerAlertType.UNSECURE_WEBSITE)
            val faviconUrl = FaviconUrl(
                serverId = accountId,
                url = url,
            ).takeIf { websiteIcons }
            val warningTitle = translate(Res.string.uri_unsecure)
                .takeIf { isUnsecure }
            return VaultViewItem.Uri(
                id = id,
                icon = {
                    FaviconIcon(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape),
                        imageModel = { faviconUrl },
                    )
                },
                title = buildAnnotatedString {
                    append(url)

                    val host = platformMarker.url.host
                    val hostIndex = url.indexOf(host)
                    if (hostIndex != -1) {
                        addStyle(
                            style = SpanStyle(
                                color = disabledContentColor,
                            ),
                            start = 0,
                            end = hostIndex,
                        )
                        addStyle(
                            style = SpanStyle(
                                color = disabledContentColor,
                            ),
                            start = hostIndex + host.length,
                            end = url.length,
                        )
                    }
                },
                warningTitle = warningTitle,
                iconSource = VaultUriIcon.Website(FaviconUrl(serverId = accountId, url = url), websiteIcons),
                matchTypeTitle = matchTypeTitle,
                dropdown = dropdown,
                overrides = overrides,
                drag = draggableUrl(platformMarker.url, holder.uri.match)
                    ?.let { DragOutSource.url(sharingScope, it, onError = ::message) },
            )
        }

        else -> {
            val canLuanch = holder.info
                .firstNotNullOfOrNull { it as? LinkInfoLaunch.Allow }
            val canExecute = holder.info
                .firstNotNullOfOrNull { it as? LinkInfoExecute.Allow }
            return VaultViewItem.Uri(
                id = id,
                icon = {
                    if (canLuanch != null && canLuanch.apps.size == 1) {
                        val icon = canLuanch.apps.first().icon
                        if (icon != null) {
                            IconBoxContainer(
                                main = {
                                    Image(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape),
                                        painter = icon,
                                        contentDescription = null,
                                    )
                                },
                                secondary = {
                                    Icon(
                                        imageVector = Icons.Outlined.Link,
                                        contentDescription = null,
                                    )
                                },
                            )
                        } else if (canExecute != null) {
                            Icon(
                                imageVector = Icons.Outlined.Terminal,
                                contentDescription = null,
                            )
                        } else {
                            Icon(Icons.Outlined.Link, null)
                        }
                    } else if (canExecute != null) {
                        Icon(
                            imageVector = Icons.Outlined.Terminal,
                            contentDescription = null,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                        )
                    }
                },
                colorize = uri.match == DSecret.Uri.MatchType.RegularExpression,
                title = when (uri.match) {
                    DSecret.Uri.MatchType.RegularExpression -> {
                        colorizePassword(uri.uri, contentColor)
                    }

                    else -> {
                        kotlin.runCatching {
                            val url = uri.uri
                            val host = Url(url).host

                            buildAnnotatedString {
                                append(uri.uri)

                                val hostIndex = url.indexOf(host)
                                if (hostIndex != -1) {
                                    addStyle(
                                        style = SpanStyle(
                                            color = disabledContentColor,
                                        ),
                                        start = 0,
                                        end = hostIndex,
                                    )
                                    addStyle(
                                        style = SpanStyle(
                                            color = disabledContentColor,
                                        ),
                                        start = hostIndex + host.length,
                                        end = url.length,
                                    )
                                }
                            }
                        }.getOrElse {
                            AnnotatedString(uri.uri)
                        }
                    }
                },
                matchTypeTitle = matchTypeTitle,
                dropdown = dropdown,
                overrides = overrides,
            )
        }
    }
}

private suspend fun RememberStateFlowScope.createUriItemContextItems(
    canEdit: Boolean,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    cipherUnsecureUrlAutoFix: CipherUnsecureUrlAutoFix,
    getJustDeleteMeByUrl: GetJustDeleteMeByUrl,
    getJustGetMyDataByUrl: GetJustGetMyDataByUrl,
    iosAppAppStoreParser: IosAppAppStoreParser,
    androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    androidAppFDroidParser: AndroidAppFDroidParser,
    executeCommand: ExecuteCommand,
    uri: String,
    info: List<LinkInfo>,
    cipherId: String,
    copy: CopyText,
): List<ContextItem> {
    val platformMarker = info
        .firstOrNull { it is LinkInfoPlatform } as LinkInfoPlatform?
    when (platformMarker) {
        is LinkInfoPlatform.Android -> {
            val androidMarker = info
                .firstOrNull { it is LinkInfoAndroid } as LinkInfoAndroid?
            when (androidMarker) {
                is LinkInfoAndroid.Installed -> {
                    val dropdown = buildContextItems {
                        section {
                            this += copy.FlatItemAction(
                                id = "cipher.uri.android.copyPackageName",
                                title = Res.string.copy_package_name.wrap(),
                                value = platformMarker.packageName,
                            )
                        }
                        section {
                            this += FlatItemAction(
                                id = "cipher.uri.android.launchApp",
                                leading = {
                                    Image(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape),
                                        painter = androidMarker.icon,
                                        contentDescription = null,
                                    )
                                },
                                title = Res.string.uri_action_launch_app_title.wrap(),
                                trailing = {
                                    ChevronIcon()
                                },
                                onClick = {
                                    val intent =
                                        NavigationIntent.NavigateToApp(platformMarker.packageName)
                                    navigate(intent)
                                },
                            )
                            this += createUriContextAppStoreListingAndroid(
                                androidAppGooglePlayParser = androidAppGooglePlayParser,
                                androidAppFDroidParser = androidAppFDroidParser,
                                platformMarker = platformMarker,
                            )
                        }
                        section {
                            this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                                translator = this@createUriItemContextItems,
                                data = platformMarker.playStoreUrl,
                                disallowFormatSelection = true,
                                navigate = ::navigate,
                            )
                            this += createShareAction(
                                translator = this@createUriItemContextItems,
                                text = platformMarker.playStoreUrl,
                                navigate = ::navigate,
                            )
                        }
                    }
                    return dropdown
                }

                else -> {
                    val dropdown = buildContextItems {
                        section {
                            this += copy.FlatItemAction(
                                id = "cipher.uri.android.copyPackageName",
                                title = Res.string.copy_package_name.wrap(),
                                value = platformMarker.packageName,
                            )
                        }
                        section {
                            this += createUriContextAppStoreListingAndroid(
                                androidAppGooglePlayParser = androidAppGooglePlayParser,
                                androidAppFDroidParser = androidAppFDroidParser,
                                platformMarker = platformMarker,
                            )
                        }
                        section {
                            this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                                translator = this@createUriItemContextItems,
                                data = platformMarker.playStoreUrl,
                                disallowFormatSelection = true,
                                navigate = ::navigate,
                            )
                            this += createShareAction(
                                translator = this@createUriItemContextItems,
                                text = platformMarker.playStoreUrl,
                                navigate = ::navigate,
                            )
                        }
                    }
                    return dropdown
                }
            }
        }

        is LinkInfoPlatform.IOS -> {
            val dropdown = buildContextItems {
                section {
                    this += copy.FlatItemAction(
                        id = "cipher.uri.ios.copyBundleId",
                        title = Res.string.copy_bundle_id.wrap(),
                        value = platformMarker.bundleId,
                    )
                }
                section {
                    this += createUriContextAppStoreListingIOS(
                        iosAppAppStoreParser = iosAppAppStoreParser,
                        platformMarker = platformMarker,
                    )
                }
            }
            return dropdown
        }

        is LinkInfoPlatform.Web -> {
            val url = platformMarker.url.toString()

            val isJustDeleteMe = getJustDeleteMeByUrl(url)
                .attempt()
                .bind()
                .getOrNull()
            val isJustGetMyData = getJustGetMyDataByUrl(url)
                .attempt()
                .bind()
                .getOrNull()

            val isUnsecure = cipherUnsecureUrlCheck(uri)
            val dropdown = buildContextItems {
                section {
                    this += copy.FlatItemAction(
                        id = "cipher.uri.web.copyUrl",
                        title = Res.string.copy_url.wrap(),
                        value = url,
                    )
                }
                section {
                    this += FlatItemAction(
                        id = "cipher.uri.web.launchBrowser",
                        icon = Icons.AutoMirrored.Outlined.Launch,
                        title = Res.string.uri_action_launch_browser_title.wrap(),
                        text = TextHolder.Value(url),
                        trailing = {
                            ChevronIcon()
                        },
                        onClick = {
                            val intent = NavigationIntent.NavigateToBrowser(url)
                            navigate(intent)
                        },
                    )
                    if (
                        url.removeSuffix("/") !=
                        platformMarker.frontPageUrl.toString().removeSuffix("/")
                    ) {
                        val launchUrl = platformMarker.frontPageUrl.toString()
                        this += FlatItemAction(
                            id = "cipher.uri.web.launchBrowserMainPage",
                            icon = Icons.AutoMirrored.Outlined.Launch,
                            title = Res.string.uri_action_launch_browser_main_page_title.wrap(),
                            text = TextHolder.Value(launchUrl),
                            trailing = {
                                ChevronIcon()
                            },
                            onClick = {
                                val intent = NavigationIntent.NavigateToBrowser(launchUrl)
                                navigate(intent)
                            },
                        )
                    }
                }
                if (isUnsecure && canEdit) {
                    section {
                        this += FlatItemAction(
                            id = "cipher.uri.web.autofixUnsecure",
                            icon = Icons.Outlined.AutoAwesome,
                            title = Res.string.uri_action_autofix_unsecure_title.wrap(),
                            text = Res.string.uri_action_autofix_unsecure_text.wrap(),
                            onClick = {
                                val ff = mapOf(
                                    cipherId to setOf(uri),
                                )
                                cipherUnsecureUrlAutoFix(ff)
                                    .launchIn(appScope)
                            },
                        )
                    }
                }
                section {
                    this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                        translator = this@createUriItemContextItems,
                        data = uri,
                        disallowFormatSelection = true,
                        navigate = ::navigate,
                    )
                    this += createShareAction(
                        translator = this@createUriItemContextItems,
                        text = uri,
                        navigate = ::navigate,
                    )
                }
                section {
                    this += WebsiteLeakRoute.checkBreachesWebsiteActionOrNull(
                        translator = this@createUriItemContextItems,
                        host = platformMarker.url.host,
                        navigate = ::navigate,
                    )
                    if (isJustGetMyData != null) {
                        this += JustGetMyDataViewDialogRoute.actionOrNull(
                            translator = this@createUriItemContextItems,
                            justGetMyData = isJustGetMyData,
                            navigate = ::navigate,
                        )
                    }
                    if (isJustDeleteMe != null) {
                        this += JustDeleteMeServiceViewDialogRoute.actionOrNull(
                            translator = this@createUriItemContextItems,
                            justDeleteMe = isJustDeleteMe,
                            navigate = ::navigate,
                        )
                    }
                }
            }
            return dropdown
        }

        else -> {
            val canLuanch = info
                .firstNotNullOfOrNull { it as? LinkInfoLaunch.Allow }
            val canExecute = info
                .firstNotNullOfOrNull { it as? LinkInfoExecute.Allow }
            val dropdown = buildContextItems {
                section {
                    this += copy.FlatItemAction(
                        id = "cipher.uri.other.copy",
                        title = Res.string.copy.wrap(),
                        value = uri,
                    )
                }
                section {
                    if (canExecute != null) {
                        this += FlatItemAction(
                            id = "cipher.uri.other.execute",
                            icon = Icons.Outlined.Terminal,
                            title = Res.string.execute_command.wrap(),
                            trailing = {
                                ChevronIcon()
                            },
                            onClick = {
                                executeCommand(canExecute.command)
                                    .launchIn(appScope)
                            },
                        )
                    }
                    if (canLuanch != null) {
                        if (canLuanch.apps.size > 1) {
                            this += FlatItemAction(
                                id = "cipher.uri.other.launchInChooser",
                                icon = Icons.AutoMirrored.Outlined.Launch,
                                title = Res.string.uri_action_launch_in_smth_title.wrap(),
                                trailing = {
                                    ChevronIcon()
                                },
                                onClick = {
                                    val intent = NavigationIntent.NavigateToBrowser(uri)
                                    navigate(intent)
                                },
                            )
                        } else {
                            val icon = canLuanch.apps.first().icon
                            this += FlatItemAction(
                                id = "cipher.uri.other.launchInApp",
                                leading = {
                                    if (icon != null) {
                                        Image(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape),
                                            painter = icon,
                                            contentDescription = null,
                                        )
                                    } else {
                                        Icon(Icons.AutoMirrored.Outlined.Launch, null)
                                    }
                                },
                                title = translate(
                                    Res.string.uri_action_launch_in_app_title,
                                    canLuanch.apps.first().label,
                                ).let(TextHolder::Value),
                                trailing = {
                                    ChevronIcon()
                                },
                                onClick = {
                                    val intent = NavigationIntent.NavigateToBrowser(uri)
                                    navigate(intent)
                                },
                            )
                        }
                    }
                }
                section {
                    this += createTextShareActions(uri)
                }
            }
            return dropdown
        }
    }
}

/**
 * An `ssh://` field of an SSH key. It looks like a link, but is
 * not a website: no favicon, browser or breach check.
 */
private suspend fun RememberStateFlowScope.createSshBookmarkItem(
    id: String,
    value: String,
    disabledContentColor: Color,
    /** The bookmarks that an app can open. */
    connectableUrls: Set<String>,
    copy: CopyText,
): VaultViewItem.Uri {
    val url = value.trim()
    val bookmark = parseSshBookmark(url)
    val title = if (bookmark != null) {
        val dimmed = SpanStyle(
            color = disabledContentColor,
        )
        val text = bookmark.toDisplayString()
        val host = bookmark.displayHostRange()
        buildAnnotatedString {
            append(text)
            addStyle(dimmed, 0, host.first)
            addStyle(dimmed, host.last + 1, text.length)
        }
    } else {
        AnnotatedString(url)
    }
    val canConnect = url in connectableUrls
    return VaultViewItem.Uri(
        id = id,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Terminal,
                contentDescription = null,
            )
        },
        title = title,
        warningTitle = translate(Res.string.ssh_bookmark_invalid)
            .takeIf { bookmark == null },
        dropdown = createSshBookmarkActions(
            id = id,
            url = url,
            bookmark = bookmark,
            canConnect = canConnect,
            copy = copy,
        ),
    )
}

private suspend fun RememberStateFlowScope.createSshBookmarkActions(
    id: String,
    url: String,
    bookmark: SshBookmark?,
    canConnect: Boolean,
    copy: CopyText,
): List<ContextItem> = buildContextItems {
    section {
        this += copy.FlatItemAction(
            id = "$id.copy",
            title = Res.string.copy.wrap(),
            value = url,
        )
        if (bookmark != null) {
            this += copy.FlatItemAction(
                id = "$id.copy.command",
                title = Res.string.ssh_bookmark_copy_command.wrap(),
                value = bookmark.toSshCommand(),
            )
        }
    }
    section {
        if (canConnect) {
            this += FlatItemAction(
                id = "$id.connect",
                icon = Icons.Outlined.Terminal,
                title = Res.string.ssh_bookmark_connect.wrap(),
                trailing = {
                    ChevronIcon()
                },
                onClick = {
                    val intent = NavigationIntent.NavigateToBrowser(url)
                    navigate(intent)
                },
            )
        }
    }
    section {
        this += createTextShareActions(url)
    }
}

/** Shows the [text] in large type or as a QR code, or shares it. */
private suspend fun RememberStateFlowScope.createTextShareActions(
    text: String,
): List<ContextItem> = buildContextItems {
    this += LargeTypeRoute.showInLargeTypeActionOrNull(
        translator = this@createTextShareActions,
        text = text,
        colorize = true,
        navigate = ::navigate,
    )
    this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
        translator = this@createTextShareActions,
        text = text,
        colorize = true,
        navigate = ::navigate,
    )
    this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
        translator = this@createTextShareActions,
        data = text,
        disallowFormatSelection = true,
        navigate = ::navigate,
    )
    this += createShareAction(
        translator = this@createTextShareActions,
        text = text,
        navigate = ::navigate,
    )
}

private fun RememberStateFlowScope.createUriContextAppStoreListingAndroid(
    androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    androidAppFDroidParser: AndroidAppFDroidParser,
    platformMarker: LinkInfoPlatform.Android,
): ContextItem {
    val androidGooglePlayStoreListingFlow = flow {
        val info = androidAppGooglePlayParser(platformMarker.packageName)
            .attempt()
            .bind()
        emit(info)
    }
    val androidFDroidStoreListingFlow = flow {
        val infoEither = androidAppFDroidParser(platformMarker.packageName)
            .attempt()
            .bind()
        emit(infoEither)
    }
    val listings = listOf(
        VaultViewItem.Uri.AppStoreListing(
            store = "Google Play",
            state = androidGooglePlayStoreListingFlow,
            onClick = {
                val intent =
                    NavigationIntent.NavigateToBrowser(platformMarker.playStoreUrl)
                navigate(intent)
            },
        ),
        VaultViewItem.Uri.AppStoreListing(
            store = "F-Droid",
            state = androidFDroidStoreListingFlow,
            onClick = {
                val intent =
                    NavigationIntent.NavigateToBrowser(platformMarker.fDroidUrl)
                navigate(intent)
            },
        ),
    )
    return ContextItem.Custom {
        UrlAppStoreListings(
            modifier = Modifier
                .fillMaxWidth(),
            listings = listings,
        )
    }
}

private fun RememberStateFlowScope.createUriContextAppStoreListingIOS(
    iosAppAppStoreParser: IosAppAppStoreParser,
    platformMarker: LinkInfoPlatform.IOS,
): ContextItem {
    val iosAppStoreListingFlow = flow {
        val info = iosAppAppStoreParser(platformMarker.bundleId)
            .attempt()
            .bind()
        emit(info)
    }
    val listings = listOf(
        VaultViewItem.Uri.AppStoreListing(
            store = "App Store",
            state = iosAppStoreListingFlow,
            onClick = {
                // Do nothing
            },
        ),
    )
    return ContextItem.Custom {
        UrlAppStoreListings(
            modifier = Modifier
                .fillMaxWidth(),
            listings = listings,
        )
    }
}

suspend fun RememberStateFlowScope.create(
    copy: CopyText,
    cryptoGenerator: CryptoGenerator,
    cipherLocalId: String,
    id: String,
    accountId: AccountId,
    title: String?,
    value: String,
    shortcut: KeyShortcut? = null,
    visibility: Visibility = Visibility(),
    badge: VaultViewItem.Value.Badge? = null,
    badge2: List<StateFlow<VaultViewItem.Value.Badge?>> = emptyList(),
    label: String? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    verify: ((() -> Unit) -> Unit)? = null,
    onBuildActions: (ContextItemBuilder.() -> Unit)? = null,
    copyTitle: TextHolder = Res.string.copy.wrap(),
    copyType: CopyText.Type = CopyText.Type.VALUE,
    maxLines: Int = 64,
    password: Boolean = false,
    username: Boolean = false,
    monospace: Boolean = false,
    colorize: Boolean = false,
    elevated: Boolean = false,
    barcodeValue: String = value,
    onBuildTrailingActions: (ContextItemBuilder.() -> Unit)? = null,
    reference: VaultViewItem.Value.Reference? = null,
): VaultViewItem {
    val dropdown = if (!visibility.hidden) {
        buildContextItems {
            section {
                this += copy.FlatItemAction(
                    id = "cipher.value.$id.copy",
                    title = copyTitle,
                    value = value,
                    shortcut = shortcut,
                    hidden = visibility.concealed,
                    type = copyType,
                )
            }
            if (onBuildActions != null) {
                section {
                    onBuildActions()
                }
            }
            section {
                this += LargeTypeRoute.showInLargeTypeActionOrNull(
                    translator = this@create,
                    text = value,
                    colorize = colorize,
                    navigate = ::navigate,
                )
                this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                    translator = this@create,
                    text = value,
                    colorize = colorize,
                    navigate = ::navigate,
                )
                this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                    translator = this@create,
                    data = barcodeValue,
                    // Shows the value next to a barcode that encodes it differently.
                    text = value.takeIf { barcodeValue != value },
                    format = BarcodeImageFormat.QR_CODE,
                    historyKey = createBarcodeTypeHistoryKey(
                        cryptoGenerator = cryptoGenerator,
                        cipherLocalId = cipherLocalId,
                        value = barcodeValue,
                    ),
                    navigate = ::navigate,
                )
                this += createShareAction(
                    translator = this@create,
                    text = value,
                    navigate = ::navigate,
                )
                this += createSendActionOrNull(
                    translator = this@create,
                    text = value,
                    navigate = ::navigate,
                )
            }
            section {
                val isEmail = REGEX_EMAIL.matches(value)
                if (isEmail) {
                    this += EmailLeakRoute.checkBreachesEmailActionOrNull(
                        translator = this@create,
                        accountId = accountId,
                        email = value,
                        navigate = ::navigate,
                    )
                } else if (username) {
                    this += EmailLeakRoute.checkBreachesUsernameActionOrNull(
                        translator = this@create,
                        accountId = accountId,
                        username = value,
                        navigate = ::navigate,
                    )
                } else if (password) {
                    this += PasswordLeakRoute.checkBreachesPasswordAction(
                        translator = this@create,
                        password = value,
                        navigate = ::navigate,
                    )
                }
            }
            if (onBuildTrailingActions != null) {
                section {
                    onBuildTrailingActions()
                }
            }
        }
    } else {
        emptyList()
    }
    return VaultViewItem.Value(
        id = id,
        elevation = if (elevated) 1.dp else 0.dp,
        title = title,
        value = value,
        maxLines = maxLines,
        visibility = visibility,
        monospace = monospace,
        colorize = colorize,
        leading = leading,
        trailing = trailing,
        badge = badge,
        badge2 = badge2,
        label = label,
        dropdown = dropdown.verify(verify),
        reference = reference,
    )
}

suspend fun RememberStateFlowScope.createExpDate(
    copy: CopyText,
    id: String,
    title: String?,
    month: String?,
    year: String?,
    elevated: Boolean = false,
): VaultViewItem {
    val monthFormatted = month ?: "mm"
    val yearFormatted = year ?: "yyyy"
    // Compose the value of a date, raw value
    // doesn't contain the / symbol because it
    // usually is inserted automatically.
    val valueRaw = kotlin.run {
        val monthCopy = monthFormatted.takeLast(2).padStart(2, '0')
        val yearCopy = yearFormatted.takeLast(2)
        "$monthCopy$yearCopy"
    }
    val valueFormatted = "$monthFormatted/$yearFormatted"

    val dropdown = buildContextItems {
        section {
            this += copy.FlatItemAction(
                id = "cipher.expDate.$id.copyRaw",
                title = Res.string.copy.wrap(),
                value = valueRaw,
            )
            this += copy.FlatItemAction(
                id = "cipher.expDate.$id.copyMonth",
                title = Res.string.copy_expiration_month.wrap(),
                value = month,
                type = CopyText.Type.CARD_EXP_MONTH,
            )
            this += copy.FlatItemAction(
                id = "cipher.expDate.$id.copyYear",
                title = Res.string.copy_expiration_year.wrap(),
                value = year,
                type = CopyText.Type.CARD_EXP_YEAR,
            )
        }
    }
    return VaultViewItem.Value(
        id = id,
        elevation = if (elevated) 1.dp else 0.dp,
        title = title,
        value = valueFormatted,
        monospace = false,
        colorize = false,
        leading = null,
        badge = null,
        badge2 = emptyList(),
        dropdown = dropdown,
    )
}

private suspend fun RememberStateFlowScope.create(
    copy: CopyText,
    cryptoGenerator: CryptoGenerator,
    cipherLocalId: String,
    copyShortcut: KeyShortcut?,
    id: String,
    verify: ((() -> Unit) -> Unit)? = null,
    visibility: Visibility,
    name: String,
    data: DSecret.Card,
): VaultViewItem {
    val dropdown = buildContextItems {
        section {
            this += copy.FlatItemAction(
                id = "cipher.card.$id.copyNumber",
                title = Res.string.copy_card_number.wrap(),
                value = data.number,
                shortcut = copyShortcut,
                hidden = visibility.concealed,
                type = CopyText.Type.CARD_NUMBER,
            )?.verify(verify)
            this += copy.FlatItemAction(
                id = "cipher.card.$id.copyCardholderName",
                title = Res.string.copy_cardholder_name.wrap(),
                value = data.cardholderName,
                type = CopyText.Type.CARD_CARDHOLDER_NAME,
            )
        }
        section {
            val cardNumber = data.number
            if (cardNumber != null) {
                val formattedCardNumber = formatCardNumber(cardNumber)
                this += LargeTypeRoute.showInLargeTypeActionOrNull(
                    translator = this@create,
                    text = formattedCardNumber,
                    split = true,
                    navigate = ::navigate,
                )?.verify(verify)
                this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                    translator = this@create,
                    text = formattedCardNumber,
                    split = true,
                    navigate = ::navigate,
                )?.verify(verify)
                this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                    translator = this@create,
                    data = cardNumber,
                    format = BarcodeImageFormat.QR_CODE,
                    historyKey = createBarcodeTypeHistoryKey(
                        cryptoGenerator = cryptoGenerator,
                        cipherLocalId = cipherLocalId,
                        value = cardNumber,
                    ),
                    navigate = ::navigate,
                )?.verify(verify)
                this += createShareAction(
                    translator = this@create,
                    text = cardNumber,
                    navigate = ::navigate,
                )?.verify(verify)
                this += createSendActionOrNull(
                    translator = this@create,
                    name = name,
                    text = cardNumber,
                    navigate = ::navigate,
                )?.verify(verify)
            }
        }
    }
    return VaultViewItem.Card(
        id = id,
        data = data,
        dropdown = dropdown,
        visibility = visibility,
        elevation = 1.dp,
    )
}

private suspend fun RememberStateFlowScope.createGpgKeyItems(
    copy: CopyText,
    cryptoGenerator: CryptoGenerator,
    cipher: DSecret,
    accountId: AccountId,
    gpgFingerprint: String?,
    keyserverState: DGpgKeyserverState?,
    now: Instant,
    gpgPublicKeyParser: GpgPublicKeyParser,
    gpgPublicKeyExport: GpgKeyPublicExport,
    gpgPrivateKeyExport: GpgKeyPrivateExport,
    dateFormatter: DateFormatter,
    concealFields: Boolean,
    hasCanNotSeePassword: Boolean,
    visibilityGlobalConfig: Visibility.Global,
    visibilityGlobalUserTransform: (Boolean, (Boolean) -> Unit) -> Unit,
    verify: ((() -> Unit) -> Unit)?,
): List<VaultViewItem> {
    val gpgPublicKeyArmored = cipher.getGpgAgentPublicKeyArmored()
        ?.takeIf { it.isNotBlank() }
    val gpgPrivateKeyArmored = cipher.getGpgAgentPrivateKeyArmored()
        ?.takeIf { it.isNotBlank() }
    val gpgMetadataKeys = cipher.parseGpgAgentMetadataOrNull()
        ?.certificates
        .orEmpty()
        .flatMap { it.components }
    val parsedGpgKey = gpgPublicKeyArmored
        ?.let { armored ->
            ioEffect(Dispatchers.Default) {
                gpgPublicKeyParser.parsePrimaryKeyInfo(
                    armored = armored,
                    fingerprint = gpgFingerprint,
                )
            }
                .attempt()
                .bind()
                .getOrNull()
        }
    val hasGpgKey = gpgPublicKeyArmored != null ||
            gpgPrivateKeyArmored != null ||
            gpgFingerprint != null ||
            gpgMetadataKeys.isNotEmpty()
    if (!hasGpgKey) {
        return emptyList()
    }

    val items = mutableListOf<VaultViewItem>()

    parsedGpgKey
        ?.let { key ->
            createGpgKeyStatusInfoItem(
                key = key,
                now = now,
                idPrefix = "info.gpg",
            )
        }
        ?.let { items += it }

    val gpgUserIds = parsedGpgKey
        ?.displayUserIds()
        .orEmpty()
    val gpgPrimaryUserId = parsedGpgKey
        ?.primaryUserId()

    val effectiveGpgFingerprint = gpgFingerprint
        ?: parsedGpgKey
            ?.fingerprint
            ?.normalizeGpgFingerprint()
            ?.takeIf { it.isNotEmpty() }
        ?: gpgMetadataKeys.firstNotNullOfOrNull { key ->
            key.fingerprint
                .normalizeGpgFingerprint()
                .takeIf { it.isNotEmpty() }
        }
    if (effectiveGpgFingerprint != null) {
        val value = effectiveGpgFingerprint.chunkedGpgFingerprint()
        items += create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "gpg.fingerprint",
            accountId = accountId,
            title = translate(Res.string.fingerprint),
            value = value,
            maxLines = 2,
            monospace = true,
            colorize = true,
            elevated = true,
            barcodeValue = effectiveGpgFingerprint.toGpgFingerprintUriOrNull() ?: value,
        )
    }

    val gpgKeyId = parsedGpgKey
        ?.keyId
        ?.normalizeGpgFingerprint()
        ?.takeIf { it.isNotEmpty() }
    if (gpgKeyId != null) {
        items += create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "gpg.keyId",
            accountId = accountId,
            title = translate(Res.string.key_id),
            value = gpgKeyId.chunkedGpgFingerprint(),
            maxLines = 1,
            monospace = true,
            colorize = true,
            elevated = true,
        )
    }

    // Not chunked: the keygrip should match the output of
    // gpg --with-keygrip and be pasteable into sshcontrol.
    val gpgKeygrip = parsedGpgKey
        ?.keygrip
        ?.normalizeGpgKeygrip()
        ?.takeIf { it.isNotEmpty() }
    if (gpgKeygrip != null) {
        items += create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "gpg.keygrip",
            accountId = accountId,
            title = translate(Res.string.keygrip),
            value = gpgKeygrip,
            maxLines = 2,
            monospace = true,
            colorize = true,
            elevated = true,
        )
    }

    if (gpgPublicKeyArmored != null) {
        items += create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "gpg.publicKeyArmored",
            accountId = accountId,
            title = translate(Res.string.public_key),
            value = gpgPublicKeyArmored,
            shortcut = KeyShortcut(
                GlobalShortcutKey.C,
                isCtrlPressed = true,
            ),
            copyTitle = Res.string.copy_public_key.wrap(),
            copyType = CopyText.Type.PUBLIC_KEY,
            maxLines = 4,
            monospace = true,
            elevated = true,
            onBuildActions = {
                this += GpgKeyActions.savePublicKey(
                    request = GpgKeyPublicExport.Request(
                        fingerprint = effectiveGpgFingerprint.orEmpty(),
                        publicKeyArmored = gpgPublicKeyArmored,
                    ),
                    publicKeyExport = gpgPublicKeyExport,
                )
            },
        )
    }
    if (gpgPrivateKeyArmored != null) {
        items += create(
            copy = copy,
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = cipher.id,
            id = "gpg.privateKeyArmored",
            accountId = accountId,
            title = translate(Res.string.private_key),
            value = gpgPrivateKeyArmored,
            shortcut = KeyShortcut(
                GlobalShortcutKey.C,
                isCtrlPressed = true,
                isShiftPressed = true,
            ),
            verify = verify.takeIf { concealFields },
            copyTitle = Res.string.copy_unencrypted_private_key.wrap(),
            copyType = CopyText.Type.PRIVATE_KEY,
            maxLines = 4,
            monospace = true,
            elevated = true,
            visibility = Visibility(
                concealed = concealFields,
                hidden = hasCanNotSeePassword,
                transformUserEvent = visibilityGlobalUserTransform,
                globalConfig = visibilityGlobalConfig,
            ),
            onBuildActions = {
                this += GpgKeyActions.savePrivateKey(
                    request = GpgKeyPrivateExport.Request(
                        fingerprint = effectiveGpgFingerprint.orEmpty(),
                        privateKeyArmored = gpgPrivateKeyArmored,
                    ),
                    privateKeyExport = gpgPrivateKeyExport,
                )
            },
        )
    }

    val gpgAlgorithms = buildList {
        parsedGpgKey
            ?.formatGpgAlgorithm()
            ?.let { this += it }
        gpgMetadataKeys.forEach { key ->
            key.algorithm
                .takeIf { it.isNotBlank() }
                ?.let { this += it }
        }
    }.distinct()
    val gpgDetailRows = mutableListOf<VaultViewItem.Table.Row>()
    if (gpgAlgorithms.isNotEmpty()) {
        gpgDetailRows += VaultViewItem.Table.Row(
            title = translate(Res.string.algorithm),
            value = gpgAlgorithms.joinToString(separator = "\n"),
        )
    }
    if (parsedGpgKey != null) {
        gpgDetailRows += createGpgKeyDateRows(
            key = parsedGpgKey,
            dateFormatter = dateFormatter,
        )
    }
    // Persisted agent operations describe algorithm support, not present
    // policy authorization, so only the parser's verdict counts here.
    createGpgKeyCapabilitiesRow(
        canSign = parsedGpgKey?.canSign == true,
        canEncrypt = parsedGpgKey?.canEncrypt == true,
    )?.let { gpgDetailRows += it }
    val gpgKeyMaterialText = when {
        gpgPrivateKeyArmored != null && gpgPublicKeyArmored != null -> "sec/pub"
        gpgPrivateKeyArmored != null -> "sec"
        gpgPublicKeyArmored != null -> "pub"
        else -> null
    }
    if (gpgKeyMaterialText != null) {
        gpgDetailRows += VaultViewItem.Table.Row(
            title = translate(Res.string.gpg_key_sec_pub),
            value = gpgKeyMaterialText,
        )
    }
    if (gpgDetailRows.isNotEmpty()) {
        items += VaultViewItem.Table(
            id = "gpg.details",
            elevation = 1.dp,
            rows = gpgDetailRows,
        )
    }

    items += createGpgSubKeyItems(
        subKeys = parsedGpgKey
            ?.subKeys
            .orEmpty(),
        now = now,
        dateFormatter = dateFormatter,
        idPrefix = "gpg",
    )

    if (gpgUserIds.isNotEmpty()) {
        items += VaultViewItem.Section(
            id = "gpg.userIds.section",
            text = translate(Res.string.gpg_key_user_ids),
        )
        val primaryLabel = translate(Res.string.gpg_user_ids_primary)
        gpgUserIds.forEachIndexed { index, userId ->
            items += create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "gpg.userId.$index",
                accountId = accountId,
                title = null,
                value = userId,
                label = primaryLabel.takeIf { userId == gpgPrimaryUserId },
                maxLines = 4,
                elevated = true,
            )
        }
    }

    // Same grouping and labels as the
    // User IDs screen.
    val gpgUserIdHistory = parsedGpgKey
        ?.userIdHistory
        .orEmpty()
        .map { it.copy(userId = it.userId.trim()) }
        .filter { it.userId.isNotEmpty() && it.userId !in gpgUserIds }
        .distinctBy { it.userId }
    if (gpgUserIdHistory.isNotEmpty()) {
        items += VaultViewItem.Section(
            id = "gpg.userIdHistory.section",
            text = translate(Res.string.gpg_user_ids_history),
        )
        val revokedLabel = translate(Res.string.revoked)
        val inactiveLabel = translate(Res.string.gpg_user_ids_inactive)
        gpgUserIdHistory.forEachIndexed { index, identity ->
            items += create(
                copy = copy,
                cryptoGenerator = cryptoGenerator,
                cipherLocalId = cipher.id,
                id = "gpg.userIdHistory.$index",
                accountId = accountId,
                title = null,
                value = identity.userId,
                label = if (identity.revoked) revokedLabel else inactiveLabel,
                maxLines = 4,
                elevated = true,
            )
        }
    }

    if (keyserverState != null) {
        val keyserverRows = mutableListOf<VaultViewItem.Table.Row>()
        keyserverState.sourceKeyserver
            ?.takeIf { it.isNotBlank() }
            ?.let { keyserver ->
                keyserverRows += VaultViewItem.Table.Row(
                    title = translate(Res.string.pref_item_gpg_keyserver_url_title),
                    value = keyserver,
                )
            }
        val keyserverStatus = when (keyserverState.verificationStatus) {
            GpgKeyserverVerificationStatus.VERIFIED -> Res.string.gpg_keyserver_status_verified
            GpgKeyserverVerificationStatus.FOUND_UNVERIFIED -> Res.string.gpg_keyserver_status_found_unverified
            GpgKeyserverVerificationStatus.NOT_FOUND -> Res.string.gpg_keyserver_status_not_found
            GpgKeyserverVerificationStatus.REVOKED -> Res.string.revoked
            GpgKeyserverVerificationStatus.UNKNOWN -> null
        }
        if (keyserverStatus != null) {
            keyserverRows += VaultViewItem.Table.Row(
                title = translate(Res.string.status),
                value = translate(keyserverStatus),
            )
        }
        keyserverState.lastCheckedAt?.let { checkedAt ->
            keyserverRows += VaultViewItem.Table.Row(
                title = translate(Res.string.gpg_keyserver_last_checked),
                value = dateFormatter.formatDateTime(checkedAt),
            )
        }
        keyserverState.lastRefreshedAt?.let { refreshedAt ->
            keyserverRows += VaultViewItem.Table.Row(
                title = translate(Res.string.gpg_keyserver_last_refreshed),
                value = dateFormatter.formatDateTime(refreshedAt),
            )
        }
        if (keyserverRows.isNotEmpty()) {
            items += VaultViewItem.Section(
                id = "gpg.keyserver.section",
                text = translate(Res.string.gpg_keyserver_status_title),
            )
            items += VaultViewItem.Table(
                id = "gpg.keyserver",
                elevation = 1.dp,
                rows = keyserverRows,
            )
        }
    }

    return items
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

private suspend fun TranslatorScope.createSshCertificateRows(
    certificate: SshCertificate,
    dateFormatter: DateFormatter,
): List<VaultViewItem.Table.Row> = buildList {
    if (certificate.principals.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.ssh_certificate_principals),
            value = certificate.principals.joinToString(separator = "\n"),
        )
    }
    // A certificate without a start is valid from the Unix epoch.
    if (certificate.validAfter > 0L) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.valid_from),
            value = formatSshCertificateTime(certificate.validAfter, dateFormatter),
        )
    }
    this += VaultViewItem.Table.Row(
        title = translate(Res.string.expires),
        value = if (certificate.validBefore == Long.MAX_VALUE) {
            translate(Res.string.expiration_date_never)
        } else {
            formatSshCertificateTime(certificate.validBefore, dateFormatter)
        },
    )
    if (certificate.keyId.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.key_id),
            value = certificate.keyId,
        )
    }
    this += VaultViewItem.Table.Row(
        title = translate(Res.string.ssh_certificate_serial),
        value = certificate.serial.toString(),
    )
    this += VaultViewItem.Table.Row(
        title = translate(Res.string.ssh_certificate_authority),
        value = certificate.caFingerprint,
    )
    if (certificate.criticalOptions.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.ssh_certificate_critical_options),
            value = certificate.criticalOptions.joinToString(separator = "\n") { it.format() },
        )
    }
    if (certificate.extensions.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.ssh_certificate_extensions),
            value = certificate.extensions.joinToString(separator = "\n") { it.format() },
        )
    }
}

// Formatted as `ssh-keygen -L` prints them.
private fun SshCertificate.Option.format() =
    if (value.isEmpty()) name else "$name $value"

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
