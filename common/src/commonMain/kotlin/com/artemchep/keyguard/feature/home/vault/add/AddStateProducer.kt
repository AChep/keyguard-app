package com.artemchep.keyguard.feature.home.vault.add

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import arrow.core.flatten
import arrow.core.partially1
import arrow.core.partially2
import arrow.core.widen
import arrow.optics.Lens
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.finally
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.model.UsernameVariation2
import com.artemchep.keyguard.common.model.buildDocs
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.accountNumber
import com.artemchep.keyguard.common.model.create.accountType
import com.artemchep.keyguard.common.model.create.address1
import com.artemchep.keyguard.common.model.create.address2
import com.artemchep.keyguard.common.model.create.address3
import com.artemchep.keyguard.common.model.create.bankAccount
import com.artemchep.keyguard.common.model.create.bankContactPhone
import com.artemchep.keyguard.common.model.create.bankName
import com.artemchep.keyguard.common.model.create.birthPlace
import com.artemchep.keyguard.common.model.create.bookmarks
import com.artemchep.keyguard.common.model.create.brand
import com.artemchep.keyguard.common.model.create.branchNumber
import com.artemchep.keyguard.common.model.create.card
import com.artemchep.keyguard.common.model.create.cardholderName
import com.artemchep.keyguard.common.model.create.certificate
import com.artemchep.keyguard.common.model.create.city
import com.artemchep.keyguard.common.model.create.code
import com.artemchep.keyguard.common.model.create.company
import com.artemchep.keyguard.common.model.create.country
import com.artemchep.keyguard.common.model.create.dateOfBirth
import com.artemchep.keyguard.common.model.create.driversLicense
import com.artemchep.keyguard.common.model.create.email
import com.artemchep.keyguard.common.model.create.expMonth
import com.artemchep.keyguard.common.model.create.expYear
import com.artemchep.keyguard.common.model.create.expirationDate
import com.artemchep.keyguard.common.model.create.firstName
import com.artemchep.keyguard.common.model.create.fromMonth
import com.artemchep.keyguard.common.model.create.fromYear
import com.artemchep.keyguard.common.model.create.givenName
import com.artemchep.keyguard.common.model.create.gpgKey
import com.artemchep.keyguard.common.model.create.iban
import com.artemchep.keyguard.common.model.create.identity
import com.artemchep.keyguard.common.model.create.issueDate
import com.artemchep.keyguard.common.model.create.issuingAuthority
import com.artemchep.keyguard.common.model.create.issuingCountry
import com.artemchep.keyguard.common.model.create.issuingState
import com.artemchep.keyguard.common.model.create.lastName
import com.artemchep.keyguard.common.model.create.licenseClass
import com.artemchep.keyguard.common.model.create.licenseNumber
import com.artemchep.keyguard.common.model.create.middleName
import com.artemchep.keyguard.common.model.create.nameOnAccount
import com.artemchep.keyguard.common.model.create.nationalIdentificationNumber
import com.artemchep.keyguard.common.model.create.nationality
import com.artemchep.keyguard.common.model.create.note
import com.artemchep.keyguard.common.model.create.number
import com.artemchep.keyguard.common.model.create.passport
import com.artemchep.keyguard.common.model.create.passportNumber
import com.artemchep.keyguard.common.model.create.passportType
import com.artemchep.keyguard.common.model.create.phone
import com.artemchep.keyguard.common.model.create.pin
import com.artemchep.keyguard.common.model.create.postalCode
import com.artemchep.keyguard.common.model.create.routingNumber
import com.artemchep.keyguard.common.model.create.sex
import com.artemchep.keyguard.common.model.create.sshKey
import com.artemchep.keyguard.common.model.create.ssn
import com.artemchep.keyguard.common.model.create.state
import com.artemchep.keyguard.common.model.create.surname
import com.artemchep.keyguard.common.model.create.swiftCode
import com.artemchep.keyguard.common.model.create.title
import com.artemchep.keyguard.common.model.create.username
import com.artemchep.keyguard.common.model.creditCards
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.model.fileSize
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.model.map
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.service.cipherlink.canonicalizeCipherLinkIds
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportError
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportReconciler
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportResult
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationChange
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationError
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationResult
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationService
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportError
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportRequest
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportResult
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportService
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgUserIdUpdateService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdUpdateServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgUserIdReplacementService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdReplacementServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgUserIdRevocationService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdRevocationServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.SSH_CERTIFICATE_FILE_SUFFIX
import com.artemchep.keyguard.common.service.crypto.SshCertificateParser
import com.artemchep.keyguard.common.service.crypto.SshKeyImportError
import com.artemchep.keyguard.common.service.crypto.SshKeyImportRequest
import com.artemchep.keyguard.common.service.crypto.SshKeyImportResult
import com.artemchep.keyguard.common.service.crypto.SshKeyImportService
import com.artemchep.keyguard.common.service.crypto.isSshCertificateFile
import com.artemchep.keyguard.common.service.crypto.parsePrimaryKeyInfo
import com.artemchep.keyguard.common.service.crypto.problemAt
import com.artemchep.keyguard.common.service.crypto.toGpgRevocationKeyCandidates
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.deleteDroppedCopy
import com.artemchep.keyguard.common.service.file.useDroppedCopy
import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.common.service.gpgagent.isCanonical
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.sshagent.bookmarks.SSH_BOOKMARK_FIELD_NAME
import com.artemchep.keyguard.common.service.sshagent.bookmarks.normalizeSshBookmarkValue
import com.artemchep.keyguard.common.service.sshagent.bookmarks.parseSshBookmark
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.text.readFromFileAsBytes
import com.artemchep.keyguard.common.usecase.AddCipher
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.combineToList
import com.artemchep.keyguard.common.util.flow.foldAsList
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.common.util.validLuhn
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.feature.add.AddStateItem
import com.artemchep.keyguard.feature.add.LocalStateItem
import com.artemchep.keyguard.feature.add.OwnershipState
import com.artemchep.keyguard.feature.add.keyboard.editorSaveShortcuts
import com.artemchep.keyguard.feature.add.ownershipHandle
import com.artemchep.keyguard.feature.add.ownershipPickerFlow
import com.artemchep.keyguard.feature.add.produceItem
import com.artemchep.keyguard.feature.apppicker.AppPickerResult
import com.artemchep.keyguard.feature.apppicker.AppPickerRoute
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.ValidationUri
import com.artemchep.keyguard.feature.auth.common.util.format
import com.artemchep.keyguard.feature.auth.common.util.validateUri
import com.artemchep.keyguard.feature.auth.common.util.validatedTitle
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmationDialog
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.datepicker.DatePickerResult
import com.artemchep.keyguard.feature.datepicker.DatePickerRoute
import com.artemchep.keyguard.feature.entryicon.EntryIconPickerRoute
import com.artemchep.keyguard.feature.entryicon.EntryIconResult
import com.artemchep.keyguard.feature.filepicker.FileDrop
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.droppedFileCopies
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.gpgkey.expiration.createLocalizedGpgKeyExpirationFailureToast
import com.artemchep.keyguard.feature.gpgkey.expiration.requestGpgKeyExpirationChange
import com.artemchep.keyguard.feature.gpgkey.userids.GpgUserIdsState
import com.artemchep.keyguard.feature.gpgkey.userids.GpgUserIdsStateProducer
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachment
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachmentItemFactory
import com.artemchep.keyguard.feature.home.vault.add.attachment.handleVaultAttachmentSelection
import com.artemchep.keyguard.feature.home.vault.component.obscurePassword
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkPickerResult
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkPickerRoute
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkTarget
import com.artemchep.keyguard.feature.home.vault.link.cipherLinkTargetsByRemoteId
import com.artemchep.keyguard.feature.home.vault.model.VaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.home.vault.screen.content.bankAccountTypeTitle
import com.artemchep.keyguard.feature.home.vault.screen.content.bankAccountTypes
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.util.formatSshCertificateProblem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.feature.tags.TagsFieldModel
import com.artemchep.keyguard.feature.tags.tagUsage
import com.artemchep.keyguard.feature.tags.tagsFieldFlow
import com.artemchep.keyguard.platform.LeSerializable
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenIconImageCodec
import com.artemchep.keyguard.provider.bitwarden.usecase.autofill
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.Stub
import com.artemchep.keyguard.ui.icons.icon
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerialName
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

private const val SHARING_STOP_TIMEOUT_MS = 5_000L

// TODO: Support hide password option
@Composable
fun produceAddScreenState(
    args: AddRoute.Args,
) = with(currentKoinScope()) {
    produceAddScreenState(
        args = args,
        getAccounts = get(),
        getProfiles = get(),
        getOrganizations = get(),
        getCollections = get(),
        getFolders = get(),
        getCiphers = get(),
        iconVault = get(),
        getAppIcons = get(),
        getWebsiteIcons = get(),
        getTotpCode = get(),
        getGravatarUrl = get(),
        getMarkdown = get(),
        textService = get(),
        fileService = get(),
        dateFormatter = get(),
        sshKeyImportService = get(),
        sshCertificateParser = get(),
        gpgKeyImportService = getOrNull() ?: GpgKeyImportServiceUnsupported,
        gpgKeyEditorImportReconciler = get(),
        gpgPublicKeyParser = getOrNull() ?: GpgPublicKeyParserUnsupported,
        gpgKeyExpirationService = getOrNull() ?: GpgKeyExpirationServiceUnsupported,
        gpgUserIdReplacementService = getOrNull() ?: GpgUserIdReplacementServiceUnsupported,
        gpgUserIdUpdateService = getOrNull() ?: GpgUserIdUpdateServiceUnsupported,
        gpgUserIdRevocationService = getOrNull() ?: GpgUserIdRevocationServiceUnsupported,
        logRepository = get(),
        clipboardService = get(),
        otpMigrationService = get(),
        getAutofillDefaultMatchDetection = get(),
        cipherUnsecureUrlCheck = get(),
        showMessage = get(),
        addCipher = get(),
        confirmationRouteFactory = get(),
    )
}

@kotlinx.serialization.Serializable
@LeParcelize
data class AddItemOwnershipData(
    override val accountId: String?,
    val folder: FolderInfo,
    val organizationId: String?,
    val collectionIds: Set<String>,
) : LeParcelable, OwnershipState

@Composable
fun produceAddScreenState(
    args: AddRoute.Args,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getFolders: GetFolders,
    getCiphers: GetCiphers,
    iconVault: VaultDatabaseManager,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getTotpCode: GetTotpCode,
    getGravatarUrl: GetGravatarUrl,
    getMarkdown: GetMarkdown,
    textService: TextService,
    fileService: FileService,
    dateFormatter: DateFormatter,
    sshKeyImportService: SshKeyImportService,
    sshCertificateParser: SshCertificateParser,
    gpgKeyImportService: GpgKeyImportService,
    gpgKeyEditorImportReconciler: GpgKeyEditorImportReconciler,
    gpgPublicKeyParser: GpgPublicKeyParser,
    gpgKeyExpirationService: GpgKeyExpirationService,
    gpgUserIdReplacementService: GpgUserIdReplacementService,
    gpgUserIdUpdateService: GpgUserIdUpdateService,
    gpgUserIdRevocationService: GpgUserIdRevocationService,
    logRepository: LogRepository,
    clipboardService: ClipboardService,
    otpMigrationService: OtpMigrationService,
    getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    showMessage: ShowMessage,
    addCipher: AddCipher,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Loadable<AddState> = produceScreenState(
    key = "cipher_add",
    initial = Loadable.Loading,
    args = arrayOf(
        args,
        getAccounts,
        getOrganizations,
        getCollections,
        getFolders,
        getCiphers,
        getAppIcons,
        getWebsiteIcons,
        getTotpCode,
    ),
) {
    val stateFlow = addCipherStateProducer(
        args = args,
        getAccounts = getAccounts,
        getProfiles = getProfiles,
        getOrganizations = getOrganizations,
        getCollections = getCollections,
        getFolders = getFolders,
        getCiphers = getCiphers,
        iconVault = iconVault,
        getAppIcons = getAppIcons,
        getWebsiteIcons = getWebsiteIcons,
        getTotpCode = getTotpCode,
        getGravatarUrl = getGravatarUrl,
        getMarkdown = getMarkdown,
        textService = textService,
        fileService = fileService,
        dateFormatter = dateFormatter,
        sshKeyImportService = sshKeyImportService,
        sshCertificateParser = sshCertificateParser,
        gpgKeyImportService = gpgKeyImportService,
        gpgKeyEditorImportReconciler = gpgKeyEditorImportReconciler,
        gpgPublicKeyParser = gpgPublicKeyParser,
        gpgKeyExpirationService = gpgKeyExpirationService,
        gpgUserIdReplacementService = gpgUserIdReplacementService,
        gpgUserIdUpdateService = gpgUserIdUpdateService,
        gpgUserIdRevocationService = gpgUserIdRevocationService,
        logRepository = logRepository,
        clipboardService = clipboardService,
        otpMigrationService = otpMigrationService,
        getAutofillDefaultMatchDetection = getAutofillDefaultMatchDetection,
        cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
        showMessage = showMessage,
        addCipher = addCipher,
        confirmationRouteFactory = confirmationRouteFactory,
    ).shareInScreenScope()

    editorSaveShortcuts(
        onSave = stateFlow.map { it.getOrNull()?.onSave },
    )

    stateFlow
}

suspend fun RememberStateFlowScope.addCipherStateProducer(
    args: AddRoute.Args,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getFolders: GetFolders,
    getCiphers: GetCiphers,
    iconVault: VaultDatabaseManager,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    getTotpCode: GetTotpCode,
    getGravatarUrl: GetGravatarUrl,
    getMarkdown: GetMarkdown,
    textService: TextService,
    fileService: FileService,
    dateFormatter: DateFormatter,
    sshKeyImportService: SshKeyImportService,
    sshCertificateParser: SshCertificateParser,
    gpgKeyImportService: GpgKeyImportService,
    gpgKeyEditorImportReconciler: GpgKeyEditorImportReconciler,
    gpgPublicKeyParser: GpgPublicKeyParser,
    gpgKeyExpirationService: GpgKeyExpirationService,
    gpgUserIdReplacementService: GpgUserIdReplacementService,
    gpgUserIdUpdateService: GpgUserIdUpdateService,
    gpgUserIdRevocationService: GpgUserIdRevocationService,
    logRepository: LogRepository,
    clipboardService: ClipboardService,
    otpMigrationService: OtpMigrationService,
    getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    showMessage: ShowMessage,
    addCipher: AddCipher,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Flow<Loadable<AddState>> {
    val copyText = copier()
    val markdown = getMarkdown().first()
    val filePickerEvents = EventFlow<FilePickerIntent<*>>()

    val ownershipFlow = produceOwnershipFlow(
        args = args,
        getProfiles = getProfiles,
        getOrganizations = getOrganizations,
        getCollections = getCollections,
        getFolders = getFolders,
        getCiphers = getCiphers,
    )
    val profileFlow = getProfiles()
        .combine(ownershipFlow) { profiles, ownership ->
            profiles
                .firstOrNull { it.accountId == ownership.data.accountId }
        }
        .distinctUntilChanged()
    val accountTypeFlow = getAccounts()
        .combine(ownershipFlow) { accounts, ownership ->
            accounts
                .firstOrNull { it.id.id == ownership.data.accountId }
                ?.type
        }
        .distinctUntilChanged()

    val mergeFlow = if (args.merge != null) {
        val ciphersHaveAttachments = args.merge.ciphers.any { it.attachments.isNotEmpty() }
        val note = when {
            ciphersHaveAttachments -> {
                val text = translate(Res.string.additem_merge_attachments_note)
                SimpleNote(
                    text = text,
                    type = SimpleNote.Type.INFO,
                )
            }

            else -> null
        }

        val mergePostActionSink = mutablePersistedFlow<CreateRequest.Merge.PostAction?>("merge.post_action") {
            null
        }
        mergePostActionSink
            .map { mergePostAction ->
                AddState.Merge(
                    ciphers = args.merge.ciphers,
                    note = note,
                    postAction = mergePostAction,
                    onChangePostAction = mergePostActionSink::value::set,
                )
            }
    } else {
        flowOf(null)
    }

    val loginHolder = produceLoginState(
        args = args,
        profileFlow = profileFlow,
        copyText = copyText,
        getTotpCode = getTotpCode,
        getGravatarUrl = getGravatarUrl,
        otpMigrationService = otpMigrationService,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    val cardHolder = produceCardState(
        args = args,
    )
    val identityHolder = produceIdentityState(
        args = args,
    )
    val bankAccountHolder = produceBankAccountState(
        args = args,
    )
    val driversLicenseItems = produceDriversLicenseState(
        args = args,
        dateFormatter = dateFormatter,
    )
    val passportItems = producePassportState(
        args = args,
        dateFormatter = dateFormatter,
    )
    val noteHolder = produceNoteState(
        args = args,
        markdown = markdown,
    )
    val sshKeyHolder = produceSshKeyState(
        args = args,
        textService = textService,
        fileService = fileService,
        sshKeyImportService = sshKeyImportService,
        sshCertificateParser = sshCertificateParser,
        dateFormatter = dateFormatter,
        showMessage = showMessage,
        filePickerIntentSink = filePickerEvents,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    val gpgKeyHolder = produceGpgKeyState(
        args = args,
        getCiphers = getCiphers,
        textService = textService,
        fileService = fileService,
        dateFormatter = dateFormatter,
        gpgKeyImportService = gpgKeyImportService,
        gpgKeyEditorImportReconciler = gpgKeyEditorImportReconciler,
        gpgPublicKeyParser = gpgPublicKeyParser,
        gpgKeyExpirationService = gpgKeyExpirationService,
        gpgUserIdReplacementService = gpgUserIdReplacementService,
        gpgUserIdUpdateService = gpgUserIdUpdateService,
        gpgUserIdRevocationService = gpgUserIdRevocationService,
        showMessage = showMessage,
        filePickerIntentSink = filePickerEvents,
        confirmationRouteFactory = confirmationRouteFactory,
    )

    val typeFlow = kotlin.run {
        val initialValue = args.type
            ?: args.initialValue?.type
            // this should never happen
            ?: DSecret.Type.None
        flowOf(initialValue)
    }

    val sideEffects = AddState.SideEffects(
        filePickerIntentFlow = filePickerEvents,
    )

    val passkeysFactories = kotlin.run {
        val passkeyFactory = AddStateItemPasskeyFactory(
        )
        listOf(
            passkeyFactory,
        )
    }
    val passkeysFlow = foo3(
        logRepository = logRepository,
        scope = "passkey",
        initial = kotlin.run {
            val existingPasskeys = args.initialValue?.login?.fido2Credentials
                .orEmpty()
            existingPasskeys
        },
        initialType = { "passkey" },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = passkeysFactories,
        afterList = {
            if (isEmpty()) {
                return@foo3
            }

            val header = AddStateItem.Section(
                id = "passkey.section",
                text = translate(Res.string.passkeys),
            )
            add(0, header)
        },
    )

    val urisFactories = kotlin.run {
        val uriFactory = AddStateItemUriFactory(
            confirmationRouteFactory = confirmationRouteFactory,
            getAutofillDefaultMatchDetection = getAutofillDefaultMatchDetection,
            cipherUnsecureUrlCheck = cipherUnsecureUrlCheck,
        )
        listOf(
            uriFactory,
        )
    }
    val urisFlow = foo3(
        logRepository = logRepository,
        scope = "uri",
        initial = kotlin.run {
            val existingUris = args.initialValue?.uris
                .orEmpty()
            existingUris.autofill(
                applicationId = args.autofill?.applicationId,
                webDomain = args.autofill?.webDomain,
                webScheme = args.autofill?.webScheme,
            )
        },
        initialType = { "uri" },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = urisFactories,
        afterList = {
            val header = AddStateItem.Section(
                id = "uri.section",
                text = translate(Res.string.uris),
            )
            add(0, header)
        },
        extra = {
            typeBasedAddItem(
                translator = this@addCipherStateProducer,
                scope = "uri",
                typesFlow = flowOf(
                    listOf(
                        Foo2Type(
                            type = "uri",
                            name = translate(Res.string.uri),
                        ),
                    ),
                ),
            )
        },
    )

    // The bookmarks of an SSH key get a section
    // of their own, like the URIs of a login.
    val sshBookmarksFlow = foo3(
        logRepository = logRepository,
        scope = "ssh_bookmark",
        initial = args.initialValue?.sshKey?.bookmarks.orEmpty(),
        initialType = { "ssh_bookmark" },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = listOf(
            AddStateItemSshBookmarkFactory(),
        ),
        afterList = {
            val header = AddStateItem.Section(
                id = "ssh_bookmark.section",
                text = translate(Res.string.ssh_bookmarks),
            )
            add(0, header)
        },
        extra = {
            typeBasedAddItem(
                translator = this@addCipherStateProducer,
                scope = "ssh_bookmark",
                typesFlow = flowOf(
                    listOf(
                        Foo2Type(
                            type = "ssh_bookmark",
                            name = translate(Res.string.ssh_bookmark),
                        ),
                    ),
                ),
            )
        },
    )

    val attachmentsFileDragFlow = MutableStateFlow<AddState.FileDrag?>(null)
    // A dropped copy goes once its attachment is removed or the screen
    // closes; a save stages the attachments it uploads and deletes them.
    val attachmentCopies = droppedFileCopies(fileService)
    val attachmentsFactories = kotlin.run {
        val attachmentFactory = SkeletonAttachmentItemFactory()
        listOf(
            attachmentFactory,
        )
    }
    val attachmentsFlow = foo3(
        logRepository = logRepository,
        scope = "attachment",
        initial = args.initialValue?.attachments.orEmpty()
            .map {
                when (it) {
                    is DSecret.Attachment.Remote -> {
                        SkeletonAttachment.Remote(
                            identity = SkeletonAttachment.Remote.Identity(
                                id = it.id,
                            ),
                            name = it.fileName(),
                            size = it.fileSize()?.let(::humanReadableByteCountSI).orEmpty(),
                        )
                    }

                    is DSecret.Attachment.Local -> {
                        val uri = kotlin.runCatching {
                            leParseUri(it.url)
                        }.getOrNull()
                            ?: return@map null
                        SkeletonAttachment.Local(
                            identity = SkeletonAttachment.Local.Identity(
                                id = it.id,
                                uri = uri,
                                size = it.fileSize(),
                                keyBase64 = it.keyBase64,
                            ),
                            name = it.fileName(),
                            size = it.fileSize()?.let(::humanReadableByteCountSI).orEmpty(),
                        )
                    }
                }
            }
            .filterNotNull(),
        initialType = { "attachment" },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = attachmentsFactories,
        afterList = {
            if (this.isEmpty()) {
                return@foo3
            }

            val header = AddStateItem.Section(
                id = "attachment.section",
                text = translate(Res.string.attachments),
            )
            add(0, header)
        },
        extra = {
            suspend fun addAttachmentFile(
                info: FilePickerResult,
                accountType: AccountType?,
            ) {
                var added = false
                handleVaultAttachmentSelection(
                    result = info,
                    accountType = accountType,
                    uploadLimitErrorTitle = { maximumBytes ->
                        translate(
                            Res.string.error_file_must_be_n_or_smaller,
                            humanReadableByteCountSI(maximumBytes),
                        )
                    },
                    showMessage = showMessage::copy,
                    addAttachment = { attachment ->
                        added = true
                        add(
                            type = "attachment",
                            arg = attachment,
                        )
                    },
                )
                if (!added) {
                    attachmentCopies.discard(info.uri.toString())
                }
            }

            accountTypeFlow.map { accountType ->
                attachmentsFileDragFlow.value = AddState.FileDrag(
                    anchorItemId = "attachment.add",
                    text = translate(Res.string.additem_attachments_drop_here),
                    onFilesDrop = { infos ->
                        screenScope.launch {
                            infos.forEach { info ->
                                addAttachmentFile(info, accountType)
                            }
                        }
                    },
                )
                val action = FlatItemAction(
                    id = "addItem.attachment.add",
                    title = TextHolder.Value("Attachment"),
                    onClick = {
                        val intent = FilePickerIntent.OpenDocument { info ->
                            if (info != null) {
                                screenScope.launch {
                                    addAttachmentFile(info, accountType)
                                }
                            }
                        }
                        filePickerEvents.emit(intent)
                    },
                )
                val item = AddStateItem.Add(
                    id = "attachment.add",
                    text = translate(Res.string.list_add),
                    actions = persistentListOf(action),
                )
                listOf(item)
            }
        },
    )

    val typeItemsFlow = typeFlow
        .flatMapLatest { type ->
            when (type) {
                DSecret.Type.Login ->
                    combine(
                        passkeysFlow,
                        urisFlow,
                    ) { passkeys, uris ->
                        loginHolder.items + passkeys + uris
                    }

                DSecret.Type.Card -> flowOf(cardHolder.items)
                DSecret.Type.Identity -> flowOf(identityHolder.items)
                DSecret.Type.BankAccount -> flowOf(bankAccountHolder.items)
                DSecret.Type.DriversLicense -> flowOf(driversLicenseItems)
                DSecret.Type.Passport -> flowOf(passportItems)
                DSecret.Type.SecureNote -> accountTypeFlow.map { accountType ->
                    if (accountType == AccountType.KEEPASS) {
                        noteHolder.items + loginHolder.username + loginHolder.password
                    } else {
                        noteHolder.items
                    }
                }

                DSecret.Type.GpgKey -> flowOf(noteHolder.items + gpgKeyHolder.items)

                DSecret.Type.SshKey -> sshBookmarksFlow
                    .map { sshBookmarks ->
                        sshKeyHolder.items + sshBookmarks
                    }
                DSecret.Type.None, DSecret.Type.Environment -> flowOf(emptyList())
            }
        }
    val noteItem = AddStateItem.Note(
        id = "misc.note",
        state = noteHolder.note.state,
        markdown = markdown,
    )
    val noteSuggestionsItem = createItem2(
        prefix = "misc.note",
        key = "note",
        args = args,
        getSuggestion = { it.notes },
        selectedFlow = noteItem.state.flow.map { it.text },
        concealed = false,
        onClick = {
            noteItem.state.flow.value.onSetText?.invoke(it)
        },
    )
    val miscItems = listOfNotNull(
        AddStateItem.Section(
            id = "misc",
        ),
        noteItem,
        noteSuggestionsItem,
    )
    val miscFlow = typeFlow
        .map { type ->
            val hasNotes = when (type) {
                DSecret.Type.SecureNote,
                DSecret.Type.GpgKey,
                -> true

                else -> false
            }
            hasNotes
        }
        .distinctUntilChanged()
        .map { hasNotes ->
            miscItems.takeUnless { hasNotes }.orEmpty()
        }

    val favouriteSink = mutablePersistedFlow("favourite") {
        args.initialValue?.favorite
            ?: false
    }
    val favouriteFlow = favouriteSink
        .map { checked ->
            SwitchFieldModel(
                checked = checked,
                onChange = favouriteSink::value::set,
            )
        }
    val reprompt =
        AddStateItem.Switch(
            id = "reprompt",
            title = translate(Res.string.additem_auth_reprompt_title),
            text = translate(Res.string.additem_auth_reprompt_text),
            state = LocalStateItem<SwitchFieldModel, CreateRequest>(
                flow = kotlin.run {
                    val sink = mutablePersistedFlow("reprompt") {
                        args.initialValue?.reprompt
                            ?: false
                    }
                    sink.map {
                        SwitchFieldModel(
                            checked = it,
                            onChange = sink::value::set,
                        )
                    }
                        .persistingStateIn(
                            scope = screenScope,
                            started = SharingStarted.WhileSubscribed(),
                            initialValue = SwitchFieldModel(),
                        )
                },
                populator = {
                    copy(
                        reprompt = it.checked,
                    )
                },
            ),
        )
    val actions = listOf(reprompt)
        .map { item ->
            when (item) {
                is AddStateItem.Switch ->
                    item
                        .state.flow
                        .map { model ->
                            FlatItemAction(
                                id = item.id,
                                title = item.title.let(TextHolder::Value),
                                text = item.text?.let(TextHolder::Value),
                                leading = icon(Icons.Outlined.Password),
                                trailing = {
                                    SwitchExpressive(
                                        checked = model.checked,
                                        onCheckedChange = model.onChange,
                                    )
                                },
                                onClick = model.onChange?.partially1(!model.checked),
                            )
                        }

                else -> {
                    TODO()
                }
            }
        }
        .foldAsList()

    val fieldsFactories = kotlin.run {
        val plainTextFactory = AddStateItemFieldTextFactory(false)
        val concealedTextFactory = AddStateItemFieldTextFactory(true)
        val booleanFactory = AddStateItemFieldBooleanFactory()
        val linkedIdFactory = AddStateItemFieldLinkedIdFactory(
            typeFlow = typeFlow,
        )
        listOf(
            plainTextFactory,
            concealedTextFactory,
            booleanFactory,
            linkedIdFactory,
        )
    }
    val linkAccountIdFlow = ownershipFlow
        .map { it.data.accountId }
        .distinctUntilChanged()
    val linkPresentationContextFlow = createCipherLinkPresentationContextFlow(
        ciphersFlow = getCiphers(),
        accountIdFlow = linkAccountIdFlow,
        appIconsFlow = getAppIcons(),
        websiteIconsFlow = getWebsiteIcons(),
        excludedCipherId = args.initialValue?.id,
        sharingScope = screenScope,
    )
    val linksFlow = foo3(
        logRepository = logRepository,
        scope = "link",
        initial = canonicalizeCipherLinkIds(
            args.initialValue
                ?.links
                .orEmpty()
                .map(DSecret.Link::remoteCipherId),
        ).map(DSecret::Link),
        initialType = { "link" },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = listOf(
            AddStateItemLinkFactory(
                presentationContextFlow = linkPresentationContextFlow,
            ),
        ),
        afterList = {
            // The add item is hidden until an account is picked, so
            // without this the header could end up on its own.
            if (isEmpty()) {
                return@foo3
            }

            val header = AddStateItem.Section(
                id = "link.section",
                text = translate(Res.string.cipher_links_outgoing_title),
            )
            add(0, header)
        },
        extra = {
            cipherLinkAddItem(
                scope = this@addCipherStateProducer,
                accountIdFlow = linkAccountIdFlow,
                excludedCipherId = args.initialValue?.id,
            )
        },
    )

    val fieldsFlow = foo3(
        logRepository = logRepository,
        scope = "field",
        initial = args.initialValue?.fields.orEmpty(),
        initialType = { field ->
            when (field.type) {
                DSecret.Field.Type.Text,
                DSecret.Field.Type.Hidden,
                -> "field.text"

                DSecret.Field.Type.Boolean -> "field.boolean"
                DSecret.Field.Type.Linked -> "field.linked_id"
            }
        },
        confirmationRouteFactory = confirmationRouteFactory,
        factories = fieldsFactories,
        afterList = {
            val header = AddStateItem.Section(
                id = "field.section",
                text = translate(Res.string.custom_fields),
            )
            add(0, header)
        },
        extra = {
            typeBasedAddItem(
                translator = this@addCipherStateProducer,
                scope = "field",
                typesFlow = typeFlow
                    .map { type ->
                        val plainTextType = Foo2Type(
                            type = "field.text",
                            name = translate(Res.string.field_type_text),
                        )
                        val concealedTextType = Foo2Type(
                            type = "field.text_concealed",
                            name = translate(Res.string.field_type_text_concealed),
                        )
                        val booleanType = Foo2Type(
                            type = "field.boolean",
                            name = translate(Res.string.field_type_boolean),
                        )
                        val linkedIdType = Foo2Type(
                            type = "field.linked_id",
                            name = translate(Res.string.field_type_linked),
                        )
                        when (type) {
                            DSecret.Type.Login,
                            DSecret.Type.Card,
                            DSecret.Type.Identity,
                            -> listOf(
                                plainTextType,
                                concealedTextType,
                                booleanType,
                                linkedIdType,
                            )

                            DSecret.Type.SshKey,
                            DSecret.Type.SecureNote,
                            DSecret.Type.GpgKey,
                            DSecret.Type.BankAccount,
                            DSecret.Type.DriversLicense,
                            DSecret.Type.Passport,
                            -> listOf(
                                plainTextType,
                                concealedTextType,
                                booleanType,
                            )

                            DSecret.Type.None, DSecret.Type.Environment -> emptyList()
                        }
                    },
            )
        },
    )

    val tagsItem = AddStateItem.Tags<CreateRequest>(
        id = "tag",
        state = LocalStateItem(
            flow = tagsFieldFlow(
                key = "tag",
                initial = args.initialValue?.tags.orEmpty(),
                catalogFlow = getCiphers()
                    .map(::tagUsage)
                    .distinctUntilChanged()
                    .flowOn(Dispatchers.Default),
            )
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(1000L),
                    initialValue = TagsFieldModel.empty,
                ),
            populator = { field ->
                copy(tags = field.value.toPersistentList())
            },
        ),
    )
    val tagsFlow = flowOf(
        listOf(
            AddStateItem.Section(
                id = "tag.section",
                text = translate(Res.string.tags),
            ),
            tagsItem,
        ),
    )

    val initialIcon = EditorIcon(args.initialValue?.customIcon ?: KeePassIcon.Key, args.initialValue?.iconImage)
    val iconChoice = mutablePersistedFlow<EditorIcon?, String>(
        key = "entryIconChoice",
        serialize = { json, icon -> json.encodeToString(icon) },
        deserialize = { json, value -> json.decodeFromString(value) },
    ) { initialIcon.takeUnless { args.ownershipRo } }
    val iconBusy = MutableStateFlow(false)
    val iconCatalog = entryImageCatalog(iconVault, getCiphers(), ownershipFlow.map { it.data.accountId })
    val selectIcon: (KeePassIcon) -> Unit = { iconChoice.value = EditorIcon(it) }
    val selectImage: (EntryImage) -> Unit = { image ->
        iconChoice.value = (iconChoice.value ?: initialIcon).copy(image = image)
    }
    val showIconError: (StringResource) -> Unit = { res ->
        screenScope.launch {
            showMessage.copy(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(res)))
        }
    }
    val chooseImage: () -> Unit = {
        filePickerEvents.emit(
            FilePickerIntent.OpenDocument(mimeTypes = arrayOf("image/png", "image/jpeg", "image/webp")) { info ->
                if (info == null || !iconBusy.compareAndSet(false, true)) return@OpenDocument
                screenScope.launch {
                    try {
                        val image = fileService.readEntryImage(info)
                        if (image != null) selectImage(image) else showIconError(Res.string.entry_icon_invalid_image)
                    } finally {
                        iconBusy.value = false
                    }
                }
            },
        )
    }
    val titleItem = AddStateItem.Title<CreateRequest>(
        id = "title",
        state = LocalStateItem(
            flow = kotlin.run {
                val key = "title"
                val handle = textFieldHandle(
                    key = key,
                    initial = args.name
                        ?: args.initialValue?.name
                        ?: args.autofill?.webDomain
                        ?: "",
                )
                combine(
                    handle.sink
                        .map { cell -> cell to validatedTitle(cell.text) },
                    typeFlow,
                ) { (cell, validatedTitle), type ->
                    TextFieldModel.of(
                        cell = cell,
                        handle = handle,
                        hint = translate(type.titleH()),
                        validated = validatedTitle,
                    )
                }
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(1000L),
                        initialValue = TextFieldModel.empty,
                    )
            },
            populator = { field ->
                copy(
                    title = field.text,
                )
            },
        ),
    )
    val titleSuggestions = createItem2(
        prefix = "title",
        key = "title",
        args = args,
        getSuggestion = { it.name },
        selectedFlow = titleItem.state.flow.map { it.text },
        concealed = false,
        onClick = {
            titleItem.state.flow.value.onSetText?.invoke(it)
        },
    )
    val items1 = listOfNotNull(
        titleItem,
        titleSuggestions,
    )

    fun stetify(flow: Flow<List<AddStateItem>>) = flow
        .map { items ->
            items
                .mapNotNull { item ->
                    val stateHolder = item as? AddStateItem.HasState<Any?, CreateRequest>
                        ?: return@mapNotNull null

                    val state = stateHolder.state
                    val flow = state.flow
                        .map { v ->
                            state.populator
                                .partially2(v)
                        }
                    item.id to flow
                }
        }

    val title = if (args.merge != null) {
        translate(Res.string.additem_header_merge_title)
    } else if (args.ownershipRo) {
        translate(Res.string.additem_header_edit_title)
    } else {
        translate(Res.string.additem_header_new_title)
    }
    val itfff = combine(
        typeItemsFlow,
        fieldsFlow,
        tagsFlow,
        attachmentsFlow,
        linksFlow,
        miscFlow,
    ) { arr ->
        arr.toList().flatten()
    }
        .onEach { l ->
            logRepository.post("Foo3", "combine ${l.size}")
        }

    val outputFlow = combine(
        stetify(itfff),
        stetify(flowOf(items1 + reprompt)),
    ) { arr ->
        arr
            .flatMap {
                it
            }
    }
        .flatMapLatest { populatorFlows ->
            val typePopulator =
                combine(typeFlow, accountTypeFlow) { type, accountType ->
                    val f = fun(r: CreateRequest): CreateRequest {
                        val promoteKeePassNote = accountType == AccountType.KEEPASS &&
                            type == DSecret.Type.SecureNote &&
                            (
                                !r.login.username.isNullOrEmpty() ||
                                    !r.login.password.isNullOrEmpty()
                                )
                        return r.copy(
                            type = if (promoteKeePassNote) {
                                DSecret.Type.Login
                            } else {
                                type
                            },
                        )
                    }
                    f
                }
            val favouritePopulator =
                favouriteSink
                    .map { favourite ->
                        val f = fun(r: CreateRequest): CreateRequest {
                            return r.copy(favorite = favourite)
                        }
                        f
                    }
            val ownershipPopulator =
                ownershipFlow
                    .map { ownership ->
                        val f = fun(r: CreateRequest): CreateRequest {
                            val requestOwnership = CreateRequest.Ownership2(
                                accountId = ownership.data.accountId,
                                folder = ownership.data.folderId,
                                organizationId = ownership.data.organizationId,
                                collectionIds = ownership.data.collectionIds,
                            )
                            return r.copy(ownership2 = requestOwnership)
                        }
                        f
                    }
            val mergePopulator =
                mergeFlow
                    .map { merge ->
                        val f = fun(r: CreateRequest): CreateRequest {
                            if (merge == null) {
                                return r
                            }

                            val requestMerge = CreateRequest.Merge(
                                ciphers = merge.ciphers,
                                postAction = merge.postAction,
                            )
                            return r.copy(merge = requestMerge)
                        }
                        f
                    }
            (populatorFlows.map { it.second } + ownershipPopulator + mergePopulator + favouritePopulator + typePopulator)
                .combineToList()
        }
        .map { populators ->
            populators.fold(
                initial = CreateRequest(
                    now = Clock.System.now(),
                ),
            ) { y, x -> x(y) }
        }
        .combine(iconChoice) { request, choice ->
            request.copy(customIcon = choice?.fallback, iconImage = choice?.image)
        }
        .distinctUntilChanged()
        .onEach { request ->
            val uris = request.attachments
                .mapNotNullTo(mutableSetOf()) { attachment ->
                    (attachment as? CreateRequest.Attachment.Local)?.uri?.toString()
                }
            attachmentCopies.sync(uris)
        }
    val f = combine(
        actions,
        favouriteFlow,
        ownershipFlow
            .combine(mergeFlow) { a, b -> a to b },
        itfff,
        combine(outputFlow, iconCatalog, accountTypeFlow) { request, catalog, type ->
            Triple(request, catalog, type)
        },
    ) { q, s, (c, merge), x, (request, catalog, accountType) ->
        logRepository.post(
            "Foo3",
            "create state ${x.size} (+${items1.size}) items| ${x.joinToString { it.id }}",
        )
        val selectedIcon = request.customIcon ?: initialIcon.fallback
        val selectedImage = if (request.customIcon == null) initialIcon.image else request.iconImage
        val images = (listOfNotNull(selectedImage?.takeIf { it.png != null }) + catalog).distinctBy { it.png }
        val state = AddState(
            title = title,
            iconPicker = AddState.IconPicker(
                selected = selectedIcon,
                onOpen = {
                    val picker = EntryIconPickerRoute(selectedIcon, selectedImage, images)
                    val route = registerRouteResultReceiver(picker) { result ->
                        when (result) {
                            EntryIconResult.ChooseImage -> chooseImage()
                            is EntryIconResult.Image -> selectImage(result.image)
                            is EntryIconResult.Predefined -> selectIcon(result.icon)
                        }
                    }
                    navigate(NavigationIntent.NavigateToRoute(route))
                },
                onSelect = selectIcon,
                image = selectedImage,
                images = images,
                onSelectImage = selectImage,
                onChooseImage = chooseImage,
            ),
            favourite = s,
            ownership = c,
            merge = merge,
            actions = q,
            items = items1 + x,
            sideEffects = sideEffects,
            onSave = save@{
                if (iconBusy.value) return@save
                if (accountType == AccountType.BITWARDEN &&
                    selectedImage?.png != null &&
                    request.fields.any { it.name == BitwardenIconImageCodec.NAME }
                ) {
                    showIconError(Res.string.entry_icon_conflict)
                    return@save
                }
                val cipherIdToRequestMap = mapOf(
                    args.initialValue?.id?.takeIf { args.ownershipRo } to request,
                )
                // The save reads the attachments after the screen may have closed.
                val releaseFiles = attachmentCopies.lease()
                addCipher(cipherIdToRequestMap)
                    .effectTap {
                        val intent = kotlin.run {
                            val list = mutableListOf<NavigationIntent>()
                            list += NavigationIntent.PopById(screenId, exclusive = false)
                            if (args.behavior.launchEditedCipher) {
                                val cipherId = it.first()
                                val accountId = c.data.accountId!!
                                val route = VaultViewRoute(
                                    itemId = cipherId,
                                    accountId = accountId,
                                )
                                list += NavigationIntent.NavigateToRoute(route)
                            }
                            NavigationIntent.Composite(
                                list = list,
                            )
                        }
                        navigate(intent)
                    }
                    .finally {
                        releaseFiles()
                    }
                    .launchIn(appScope)
            },
        )
        Loadable.Ok(state)
    }.combine(gpgKeyHolder.saveEnabled.combine(iconBusy) { enabled, busy -> enabled && !busy }) { state, saveEnabled ->
        state.map { value ->
            value.copy(
                onSave = value.onSave.takeIf {
                    saveEnabled && args.initialValue?.type?.hasGenericEditor() != false &&
                        args.type?.hasGenericEditor() != false
                },
            )
        }
    }.combine(attachmentsFileDragFlow) { state, fileDrag ->
        state.map { value ->
            value.copy(
                fileDrag = fileDrag,
            )
        }
    }
    return f
}

class AddStateItemAttachmentFactory : Foo2Factory<AddStateItem.Attachment<*>, DSecret.Attachment> {
    override val type: String = "attachment"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.name")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.Attachment?,
    ): AddStateItem.Attachment<CreateRequest> {
        val nameKey = "$key.name"
        val nameHandle = textFieldHandle(
            key = nameKey,
            initial = initial?.fileName().orEmpty(),
        )

        val textFlow = nameHandle.sink
            .map { cell ->
                TextFieldModel(
                    text = cell.text,
                    textRevision = cell.revision,
                    onChange = nameHandle::onChange,
                    onSetText = nameHandle::setText,
                )
            }
        val stateFlow = textFlow
            .map { text ->
                AddStateItem.Attachment.State(
                    id = "id",
                    name = text,
                    size = null, // initial?.fileSize(),
                    synced = initial != null,
                )
            }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = AddStateItem.Attachment.State(
                    id = "id",
                    name = TextFieldModel.empty,
                    size = null,
                    synced = initial != null,
                ),
            )
        return AddStateItem.Attachment<CreateRequest>(
            id = key,
            state = LocalStateItem(
                flow = stateFlow,
                populator = { state ->
                    this
                },
            ),
        )
    }
}

class AddStateItemUriFactory(
    private val confirmationRouteFactory: ConfirmationRouteFactory,
    private val getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    private val cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
) : Foo2Factory<AddStateItem.Url<*>, DSecret.Uri> {
    override val type: String = "uri"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.uri")
        clearPersistedFlow("$key.match_type")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.Uri?,
    ): AddStateItem.Url<CreateRequest> {
        val uriKey = "$key.uri"
        val uriHandle = textFieldHandle(
            key = uriKey,
            initial = initial?.uri.orEmpty(),
        )

        val matchDetectionSink = mutablePersistedFlow("$key.match_detection") {
            MatchDetection.valueOf(initial?.match)
        }

        val actionsAppPickerItem = FlatItemAction(
            id = "addItem.uri.matchApp",
            leading = icon(Icons.Outlined.Apps),
            title = Res.string.uri_match_app_title.wrap(),
            trailing = {
                ChevronIcon()
            },
            onClick = {
                val route = registerRouteResultReceiver(AppPickerRoute) { result ->
                    if (result is AppPickerResult.Confirm) {
                        uriHandle.setText(result.uri)
                        matchDetectionSink.value = MatchDetection.Default
                    }
                }
                val intent = NavigationIntent.NavigateToRoute(
                    route = route,
                )
                navigate(intent)
            },
        )
        // Add a ability to change the
        // match type via an option.
        val actionsMatchTypeItemFlow = matchDetectionSink
            .map { selectedMatchType ->
                FlatItemAction(
                    id = "addItem.uri.matchDetection",
                    leading = icon(Icons.Stub),
                    title = Res.string.uri_match_detection_title.wrap(),
                    text = selectedMatchType.matchType.titleH().wrap(),
                    onClick = onClick {
                        val items = MatchDetection.entries
                            .map { type ->
                                val typeTitle = translate(type.matchType.titleH())
                                ConfirmationRoute.Args.Item.EnumItem.Item(
                                    key = type.name,
                                    title = typeTitle,
                                )
                            }
                        val intent = createConfirmationDialogIntent(
                            confirmationRouteFactory = confirmationRouteFactory,
                            item = ConfirmationRoute.Args.Item.EnumItem(
                                key = "name",
                                value = selectedMatchType.name,
                                items = items,
                                docs = MatchDetection.buildDocs(
                                    translatorScope = this,
                                ),
                            ),
                            title = translate(Res.string.uri_match_detection_title),
                        ) { newMatchTypeKey ->
                            matchDetectionSink.value = MatchDetection.valueOf(newMatchTypeKey)
                        }
                        navigate(intent)
                    },
                )
            }
        val actionsFlow = actionsMatchTypeItemFlow
            .map {
                buildContextItems {
                    this += it
                    this += actionsAppPickerItem
                }
            }

        val defaultMatchDetection = getAutofillDefaultMatchDetection()
        val textFlow = uriHandle.sink
            .map { cell ->
                TextFieldModel(
                    text = cell.text,
                    textRevision = cell.revision,
                    onChange = uriHandle::onChange,
                    onSetText = uriHandle::setText,
                )
            }
        val stateFlow = combine(
            textFlow,
            matchDetectionSink,
            defaultMatchDetection,
            actionsFlow,
        ) { text, matchDetection, defaultMatchDetection, actions ->
            val matchType = matchDetection.matchType
            val badge = when (matchType ?: defaultMatchDetection) {
                DSecret.Uri.MatchType.Never,
                DSecret.Uri.MatchType.Host,
                DSecret.Uri.MatchType.Domain,
                DSecret.Uri.MatchType.Exact,
                DSecret.Uri.MatchType.StartsWith,
                -> {
                    val validationUri = validateUri(
                        uri = text.text,
                        allowBlank = true,
                    )
                    if (validationUri == ValidationUri.OK) {
                        val isUnsecure = cipherUnsecureUrlCheck(text.text)
                        if (isUnsecure) {
                            TextFieldModel.Vl(
                                type = TextFieldModel.Vl.Type.WARNING,
                                text = translate(Res.string.uri_unsecure),
                            )
                        } else {
                            null
                        }
                    } else {
                        validationUri.format(this)
                            ?.let { error ->
                                TextFieldModel.Vl(
                                    type = TextFieldModel.Vl.Type.WARNING,
                                    text = error,
                                )
                            }
                    }
                }

                DSecret.Uri.MatchType.RegularExpression -> {
                    null
                }
            }
            AddStateItem.Url.State(
                options = actions,
                text = text.copy(state = text.state.copy(vl = badge)),
                matchType = matchType,
                matchTypeTitle = matchType
                    ?.let {
                        val name = translate(it.titleH())
                        name
                    },
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = AddStateItem.Url.State(
                    text = TextFieldModel.empty,
                    matchType = null,
                ),
            )
        return AddStateItem.Url<CreateRequest>(
            id = key,
            state = LocalStateItem(
                flow = stateFlow,
                populator = { state ->
                    val field = createUriWithPreservedSignatures(
                        uri = state.text.text,
                        match = state.matchType,
                        initial = initial,
                    )
                    val newUris = uris.add(field)
                    copy(uris = newUris)
                },
            ),
        )
    }
}

/**
 * A bookmark of an SSH key, edited like a URI. Keeps the name
 * of its field; a new one gets [SSH_BOOKMARK_FIELD_NAME].
 */
class AddStateItemSshBookmarkFactory : Foo2Factory<AddStateItem.Url<*>, DSecret.SshKey.Bookmark> {
    override val type: String = "ssh_bookmark"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.value")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.SshKey.Bookmark?,
    ): AddStateItem.Url<CreateRequest> {
        val valueHandle = textFieldHandle(
            key = "$key.value",
            initial = initial?.url.orEmpty(),
        )
        val labelFlow = ioEffect {
            translate(Res.string.ssh_bookmark)
        }.asFlow()
        val placeholderFlow = ioEffect {
            translate(Res.string.ssh_bookmark_placeholder)
        }.asFlow()
        val stateFlow = combine(
            valueHandle.sink,
            labelFlow,
            placeholderFlow,
        ) { cell, label, placeholder ->
            val text = TextFieldModel(
                text = cell.text,
                textRevision = cell.revision,
                vl = createSshBookmarkWarning(cell.text),
                onChange = valueHandle::onChange,
                onSetText = valueHandle::setText,
            )
            AddStateItem.Url.State(
                text = text,
                label = label,
                placeholder = placeholder,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = AddStateItem.Url.State(
                    text = TextFieldModel.empty,
                ),
            )
        return AddStateItem.Url<CreateRequest>(
            id = key,
            leading = {
                IconBox(
                    main = Icons.Outlined.Terminal,
                )
            },
            state = LocalStateItem(
                flow = stateFlow,
                populator = { state ->
                    val bookmark = createSshBookmark(
                        text = state.text.text,
                        initial = initial,
                    ) ?: return@LocalStateItem this
                    CreateRequest.sshKey.bookmarks.modify(this) { bookmarks ->
                        bookmarks.add(bookmark)
                    }
                },
            ),
        )
    }
}

/** A warning if the [text] is not a bookmark that the SSH configuration can hold. */
private suspend fun TranslatorScope.createSshBookmarkWarning(
    text: String,
): TextFieldModel.Vl? {
    val value = normalizeSshBookmarkValue(text)
    if (value.isEmpty() || parseSshBookmark(value) != null) {
        return null
    }
    return TextFieldModel.Vl(
        type = TextFieldModel.Vl.Type.WARNING,
        text = translate(Res.string.ssh_bookmark_invalid),
    )
}

/** The bookmark, or `null` if the [text] is blank. */
private fun createSshBookmark(
    text: String,
    initial: DSecret.SshKey.Bookmark?,
): DSecret.SshKey.Bookmark? {
    val url = normalizeSshBookmarkValue(text)
    if (url.isEmpty()) {
        return null
    }
    return DSecret.SshKey.Bookmark(
        name = initial?.name
            ?.takeIf { it.isNotBlank() }
            ?: SSH_BOOKMARK_FIELD_NAME,
        url = url,
    )
}

internal fun createUriWithPreservedSignatures(
    uri: String,
    match: DSecret.Uri.MatchType?,
    initial: DSecret.Uri?,
): DSecret.Uri {
    val signatures = initial
        ?.signatures
        .orEmpty()
        .takeIf { initial?.uri == uri }
        .orEmpty()
    return DSecret.Uri(
        uri = uri,
        match = match,
        signatures = signatures,
    )
}

internal data class CipherLinkPresentationContext(
    val targetsByRemoteId: Map<String, CipherLinkTarget>,
    val appIcons: Boolean,
    val websiteIcons: Boolean,
) {
    fun presentation(remoteCipherId: String): VaultItemPresentation? =
        targetsByRemoteId[remoteCipherId]
            ?.cipher
            ?.toVaultItemPresentation(
                appIcons = appIcons,
                websiteIcons = websiteIcons,
            )
}

internal fun createCipherLinkPresentationContextFlow(
    ciphersFlow: Flow<List<DSecret>>,
    accountIdFlow: Flow<String?>,
    appIconsFlow: Flow<Boolean>,
    websiteIconsFlow: Flow<Boolean>,
    excludedCipherId: String?,
    sharingScope: CoroutineScope,
): Flow<CipherLinkPresentationContext> = combine(
    ciphersFlow,
    accountIdFlow,
    appIconsFlow,
    websiteIconsFlow,
) { ciphers, accountId, appIcons, websiteIcons ->
    CipherLinkPresentationContext(
        targetsByRemoteId = cipherLinkTargetsByRemoteId(
            ciphers = ciphers,
            accountId = accountId,
            excludedCipherId = excludedCipherId,
        ),
        appIcons = appIcons,
        websiteIcons = websiteIcons,
    )
}
    .shareIn(
        scope = sharingScope,
        started = SharingStarted.WhileSubscribed(SHARING_STOP_TIMEOUT_MS),
        replay = 1,
    )

private class AddStateItemLinkFactory(
    private val presentationContextFlow: Flow<CipherLinkPresentationContext>,
) : Foo2Factory<AddStateItem.Link<*>, DSecret.Link> {
    override val type: String = "link"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.data")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.Link?,
    ): AddStateItem.Link<CreateRequest> {
        val remoteCipherIdSink = mutablePersistedFlow<String?>(
            key = "$key.data",
        ) {
            initial?.remoteCipherId
        }

        fun String?.toState(
            context: CipherLinkPresentationContext?,
        ) = AddStateItem.Link.State(
            link = this?.let(DSecret::Link),
            presentation = this?.let { remoteCipherId ->
                context?.presentation(remoteCipherId)
            },
        )

        val stateFlow = combine(
            remoteCipherIdSink,
            presentationContextFlow,
        ) { remoteCipherId, context ->
            remoteCipherId.toState(context)
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                // The link itself is known upfront, only its title has to wait
                // for the ciphers to load. Seeding the state with the link
                // keeps a save that lands before the first emission from
                // silently dropping it.
                initialValue = remoteCipherIdSink.value.toState(context = null),
            )
        return AddStateItem.Link<CreateRequest>(
            id = key,
            state = LocalStateItem(
                flow = stateFlow,
                populator = { state ->
                    val link = state.link
                    // Do not modify the state if the
                    // link does not exist.
                        ?: return@LocalStateItem this
                    val newLinks = canonicalizeCipherLinkIds(
                        (links + link)
                            .map(DSecret.Link::remoteCipherId),
                    )
                        .map(DSecret::Link)
                        .toPersistentList()
                    copy(links = newLinks)
                },
            ),
        )
    }
}

class AddStateItemPasskeyFactory(
) : Foo2Factory<AddStateItem.Passkey<*>, DSecret.Login.Fido2Credentials> {
    @kotlinx.serialization.Serializable
    private data class PasskeyHolder(
        val data: PasskeyData? = null,
    )

    @kotlinx.serialization.Serializable
    private data class PasskeyData(
        val credentialId: String,
        val keyType: String, // public-key
        val keyAlgorithm: String, // ECDSA
        val keyCurve: String, // P-256
        val keyValue: String,
        val rpId: String,
        val rpName: String?,
        val counter: Int?,
        val userHandle: String? = null,
        val userName: String? = null,
        val userDisplayName: String? = null,
        val discoverable: Boolean,
        val creationDate: Instant,
        val prfSecret: String? = null,
        val prfSecretWithoutUv: String? = null,
    )

    private fun PasskeyData.toDomainOrNull(): DSecret.Login.Fido2Credentials? {
        return DSecret.Login.Fido2Credentials(
            credentialId = credentialId,
            keyType = keyType,
            keyAlgorithm = keyAlgorithm,
            keyCurve = keyCurve,
            keyValue = keyValue,
            rpId = rpId,
            rpName = rpName,
            counter = counter,
            userHandle = userHandle,
            userName = userName,
            userDisplayName = userDisplayName,
            discoverable = discoverable,
            creationDate = creationDate,
            prfSecret = prfSecret,
            prfSecretWithoutUv = prfSecretWithoutUv,
        )
    }

    override val type: String = "passkey"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.data")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.Login.Fido2Credentials?,
    ): AddStateItem.Passkey<CreateRequest> {
        val dataKey = "$key.data"
        val dataSink = mutablePersistedFlow(
            dataKey,
            serialize = { json, m: PasskeyHolder ->
                json.encodeToString(m)
            },
            deserialize = { json, m: String ->
                json.decodeFromString(m)
            },
        ) {
            val data = initial?.let {
                PasskeyData(
                    credentialId = it.credentialId,
                    keyType = it.keyType,
                    keyAlgorithm = it.keyAlgorithm,
                    keyCurve = it.keyCurve,
                    keyValue = it.keyValue,
                    rpId = it.rpId,
                    rpName = it.rpName,
                    counter = it.counter,
                    userHandle = it.userHandle,
                    userName = it.userName,
                    userDisplayName = it.userDisplayName,
                    discoverable = it.discoverable,
                    creationDate = it.creationDate,
                    prfSecret = it.prfSecret,
                    prfSecretWithoutUv = it.prfSecretWithoutUv,
                )
            }
            PasskeyHolder(data = data)
        }

        val stateFlow = dataSink
            .map { holder ->
                val passkey = holder.data?.toDomainOrNull()
                AddStateItem.Passkey.State(
                    passkey = passkey,
                )
            }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = AddStateItem.Passkey.State(
                    passkey = null,
                ),
            )
        return AddStateItem.Passkey<CreateRequest>(
            id = key,
            state = LocalStateItem(
                flow = stateFlow,
                populator = { state ->
                    val passkey = state.passkey
                    // Do not modify the state if the
                    // passkey does not exist.
                        ?: return@LocalStateItem this
                    val newFido2Credentials = fido2Credentials.add(passkey)
                    copy(fido2Credentials = newFido2Credentials)
                },
            ),
        )
    }
}

abstract class AddStateItemFieldFactory : Foo2Factory<AddStateItem.Field<*>, DSecret.Field> {
    fun foo(
        key: String,
        flow: StateFlow<AddStateItem.Field.State>,
    ) = AddStateItem.Field<CreateRequest>(
        id = key,
        state = LocalStateItem(
            flow = flow,
            populator = { state ->
                val field = when (state) {
                    is AddStateItem.Field.State.Text -> {
                        val fieldType = if (state.hidden) {
                            DSecret.Field.Type.Hidden
                        } else {
                            DSecret.Field.Type.Text
                        }
                        DSecret.Field(
                            name = state.label.text,
                            value = state.text.text,
                            type = fieldType,
                        )
                    }

                    is AddStateItem.Field.State.Switch -> {
                        DSecret.Field(
                            name = state.label.text,
                            value = state.checked.toString(),
                            type = DSecret.Field.Type.Boolean,
                        )
                    }

                    is AddStateItem.Field.State.LinkedId -> {
                        if (state.value == null) {
                            return@LocalStateItem this
                        }

                        DSecret.Field(
                            name = state.label.text,
                            linkedId = state.value,
                            type = DSecret.Field.Type.Linked,
                        )
                    }
                }
                val newFields = fields.add(field)
                copy(fields = newFields)
            },
        ),
    )
}

class AddStateItemFieldTextFactory(
    private val defaultConcealed: Boolean = false,
) : AddStateItemFieldFactory() {
    override val type: String = if (defaultConcealed) {
        "field.text_concealed"
    } else {
        "field.text"
    }

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.label")
        clearPersistedFlow("$key.text")
        clearPersistedFlow("$key.conceal")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.Field?,
    ): AddStateItem.Field<CreateRequest> {
        val labelHandle = textFieldHandle(
            key = "$key.label",
            initial = initial?.name.orEmpty(),
        )
        val labelHintFlow = ioEffect {
            translate(Res.string.field_label)
        }.asFlow()
        val labelFlow = combine(
            labelHandle.sink,
            labelHintFlow,
        ) { labelCell, labelHint ->
            TextFieldModel(
                text = labelCell.text,
                textRevision = labelCell.revision,
                hint = labelHint,
                onChange = labelHandle::onChange,
                onSetText = labelHandle::setText,
            )
        }

        val textHandle = textFieldHandle(
            key = "$key.text",
            initial = initial?.value.orEmpty(),
        )
        val textHintFlow = ioEffect {
            translate(Res.string.field_value)
        }.asFlow()
        val textFlow = combine(
            textHandle.sink,
            textHintFlow,
        ) { textCell, textHint ->
            TextFieldModel(
                text = textCell.text,
                textRevision = textCell.revision,
                hint = textHint,
                onChange = textHandle::onChange,
                onSetText = textHandle::setText,
            )
        }

        val concealSink = mutablePersistedFlow("$key.conceal") {
            initial?.let { it.type == DSecret.Field.Type.Hidden }
                ?: defaultConcealed
        }

        val actionsConcealItemFlow = concealSink
            .map { conceal ->
                FlatItemAction(
                    id = "addItem.field.concealValue",
                    leading = {
                        val imageVector = if (conceal) {
                            Icons.Outlined.VisibilityOff
                        } else {
                            Icons.Outlined.Visibility
                        }
                        Crossfade(targetState = imageVector) { iv ->
                            IconBox(
                                main = iv,
                            )
                        }
                    },
                    title = TextHolder.Res(Res.string.conceal_value),
                    trailing = {
                        Checkbox(
                            checked = conceal,
                            onCheckedChange = null,
                        )
                    },
                    onClick = {
                        concealSink.value = !conceal
                    },
                )
            }
        val actionsFlow = actionsConcealItemFlow
            .map { concealItem ->
                buildContextItems {
                    this += concealItem
                }
            }

        val stateFlow = combine(
            labelFlow,
            textFlow,
            concealSink,
            actionsFlow,
        ) { labelField, textField, hidden, actions ->
            AddStateItem.Field.State.Text(
                label = labelField,
                text = textField,
                hidden = hidden,
                options = actions,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(1000L),
                initialValue = AddStateItem.Field.State.Text(
                    label = TextFieldModel.empty,
                    text = TextFieldModel.empty,
                ),
            )
        return foo(
            key = key,
            flow = stateFlow,
        )
    }
}

class AddStateItemFieldBooleanFactory : AddStateItemFieldFactory() {
    override val type: String = "field.boolean"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.label")
        clearPersistedFlow("$key.check")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.Field?,
    ): AddStateItem.Field<CreateRequest> {
        val labelHandle = textFieldHandle(
            key = "$key.label",
            initial = initial?.name.orEmpty(),
        )
        val labelFlow = labelHandle.sink.map { labelCell ->
            TextFieldModel(
                text = labelCell.text,
                textRevision = labelCell.revision,
                hint = "Label",
                onChange = labelHandle::onChange,
                onSetText = labelHandle::setText,
            )
        }

        val checkedSink = mutablePersistedFlow("$key.check") {
            initial?.value.toBoolean()
        }

        val stateFlow = combine(
            labelFlow,
            checkedSink,
        ) { label, checked ->
            AddStateItem.Field.State.Switch(
                label = label,
                checked = checked,
                onCheckedChange = checkedSink::value::set,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(1000L),
                initialValue = AddStateItem.Field.State.Switch(
                    label = TextFieldModel.empty,
                ),
            )
        return foo(
            key = key,
            flow = stateFlow,
        )
    }
}

class AddStateItemFieldLinkedIdFactory(
    private val typeFlow: Flow<DSecret.Type>,
) : AddStateItemFieldFactory() {
    override val type: String = "field.linked_id"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.label")
        clearPersistedFlow("$key.linked_id")
    }

    override fun RememberStateFlowScope.add(
        key: String,
        initial: DSecret.Field?,
    ): AddStateItem.Field<CreateRequest> {
        val labelHandle = textFieldHandle(
            key = "$key.label",
            initial = initial?.name.orEmpty(),
        )
        val labelFlow = labelHandle.sink.map { labelCell ->
            TextFieldModel(
                text = labelCell.text,
                textRevision = labelCell.revision,
                hint = "Label",
                onChange = labelHandle::onChange,
                onSetText = labelHandle::setText,
            )
        }

        val valueSink = mutablePersistedFlow("$key.linked_id") {
            initial?.linkedId
        }
        val valueFlow = combine(
            valueSink,
            typeFlow,
        ) { linkedIdOrNull, type ->
            linkedIdOrNull
                ?.takeIf { it.type == type }
                ?: kotlin.run {
                    DSecret.Field.LinkedId.entries
                        .firstOrNull { it.type == type }
                }
        }
        val actionsAll = DSecret.Field.LinkedId.entries
            .map { actionLinkedId ->
                actionLinkedId to FlatItemAction(
                    id = actionLinkedId.name,
                    leading = {
                        val selectedLinkedId by valueFlow.collectAsState(initial = null)
                        RadioButton(
                            selected = selectedLinkedId == actionLinkedId,
                            onClick = null,
                        )
                    },
                    title = actionLinkedId.titleH().wrap(),
                    onClick = {
                        valueSink.value = actionLinkedId
                    },
                )
            }
        val actionsFlow = typeFlow
            .map { type ->
                buildContextItems {
                    actionsAll
                        .forEach { (itemLinkedId, itemAction) ->
                            this += itemAction
                                .takeIf { itemLinkedId.type == type }
                        }
                }
            }
        val stateFlow = combine(
            labelFlow,
            valueFlow,
            actionsFlow,
        ) { label, linkedId, actions ->
            AddStateItem.Field.State.LinkedId(
                label = label,
                value = linkedId,
                actions = actions,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(1000L),
                initialValue = AddStateItem.Field.State.LinkedId(
                    label = TextFieldModel.empty,
                    value = null,
                    actions = persistentListOf(),
                ),
            )
        return foo(
            key = key,
            flow = stateFlow,
        )
    }
}

interface Foo2Factory<T, Default> where T : AddStateItem, T : AddStateItem.HasOptions<T> {
    val type: String

    fun RememberStateFlowScope.add(key: String, initial: Default?): T

    fun RememberStateFlowScope.release(key: String)
}

data class Foo2Type(
    val type: String,
    val name: String,
)

data class Foo2Persistable(
    val key: String,
    val type: String,
) : LeSerializable

data class Foo2InitialState<Argument>(
    val items: List<Item<Argument>>,
) {
    data class Item<Argument>(
        val key: String,
        val type: String,
        val argument: Argument? = null,
    )
}

suspend fun <T, Argument> RememberStateFlowScope.foo3(
    logRepository: LogRepository,
    scope: String,
    initial: List<Argument>,
    initialType: (Argument) -> String,
    confirmationRouteFactory: ConfirmationRouteFactory,
    factories: List<Foo2Factory<T, Argument>>,
    afterList: suspend MutableList<AddStateItem>.() -> Unit,
    extra: suspend FieldBakeryScope<Argument>.() -> Flow<List<AddStateItem>> = {
        flowOf(emptyList())
    },
): Flow<List<AddStateItem>> where T : AddStateItem, T : AddStateItem.HasOptions<T> {
    val initialState = Foo2InitialState(
        items = initial
            .associateBy {
                Uuid.random().toString()
            }
            .map { entry ->
                Foo2InitialState.Item(
                    key = entry.key,
                    type = initialType(entry.value),
                    argument = entry.value,
                )
            },
    )
    logRepository.post("Foo3", "Scope '$scope' with initial ${initial.size} items.")
    return foo<T, Argument>(
        scope = scope,
        confirmationRouteFactory = confirmationRouteFactory,
        initialState = initialState,
        entryAdd = { (key, type), arg ->
            val factory = factories.first { it.type == type }
            with(factory) {
                add(key, arg)
            }
        },
        entryRelease = { (key, type) ->
            val factory = factories.first { it.type == type }
            with(factory) {
                release(key)
            }
        },
        afterList = afterList,
        extra = extra,
    )
        .onEach { l ->
            logRepository.post("Foo3", "Scope '$scope' emit ${l.size}")
        }
}

suspend fun <T, Argument> RememberStateFlowScope.foo2(
    scope: String,
    confirmationRouteFactory: ConfirmationRouteFactory,
    initialState: Foo2InitialState<Argument>,
    factories: List<Foo2Factory<T, Argument>>,
    afterList: suspend MutableList<AddStateItem>.() -> Unit,
    extra: suspend FieldBakeryScope<Argument>.() -> Flow<List<AddStateItem>> = {
        flowOf(emptyList())
    },
): Flow<List<AddStateItem>> where T : AddStateItem, T : AddStateItem.HasOptions<T> {
    return foo<T, Argument>(
        scope = scope,
        confirmationRouteFactory = confirmationRouteFactory,
        initialState = initialState,
        entryAdd = { (key, type), arg ->
            val factory = factories.first { it.type == type }
            with(factory) {
                add(key, arg)
            }
        },
        entryRelease = { (key, type) ->
            val factory = factories.first { it.type == type }
            with(factory) {
                release(key)
            }
        },
        afterList = afterList,
        extra = extra,
    )
}

interface FieldBakeryScope<Argument> {
    fun moveUp(key: String)

    fun moveDown(key: String)

    fun delete(key: String)

    fun add(type: String, arg: Argument?)
}

/**
 * Unlike the other lists, a link can not start out empty: the user has to
 * pick the cipher to link to first, so the add item opens the picker
 * instead of appending a blank entry.
 */
private fun FieldBakeryScope<DSecret.Link>.cipherLinkAddItem(
    scope: RememberStateFlowScope,
    accountIdFlow: Flow<String?>,
    excludedCipherId: String?,
): Flow<List<AddStateItem>> {
    val bakery = this
    return accountIdFlow
        .map { accountId ->
            if (accountId == null) {
                return@map emptyList() // hide add item
            }

            val actions = buildContextItems {
                this += FlatItemAction(
                    id = "addItem.link.add",
                    leading = icon(Icons.Outlined.Link),
                    title = TextHolder.Res(Res.string.cipher_link_picker_action),
                    onClick = {
                        val pickerRoute = CipherLinkPickerRoute(
                            args = CipherLinkPickerRoute.Args(
                                accountId = accountId,
                                excludedCipherId = excludedCipherId,
                            ),
                        )
                        val route = with(scope) {
                            registerRouteResultReceiver(pickerRoute) { result ->
                                if (result is CipherLinkPickerResult.Confirm) {
                                    bakery.add(
                                        type = "link",
                                        arg = DSecret.Link(
                                            remoteCipherId = result.link.remoteCipherId,
                                        ),
                                    )
                                }
                            }
                        }
                        scope.navigate(NavigationIntent.NavigateToRoute(route))
                    },
                )
            }
            listOf(
                AddStateItem.Add(
                    id = "link.add",
                    text = scope.translate(Res.string.list_add),
                    actions = actions,
                ),
            )
        }
}

private fun <Argument> FieldBakeryScope<Argument>.typeBasedAddItem(
    translator: TranslatorScope,
    scope: String,
    typesFlow: Flow<List<Foo2Type>>,
): Flow<List<AddStateItem>> = typesFlow
    .map { types ->
        if (types.isEmpty()) {
            return@map null // hide add item
        }

        val actions = buildContextItems {
            types.forEach { type ->
                this += FlatItemAction(
                    id = "addItem.$scope.add.${type.type}",
                    title = TextHolder.Value(type.name),
                    onClick = ::add
                        .partially1(type.type)
                        .partially1(null),
                )
            }
        }
        AddStateItem.Add(
            id = "$scope.add",
            text = translator.translate(Res.string.list_add),
            actions = actions,
        )
    }
    .map { listOfNotNull(it) }

suspend fun <T, Argument> RememberStateFlowScope.foo(
    // scope name,
    scope: String,
    confirmationRouteFactory: ConfirmationRouteFactory,
    initialState: Foo2InitialState<Argument>,
    entryAdd: RememberStateFlowScope.(Foo2Persistable, Argument?) -> T,
    entryRelease: RememberStateFlowScope.(Foo2Persistable) -> Unit,
    afterList: suspend MutableList<AddStateItem>.() -> Unit,
    extra: suspend FieldBakeryScope<Argument>.() -> Flow<List<AddStateItem>> = {
        flowOf(emptyList())
    },
): Flow<List<AddStateItem>> where T : AddStateItem, T : AddStateItem.HasOptions<T> {
    var inMemoryArguments = initialState
        .items
        .mapNotNull {
            if (it.argument != null) {
                it.key to it.argument
            } else {
                null
            }
        }
        .toMap()
        .toPersistentMap()

    val persistableSink = mutablePersistedFlow("$scope.keys") {
        initialState
            .items
            .map {
                Foo2Persistable(
                    key = it.key,
                    type = it.type,
                )
            }
    }

    fun move(key: String, offset: Int) = persistableSink.update { state ->
        val i = state.indexOfFirst { it.key == key }
        if (
            i == -1 ||
            i + offset < 0 ||
            i + offset >= state.size
        ) {
            return@update state
        }

        val newState = state.toMutableList()
        val item = newState.removeAt(i)
        newState.add(i + offset, item)
        newState
    }

    fun moveUp(key: String) = move(key, offset = -1)

    fun moveDown(key: String) = move(key, offset = 1)

    fun delete(key: String) = persistableSink.update { state ->
        inMemoryArguments = inMemoryArguments.remove(key)

        val i = state.indexOfFirst { it.key == key }
        if (i == -1) return@update state

        val newState = state.toMutableList()
        newState.removeAt(i)
        newState
    }

    fun add(type: String, arg: Argument?) {
        val key = "$scope.items." + Uuid.random().toString()
        // Remember the argument, so we can grab it and construct something
        // persistent from it.
        if (arg != null) {
            inMemoryArguments = inMemoryArguments.put(key, arg)
        }

        val newEntry = Foo2Persistable(
            key = key,
            type = type,
        )
        persistableSink.update { state ->
            state + newEntry
        }
    }

    val scope2 = object : FieldBakeryScope<Argument> {
        override fun moveUp(key: String) = moveUp(key)

        override fun moveDown(key: String) = moveDown(key)

        override fun delete(key: String) = delete(key)

        override fun add(type: String, arg: Argument?) = add(type, arg)
    }

    val keysFlow = persistableSink
        .scan(
            initial = listOf<Foo2Persistable>(),
        ) { state, new ->
            // Find if a new entry has a different
            // type comparing to the old one.
            new.forEach { (key, type) ->
                val existingEntry = state.firstOrNull { it.key == key }
                when (val existingType = existingEntry?.type) {
                    type,
                    null,
                    -> {
                        // Do nothing.
                    }

                    else -> {
                        val item = Foo2Persistable(key, existingType)
                        entryRelease(item)
                    }
                }
            }
            // Clean-up removed entries.
            state.forEach { (key, type) ->
                val removed = new.none { it.key == key }
                if (removed) {
                    val item = Foo2Persistable(key, type)
                    entryRelease(item)
                }
            }

            new
        }
    val itemsFlow = keysFlow
        .map { state ->
            state.mapIndexed { index, entry ->
                val arg = inMemoryArguments[entry.key]
                val item = entryAdd(entry, arg)

                // Appends list-specific options to be able to reorder
                // the list or remove an item.
                val options = buildContextItems(item.options) {
                    if (index > 0) {
                        this += FlatItemAction(
                            id = "addItem.entry.${entry.key}.moveUp",
                            icon = Icons.Outlined.ArrowUpward,
                            title = Res.string.list_move_up.wrap(),
                            onClick = ::moveUp.partially1(entry.key),
                        )
                    }
                    if (index < state.size - 1) {
                        this += FlatItemAction(
                            id = "addItem.entry.${entry.key}.moveDown",
                            icon = Icons.Outlined.ArrowDownward,
                            title = Res.string.list_move_down.wrap(),
                            onClick = ::moveDown.partially1(entry.key),
                        )
                    }
                    this += FlatItemAction(
                        id = "addItem.entry.${entry.key}.remove",
                        icon = Icons.Outlined.DeleteForever,
                        title = Res.string.list_remove.wrap(),
                        danger = true,
                        onClick = onClick {
                            val intent = createConfirmationDialogIntent(
                                confirmationRouteFactory = confirmationRouteFactory,
                                icon = icon(Icons.Outlined.DeleteForever),
                                title = translate(Res.string.list_remove_confirmation_title),
                            ) {
                                delete(entry.key)
                            }
                            navigate(intent)
                        },
                    )
                }
                item.withOptions(options)
            }
        }
    val extraFlow = extra(scope2)
    return combine(
        itemsFlow,
        extraFlow,
    ) { items, customItems ->
        val out = items
            .widen<AddStateItem, T>()
            .toMutableList()
        out += customItems
        afterList(out)
        out
    }
        .shareIn(screenScope, SharingStarted.WhileSubscribed(5000L), replay = 1)
}

private suspend fun RememberStateFlowScope.produceOwnershipFlow(
    args: AddRoute.Args,
    getProfiles: GetProfiles,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getFolders: GetFolders,
    getCiphers: GetCiphers,
): Flow<AddState.Ownership> {
    val ro = args.ownershipRo

    val ownershipHandle = ownershipHandle(
        key = "new_item",
        profilesFlow = getProfiles(),
        ciphersFlow = getCiphers(),
        initialValue = args.initialValue
            ?.let { value ->
                AddItemOwnershipData(
                    accountId = value.accountId,
                    organizationId = value.organizationId,
                    collectionIds = value.collectionIds,
                    folder = kotlin.run {
                        val folderId = value.folderId
                        if (folderId != null) {
                            FolderInfo.Id(folderId)
                        } else {
                            FolderInfo.None
                        }
                    },
                )
            },
        factory = { accountId ->
            AddItemOwnershipData(
                accountId = accountId,
                organizationId = null,
                collectionIds = emptySet(),
                folder = FolderInfo.None,
            )
        },
    )

    return ownershipPickerFlow(
        ownershipFlow = ownershipHandle.stateSink
            .map { data ->
                CreateRequest.Ownership2(
                    accountId = data.accountId,
                    folder = data.folder,
                    organizationId = data.organizationId,
                    collectionIds = data.collectionIds,
                )
            },
        profilesFlow = ownershipHandle.profilesFlow,
        organizationsFlow = getOrganizations(),
        collectionsFlow = getCollections(),
        foldersFlow = getFolders(),
        readOnly = ro,
        onChange = { result ->
            val newState = AddItemOwnershipData(
                accountId = result.accountId,
                organizationId = result.organizationId,
                collectionIds = result.collectionsIds,
                folder = result.folderId,
            )
            ownershipHandle.stateSink.value = newState
        },
    ) { ownership, ui ->
        val data = AddState.Ownership.Data(
            accountId = ownership.accountId,
            folderId = ownership.folder,
            organizationId = ownership.organizationId,
            collectionIds = ownership.collectionIds,
        )
        AddState.Ownership(
            data = data,
            ui = ui,
        )
    }
}

data class TmpLogin(
    val username: AddStateItem.Username<CreateRequest>,
    val password: AddStateItem.Password<CreateRequest>,
    val totp: AddStateItem.Totp<CreateRequest>,
    val items: List<AddStateItem>,
)

data class TmpCard(
    val cardholderName: AddStateItem.Text<CreateRequest>,
    val brand: AddStateItem.Text<CreateRequest>,
    val number: AddStateItem.Text<CreateRequest>,
    val fromDate: AddStateItem.DateMonthYear<CreateRequest>,
    val expDate: AddStateItem.DateMonthYear<CreateRequest>,
    val code: AddStateItem.Text<CreateRequest>,
    val items: List<AddStateItem>,
)

data class TmpIdentity(
    val title: AddStateItem.Text<CreateRequest>,
    val firstName: AddStateItem.Text<CreateRequest>,
    val middleName: AddStateItem.Text<CreateRequest>,
    val lastName: AddStateItem.Text<CreateRequest>,
    val address1: AddStateItem.Text<CreateRequest>,
    val address2: AddStateItem.Text<CreateRequest>,
    val address3: AddStateItem.Text<CreateRequest>,
    val city: AddStateItem.Text<CreateRequest>,
    val state: AddStateItem.Text<CreateRequest>,
    val postalCode: AddStateItem.Text<CreateRequest>,
    val country: AddStateItem.Text<CreateRequest>,
    val company: AddStateItem.Text<CreateRequest>,
    val email: AddStateItem.Text<CreateRequest>,
    val phone: AddStateItem.Text<CreateRequest>,
    val ssn: AddStateItem.Text<CreateRequest>,
    val username: AddStateItem.Text<CreateRequest>,
    val passportNumber: AddStateItem.Text<CreateRequest>,
    val licenseNumber: AddStateItem.Text<CreateRequest>,
    val items: List<AddStateItem>,
)

data class TmpBankAccount(
    val accountType: AddStateItem.Enum<CreateRequest>,
    val items: List<AddStateItem>,
)

data class TmpNote(
    val note: AddStateItem.Note<CreateRequest>,
    val items: List<AddStateItem>,
)

data class TmpSshKey(
    val sshKey: AddStateItem.SshKey<CreateRequest>,
    val items: List<AddStateItem>,
)

private data class TmpGpgKey(
    val gpgKey: AddStateItem.GpgKey<CreateRequest>,
    val saveEnabled: Flow<Boolean>,
    val items: List<AddStateItem>,
)

private suspend fun RememberStateFlowScope.produceLoginState(
    args: AddRoute.Args,
    profileFlow: Flow<DProfile?>,
    copyText: CopyText,
    getTotpCode: GetTotpCode,
    getGravatarUrl: GetGravatarUrl,
    otpMigrationService: OtpMigrationService,
    confirmationRouteFactory: ConfirmationRouteFactory,
): TmpLogin {
    val prefix = "login"

    suspend fun <Item> createItemUsername(
        key: String,
        initialValue: String? = null,
        populator: CreateRequest.(AddStateItem.Username.State) -> CreateRequest,
        factory: (String, LocalStateItem<AddStateItem.Username.State, CreateRequest>) -> Item,
    ) = kotlin.run {
        val id = "$prefix.$key"

        val handle = textFieldHandle(
            key = id,
            initial = initialValue.orEmpty(),
        )
        factory(
            id,
            LocalStateItem(
                flow = profileFlow
                    .map { profile ->
                        val email = profile?.email
                            ?: return@map persistentListOf<String>()
                        persistentListOf(email)
                    }
                    .combine(handle.sink) { autocompleteOptions, cell ->
                        val model = TextFieldModel(
                            text = cell.text,
                            textRevision = cell.revision,
                            autocompleteOptions = autocompleteOptions,
                            onChange = handle::onChange,
                            onSetText = handle::setText,
                        )
                        AddStateItem.Username.State(
                            value = model,
                            type = UsernameVariation2.of(getGravatarUrl, cell.text),
                        )
                    }
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(),
                        initialValue =
                        AddStateItem.Username.State(
                            value = TextFieldModel.empty,
                            type = UsernameVariation2.default,
                        ),
                    ),
                populator = populator,
            ),
        )
    }

    suspend fun <Item> createItem(
        key: String,
        initialValue: String? = null,
        populator: CreateRequest.(TextFieldModel) -> CreateRequest,
        factory: (String, LocalStateItem<TextFieldModel, CreateRequest>) -> Item,
    ) = kotlin.run {
        val id = "$prefix.$key"

        val handle = textFieldHandle(
            key = id,
            initial = initialValue.orEmpty(),
        )
        factory(
            id,
            LocalStateItem(
                flow = handle.sink
                    .map { cell ->
                        TextFieldModel(
                            text = cell.text,
                            textRevision = cell.revision,
                            onChange = handle::onChange,
                            onSetText = handle::setText,
                        )
                    }
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(),
                        initialValue = TextFieldModel.empty,
                    ),
                populator = populator,
            ),
        )
    }

    val login = args.initialValue?.login

    val username = createItemUsername(
        key = "username",
        initialValue = args.username ?: args.autofill?.username ?: login?.username,
        populator = {
            copy(
                login = this.login.copy(
                    username = it.value.text,
                ),
            )
        },
    ) { id, state ->
        AddStateItem.Username(
            id = id,
            state = state,
        )
    }
    val usernameSuggestions = createItem2(
        prefix = prefix,
        key = "username",
        args = args,
        getSuggestion = { it.login?.username },
        selectedFlow = username.state.flow.map { it.value.text },
        onClick = {
            username.state.flow.value.value.onSetText?.invoke(it)
        },
    )
    val password = createItem(
        key = "password",
        initialValue = args.password ?: args.autofill?.password ?: login?.password,
        populator = {
            copy(
                login = this.login.copy(
                    password = it.text,
                ),
            )
        },
    ) { id, state ->
        AddStateItem.Password(
            id = id,
            state = state,
        )
    }
    val passwordSuggestions = createItem2(
        prefix = prefix,
        key = "password",
        args = args,
        getSuggestion = { it.login?.password },
        selectedFlow = password.state.flow.map { it.text },
        concealed = true,
        onClick = {
            password.state.flow.value.onSetText?.invoke(it)
        },
    )

    val totpState = kotlin.run {
        val handle = textFieldHandle(
            key = "totp",
            initial = args.initialValue?.login?.totpRaw.orEmpty(),
        )
        val unsupportedText = translate(Res.string.item_totp_unsupported_text)
        val totpFlow = handle.sink
            .map { it.text }
            .debounce(80L)
            .map(TotpFieldParse::of)
            .onStart {
                val initialState = TotpFieldParse(raw = null)
                emit(initialState)
            }
        val flow = combine(
            handle.sink,
            totpFlow,
        ) { cell, totpParse ->
            val value = TextFieldModel(
                text = cell.text,
                textRevision = cell.revision,
                error = unsupportedText.takeIf { totpParse.isUnsupported(cell.text) },
                onChange = handle::onChange,
                onSetText = handle::setText,
            )
            val totp = totpParse.token
            AddStateItem.Totp.State(
                value = value,
                copyText = copyText,
                onScanned = { uri ->
                    onTotpScanned(
                        uri = uri,
                        otpMigrationService = otpMigrationService,
                        confirmationRouteFactory = confirmationRouteFactory,
                        onPicked = handle::setText,
                    )
                },
                totpToken = totp,
            )
        }
        LocalStateItem<AddStateItem.Totp.State, CreateRequest>(
            flow = flow
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(),
                    initialValue = AddStateItem.Totp.State(
                        value = TextFieldModel.empty,
                        copyText = copyText,
                        totpToken = null,
                    ),
                ),
            populator = {
                this.copy(
                    login = this.login.copy(
                        totp = it.value.text,
                    ),
                )
            },
        )
    }
    val totp = AddStateItem.Totp(
        id = "$prefix.totp",
        state = totpState,
    )
    val totpSuggestions = createItem2(
        prefix = prefix,
        key = "totp",
        args = args,
        getSuggestion = { it.login?.totpRaw },
        selectedFlow = totp.state.flow.map { it.value.text },
        concealed = true,
        onClick = {
            totp.state.flow.value.value.onSetText?.invoke(it)
        },
    )

    val items = listOfNotNull<AddStateItem>(
        username,
        usernameSuggestions,
        password,
        passwordSuggestions,
        totp,
        totpSuggestions,
    )
    return TmpLogin(
        username = username,
        password = password,
        totp = totp,
        items = items,
    )
}

private suspend fun RememberStateFlowScope.produceCardState(
    args: AddRoute.Args,
): TmpCard {
    val prefix = "card"

    suspend fun <Item> RememberStateFlowScope.createItem2(
        prefix: String,
        key: String,
        initialMonth: String? = null,
        initialYear: String? = null,
        populator: CreateRequest.(AddStateItem.DateMonthYear.State) -> CreateRequest,
        factory: (String, LocalStateItem<AddStateItem.DateMonthYear.State, CreateRequest>) -> Item,
    ): Item {
        val id = "$prefix.$key"

        val monthHandle = textFieldHandle(
            key = "$id.month",
            initial = initialMonth.orEmpty(),
        )
        val monthFlow = monthHandle.sink
            .map { cell ->
                val model = TextFieldModel(
                    text = cell.text,
                    textRevision = cell.revision,
                    onChange = monthHandle::onChange,
                    onSetText = monthHandle::setText,
                )
                model
            }

        val yearHandle = textFieldHandle(
            key = "$id.year",
            initial = initialYear.orEmpty(),
        )
        val yearFlow = yearHandle.sink
            .map { cell ->
                val model = TextFieldModel(
                    text = cell.text,
                    textRevision = cell.revision,
                    onChange = yearHandle::onChange,
                    onSetText = yearHandle::setText,
                )
                model
            }

        return factory(
            id,
            LocalStateItem(
                flow = combine(
                    monthFlow,
                    yearFlow,
                ) { month, year ->
                    AddStateItem.DateMonthYear.State(
                        month = month,
                        year = year,
                        onClick = {
                            val route = registerRouteResultReceiver(
                                DatePickerRoute(
                                    DatePickerRoute.Args(
                                        month = month.text.toIntOrNull(),
                                        year = year.text.toIntOrNull(),
                                    ),
                                ),
                            ) { result ->
                                if (result is DatePickerResult.Confirm) {
                                    val (monthValue, yearValue) = result.toMonthAndYearStrings()
                                    monthHandle.setText(monthValue)
                                    yearHandle.setText(yearValue)
                                }
                            }
                            val intent = NavigationIntent.NavigateToRoute(route)
                            navigate(intent)
                        },
                    )
                }
                    .persistingStateIn(
                        scope = screenScope,
                        started = SharingStarted.WhileSubscribed(),
                        initialValue = AddStateItem.DateMonthYear.State(
                            month = TextFieldModel.empty,
                            year = TextFieldModel.empty,
                            onClick = {
                                val route = registerRouteResultReceiver(
                                    DatePickerRoute(
                                        DatePickerRoute.Args(),
                                    ),
                                ) {
                                }
                                val intent = NavigationIntent.NavigateToRoute(route)
                                navigate(intent)
                            },
                        ),
                    ),
                populator = populator,
            ),
        )
    }

    suspend fun RememberStateFlowScope.createItem2(
        prefix: String,
        key: String,
        label: String,
        initialMonth: String? = null,
        initialYear: String? = null,
        populator: CreateRequest.(AddStateItem.DateMonthYear.State) -> CreateRequest,
    ) = createItem2(
        prefix = prefix,
        key = key,
        initialMonth = initialMonth,
        initialYear = initialYear,
        populator = populator,
    ) { id, state ->
        AddStateItem.DateMonthYear(
            id = id,
            state = state,
            label = label,
        )
    }

    suspend fun createItem(
        key: String,
        label: String? = null,
        hint: String? = null,
        initialValue: String? = null,
        singleLine: Boolean = false,
        autocompleteOptions: ImmutableList<String> = persistentListOf(),
        keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
        visualTransformation: VisualTransformation = VisualTransformation.None,
        lens: Lens<CreateRequest, String?>,
    ) = createItem<CreateRequest>(
        prefix = prefix,
        key = key,
        label = label,
        hint = hint,
        initialValue = initialValue,
        singleLine = singleLine,
        autocompleteOptions = autocompleteOptions,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        populator = {
            lens.set(this, it.value.text)
        },
    )

    val ff2 = "\\D".toRegex()

    suspend fun createItem4(
        key: String,
        label: String? = null,
        initialValue: String? = null,
        autocompleteOptions: ImmutableList<String> = persistentListOf(),
        keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
        visualTransformation: VisualTransformation = VisualTransformation.None,
        lens: Lens<CreateRequest, String?>,
    ) = kotlin.run {
        val id = "$prefix.$key"

        val handle = textFieldHandle(
            key = id,
            initial = initialValue.orEmpty(),
        )
        val state2 = LocalStateItem<AddStateItem.Text.State, CreateRequest>(
            flow = handle.sink
                .map { cell ->
                    val isValid = kotlin.run {
                        val n = cell.text.replace(ff2, "")
                        if (n.isBlank()) {
                            return@run true
                        }
                        val luhn by lazy {
                            validLuhn(n)
                        }
                        val t = creditCards
                            .asSequence()
                            // Use eager pattern to detect card type even if
                            // the user hasn't finished typing.
                            .filter { creditCardType ->
                                val result = creditCardType.eagerPattern.find(n)
                                result?.groups?.isNotEmpty() == true
                            }
                            .filter { creditCardType ->
                                if (n.length < creditCardType.digits.first) {
                                    // This card could still be this type.
                                    true
                                } else if (n.length in creditCardType.digits) {
                                    // This card must pass strict regex.
                                    creditCardType.pattern.matches(n) &&
                                            (!creditCardType.luhn || luhn)
                                } else {
                                    false
                                }
                            }
                            .firstOrNull()
                        t != null
                    }
                    val badge = if (!isValid) {
                        TextFieldModel.Vl(
                            type = TextFieldModel.Vl.Type.WARNING,
                            text = translate(Res.string.error_invalid_card_number),
                        )
                    } else {
                        null
                    }

                    val model = TextFieldModel(
                        text = cell.text,
                        textRevision = cell.revision,
                        hint = "4111 1111 1111 1111",
                        vl = badge,
                        autocompleteOptions = autocompleteOptions,
                        onChange = handle::onChange,
                        onSetText = handle::setText,
                    )
                    AddStateItem.Text.State(
                        value = model,
                        label = label,
                        singleLine = true,
                        keyboardOptions = keyboardOptions,
                        visualTransformation = visualTransformation,
                    )
            }
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(),
                    initialValue = AddStateItem.Text.State(
                        value = TextFieldModel.empty,
                        label = label,
                    ),
                ),
            populator = {
                lens.set(this, it.value.text)
            },
        )
        return@run AddStateItem.Text(
            id = id,
            state = state2,
        )
    }

    val card = args.initialValue?.card
    val number = createItem4(
        key = "number",
        label = translate(Res.string.card_number),
        initialValue = card?.number,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Number,
        ),
        visualTransformation = GenericSeparatorVisualTransformation(),
        lens = CreateRequest.card.number,
    )
    val ff = number.state.flow
        .map { state ->
            val n = state.value.text.replace(ff2, "")
            val t = creditCards
                .asSequence()
                // Use eager pattern to detect card type even if
                // the user hasn't finished typing.
                .filter { creditCardType ->
                    val result = creditCardType.eagerPattern.find(n)
                    result?.groups?.isNotEmpty() == true
                }
                .filter { creditCardType ->
                    if (n.length < creditCardType.digits.first) {
                        // This card could still be this type.
                        true
                    } else if (n.length in creditCardType.digits) {
                        // This card must pass strict regex.
                        creditCardType.pattern.matches(n)
                    } else {
                        false
                    }
                }
                .firstOrNull()
            t
        }

    val numberSuggestions = createItem2Txt(
        prefix = prefix,
        key = "number",
        args = args,
        getSuggestion = { it.card?.number },
        field = number,
    )
    val cardholderName = createItem(
        key = "cardholderName",
        label = translate(Res.string.cardholder_name),
        initialValue = card?.cardholderName,
        singleLine = true,
        lens = CreateRequest.card.cardholderName,
    )
    val cardholderNameSuggestions = createItem2Txt(
        prefix = prefix,
        key = "cardholderName",
        args = args,
        getSuggestion = { it.card?.cardholderName },
        field = cardholderName,
    )
    val brandAutocompleteVariants = creditCards
        .asSequence()
        .map { type -> type.name }
        .toPersistentList()
    val brand = createItem(
        key = "brand",
        label = translate(Res.string.card_type),
        initialValue = card?.brand,
        singleLine = true,
        hint = brandAutocompleteVariants
            .firstOrNull(),
        autocompleteOptions = brandAutocompleteVariants,
        lens = CreateRequest.card.brand,
    )
    val brandSuggestions = createItem2Txt(
        prefix = prefix,
        key = "brand",
        args = args,
        getSuggestion = { it.card?.brand },
        field = brand,
    )
    val fromDate = createItem2(
        prefix = prefix,
        key = "from",
        label = translate(Res.string.valid_from),
        initialMonth = card?.fromMonth,
        initialYear = card?.fromYear,
        populator = {
            var out = this
            out = CreateRequest.card.fromMonth.set(out, it.month.text)
            out = CreateRequest.card.fromYear.set(out, it.year.text)
            out
        },
    )
//    val fromMonth = createItem(
//        key = "fromMonth",
//        label = "From month",
//        initialValue = card?.fromMonth,
//        lens = CreateRequest.card.fromMonth,
//    )
//    val fromMonthSuggestions = createItem2Txt(
//        prefix = prefix,
//        key = "fromMonth",
//        args = args,
//        getSuggestion = { it.card?.fromMonth },
//        field = fromMonth,
//    )
//    val fromYear = createItem(
//        key = "fromYear",
//        label = "From year",
//        initialValue = card?.fromYear,
//        lens = CreateRequest.card.fromYear,
//    )
//    val fromYearSuggestions = createItem2Txt(
//        prefix = prefix,
//        key = "fromYear",
//        args = args,
//        getSuggestion = { it.card?.fromYear },
//        field = fromYear,
//    )
    val expDate = createItem2(
        prefix = prefix,
        key = "exp",
        label = translate(Res.string.expiry_date),
        initialMonth = card?.expMonth,
        initialYear = card?.expYear,
        populator = {
            var out = this
            out = CreateRequest.card.expMonth.set(out, it.month.text)
            out = CreateRequest.card.expYear.set(out, it.year.text)
            out
        },
    )
//    val expMonth = createItem(
//        key = "expMonth",
//        label = "Exp month",
//        initialValue = card?.expMonth,
//        lens = CreateRequest.card.expMonth,
//    )
//    val expMonthSuggestions = createItem2Txt(
//        prefix = prefix,
//        key = "expMonth",
//        args = args,
//        getSuggestion = { it.card?.expMonth },
//        field = expMonth,
//    )
//    val expYear = createItem(
//        key = "expYear",
//        label = "Exp year",
//        initialValue = card?.expYear,
//        lens = CreateRequest.card.expYear,
//    )
//    val expYearSuggestions = createItem2Txt(
//        prefix = prefix,
//        key = "expYear",
//        args = args,
//        getSuggestion = { it.card?.expYear },
//        field = expYear,
//    )
    val code = createItem(
        key = "code",
        label = translate(Res.string.card_cvv),
        hint = "111",
        initialValue = card?.code,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Number,
        ),
        lens = CreateRequest.card.code,
    )
    val codeSuggestions = createItem2Txt(
        prefix = prefix,
        key = "code",
        args = args,
        getSuggestion = { it.card?.code },
        field = code,
    )
    return TmpCard(
        cardholderName = cardholderName,
        brand = brand,
        number = number,
        fromDate = fromDate,
        expDate = expDate,
        code = code,
        items = listOfNotNull<AddStateItem>(
            number,
            numberSuggestions,
            brand,
            brandSuggestions,
            code,
            codeSuggestions,
            expDate,
            //fromDate,
            cardholderName,
            cardholderNameSuggestions,
        ),
    )
}

class GenericSeparatorVisualTransformation : VisualTransformation {
    private val offsetMapping = object : OffsetMapping {
        override fun originalToTransformed(offset: Int): Int =
            offset + offset.minus(1).div(4)

        override fun transformedToOriginal(offset: Int): Int =
            when (offset) {
                in 0..4 -> offset
                else -> offset - offset.div(5)
            }
    }

    override fun filter(text: AnnotatedString): TransformedText {
        val formatted = text.text
            .chunked(4)
            .joinToString(" ")
        return TransformedText(
            text = AnnotatedString(text = formatted),
            offsetMapping,
        )
    }
}

private suspend fun RememberStateFlowScope.produceIdentityState(
    args: AddRoute.Args,
): TmpIdentity {
    val prefix = "identity"

    suspend fun createItem(
        key: String,
        label: String? = null,
        initialValue: String? = null,
        singleLine: Boolean = false,
        autocompleteOptions: ImmutableList<String> = persistentListOf(),
        keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
        lens: Lens<CreateRequest, String?>,
    ) = createItem<CreateRequest>(
        prefix = prefix,
        key = key,
        label = label,
        initialValue = initialValue,
        singleLine = singleLine,
        autocompleteOptions = autocompleteOptions,
        keyboardOptions = keyboardOptions,
        populator = {
            lens.set(this, it.value.text)
        },
    )

    val identity = args.initialValue?.identity
    val title = createItem(
        key = "title",
        label = translate(Res.string.identity_title),
        initialValue = identity?.title,
        singleLine = true,
        lens = CreateRequest.identity.title,
    )
    val titleSuggestions = createItem2Txt(
        prefix = prefix,
        key = "title",
        args = args,
        getSuggestion = { it.identity?.title },
        field = title,
    )
    val firstName = createItem(
        key = "firstName",
        label = translate(Res.string.identity_first_name),
        initialValue = identity?.firstName ?: args.autofill?.personName,
        singleLine = true,
        lens = CreateRequest.identity.firstName,
    )
    val firstNameSuggestions = createItem2Txt(
        prefix = prefix,
        key = "firstName",
        args = args,
        getSuggestion = { it.identity?.firstName },
        field = firstName,
    )
    val middleName = createItem(
        key = "middleName",
        label = translate(Res.string.identity_middle_name),
        initialValue = identity?.middleName,
        singleLine = true,
        lens = CreateRequest.identity.middleName,
    )
    val middleNameSuggestions = createItem2Txt(
        prefix = prefix,
        key = "middleName",
        args = args,
        getSuggestion = { it.identity?.middleName },
        field = middleName,
    )
    val lastName = createItem(
        key = "lastName",
        label = translate(Res.string.identity_last_name),
        initialValue = identity?.lastName,
        singleLine = true,
        lens = CreateRequest.identity.lastName,
    )
    val lastNameSuggestions = createItem2Txt(
        prefix = prefix,
        key = "lastName",
        args = args,
        getSuggestion = { it.identity?.lastName },
        field = lastName,
    )
    val address1 = createItem(
        key = "address1",
        label = translate(Res.string.address1),
        initialValue = identity?.address1,
        singleLine = true,
        lens = CreateRequest.identity.address1,
    )
    val address1Suggestions = createItem2Txt(
        prefix = prefix,
        key = "address1",
        args = args,
        getSuggestion = { it.identity?.address1 },
        field = address1,
    )
    val address2 = createItem(
        key = "address2",
        label = translate(Res.string.address2),
        initialValue = identity?.address2,
        singleLine = true,
        lens = CreateRequest.identity.address2,
    )
    val address2Suggestions = createItem2Txt(
        prefix = prefix,
        key = "address2",
        args = args,
        getSuggestion = { it.identity?.address2 },
        field = address2,
    )
    val address3 = createItem(
        key = "address3",
        label = translate(Res.string.address3),
        initialValue = identity?.address3,
        singleLine = true,
        lens = CreateRequest.identity.address3,
    )
    val address3Suggestions = createItem2Txt(
        prefix = prefix,
        key = "address3",
        args = args,
        getSuggestion = { it.identity?.address3 },
        field = address3,
    )
    val city = createItem(
        key = "city",
        label = translate(Res.string.city),
        initialValue = identity?.city,
        singleLine = true,
        lens = CreateRequest.identity.city,
    )
    val citySuggestions = createItem2Txt(
        prefix = prefix,
        key = "city",
        args = args,
        getSuggestion = { it.identity?.city },
        field = city,
    )
    val state = createItem(
        key = "state",
        label = translate(Res.string.state),
        initialValue = identity?.state,
        singleLine = true,
        lens = CreateRequest.identity.state,
    )
    val stateSuggestions = createItem2Txt(
        prefix = prefix,
        key = "state",
        args = args,
        getSuggestion = { it.identity?.state },
        field = state,
    )
    val postalCode = createItem(
        key = "postalCode",
        label = translate(Res.string.postal_code),
        initialValue = identity?.postalCode,
        singleLine = true,
        lens = CreateRequest.identity.postalCode,
    )
    val postalCodeSuggestions = createItem2Txt(
        prefix = prefix,
        key = "postalCode",
        args = args,
        getSuggestion = { it.identity?.postalCode },
        field = postalCode,
    )
    val country = createItem(
        key = "country",
        label = translate(Res.string.country),
        initialValue = identity?.country,
        singleLine = true,
        lens = CreateRequest.identity.country,
    )
    val countrySuggestions = createItem2Txt(
        prefix = prefix,
        key = "country",
        args = args,
        getSuggestion = { it.identity?.country },
        field = country,
    )
    val company = createItem(
        key = "company",
        label = translate(Res.string.company),
        initialValue = identity?.company,
        singleLine = true,
        lens = CreateRequest.identity.company,
    )
    val companySuggestions = createItem2Txt(
        prefix = prefix,
        key = "company",
        args = args,
        getSuggestion = { it.identity?.company },
        field = company,
    )
    val email = createItem(
        key = "email",
        label = translate(Res.string.email),
        initialValue = args.autofill?.email ?: identity?.email,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
        ),
        lens = CreateRequest.identity.email,
    )
    val emailSuggestions = createItem2Txt(
        prefix = prefix,
        key = "email",
        args = args,
        getSuggestion = { it.identity?.email },
        field = email,
    )
    val phone = createItem(
        key = "phone",
        label = translate(Res.string.phone_number),
        initialValue = args.autofill?.phone ?: identity?.phone,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Phone,
        ),
        lens = CreateRequest.identity.phone,
    )
    val phoneSuggestions = createItem2Txt(
        prefix = prefix,
        key = "phone",
        args = args,
        getSuggestion = { it.identity?.phone },
        field = phone,
    )
    val ssn = createItem(
        key = "ssn",
        label = translate(Res.string.ssn),
        initialValue = identity?.ssn,
        singleLine = true,
        lens = CreateRequest.identity.ssn,
    )
    val ssnSuggestions = createItem2Txt(
        prefix = prefix,
        key = "ssn",
        args = args,
        getSuggestion = { it.identity?.ssn },
        field = ssn,
    )
    val username = createItem(
        key = "username",
        label = translate(Res.string.username),
        initialValue = args.autofill?.username ?: identity?.username,
        singleLine = true,
        lens = CreateRequest.identity.username,
    )
    val usernameSuggestions = createItem2Txt(
        prefix = prefix,
        key = "username",
        args = args,
        getSuggestion = { it.identity?.username },
        field = username,
    )
    val passportNumber = createItem(
        key = "passportNumber",
        label = translate(Res.string.passport_number),
        initialValue = identity?.passportNumber,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
        ),
        lens = CreateRequest.identity.passportNumber,
    )
    val passportNumberSuggestions = createItem2Txt(
        prefix = prefix,
        key = "passportNumber",
        args = args,
        getSuggestion = { it.identity?.passportNumber },
        field = passportNumber,
    )
    val licenseNumber = createItem(
        key = "licenseNumber",
        label = translate(Res.string.license_number),
        initialValue = identity?.licenseNumber,
        singleLine = true,
        lens = CreateRequest.identity.licenseNumber,
    )
    val licenseNumberSuggestions = createItem2Txt(
        prefix = prefix,
        key = "licenseNumber",
        args = args,
        getSuggestion = { it.identity?.licenseNumber },
        field = licenseNumber,
    )
    return TmpIdentity(
        title = title,
        firstName = firstName,
        middleName = middleName,
        lastName = lastName,
        address1 = address1,
        address2 = address2,
        address3 = address3,
        city = city,
        state = state,
        postalCode = postalCode,
        country = country,
        company = company,
        email = email,
        phone = phone,
        ssn = ssn,
        username = username,
        passportNumber = passportNumber,
        licenseNumber = licenseNumber,
        items = listOfNotNull<AddStateItem>(
            title,
            titleSuggestions,
            firstName,
            firstNameSuggestions,
            middleName,
            middleNameSuggestions,
            lastName,
            lastNameSuggestions,
            AddStateItem.Section(
                id = "identity.section.address",
            ),
            address1,
            address1Suggestions,
            address2,
            address2Suggestions,
            address3,
            address3Suggestions,
            city,
            citySuggestions,
            state,
            stateSuggestions,
            postalCode,
            postalCodeSuggestions,
            country,
            countrySuggestions,
            AddStateItem.Section(
                id = "identity.section.misc",
            ),
            email,
            emailSuggestions,
            phone,
            phoneSuggestions,
            ssn,
            ssnSuggestions,
            username,
            usernameSuggestions,
            company,
            companySuggestions,
            passportNumber,
            passportNumberSuggestions,
            licenseNumber,
            licenseNumberSuggestions,
        ),
    )
}

private const val BANK_ACCOUNT_PREFIX = "bankAccount"

internal suspend fun RememberStateFlowScope.produceBankAccountState(
    args: AddRoute.Args,
): TmpBankAccount {
    val bankName = createBankAccountTextItems(
        args = args,
        key = "bankName",
        label = Res.string.bank_account_bank_name,
        lens = CreateRequest.bankAccount.bankName,
    ) { it.bankName }
    val nameOnAccount = createBankAccountTextItems(
        args = args,
        key = "nameOnAccount",
        label = Res.string.bank_account_name_on_account,
        lens = CreateRequest.bankAccount.nameOnAccount,
    ) { it.nameOnAccount }
    val accountType = createBankAccountTypeItem(
        args = args,
    )
    val numbers = createBankAccountNumberItems(
        args = args,
    )
    return TmpBankAccount(
        accountType = accountType,
        items = bankName + nameOnAccount + accountType + numbers,
    )
}

/**
 * The numbers and codes of a bank account. They stay text, so
 * leading zeros survive.
 */
private suspend fun RememberStateFlowScope.createBankAccountNumberItems(
    args: AddRoute.Args,
): List<AddStateItem> {
    val numberKeyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Number)
    val codeKeyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
    val accountNumber = createBankAccountTextItems(
        args = args,
        key = "accountNumber",
        label = Res.string.bank_account_number,
        lens = CreateRequest.bankAccount.accountNumber,
        keyboardOptions = numberKeyboardOptions,
    ) { it.accountNumber }
    val routingNumber = createBankAccountTextItems(
        args = args,
        key = "routingNumber",
        label = Res.string.bank_account_routing_number,
        lens = CreateRequest.bankAccount.routingNumber,
        keyboardOptions = numberKeyboardOptions,
    ) { it.routingNumber }
    val branchNumber = createBankAccountTextItems(
        args = args,
        key = "branchNumber",
        label = Res.string.bank_account_branch_number,
        lens = CreateRequest.bankAccount.branchNumber,
        keyboardOptions = numberKeyboardOptions,
    ) { it.branchNumber }
    val pin = createBankAccountTextItems(
        args = args,
        key = "pin",
        label = Res.string.bank_account_pin,
        lens = CreateRequest.bankAccount.pin,
        keyboardOptions = numberKeyboardOptions,
    ) { it.pin }
    val swiftCode = createBankAccountTextItems(
        args = args,
        key = "swiftCode",
        label = Res.string.bank_account_swift_code,
        lens = CreateRequest.bankAccount.swiftCode,
        keyboardOptions = codeKeyboardOptions,
    ) { it.swiftCode }
    val iban = createBankAccountTextItems(
        args = args,
        key = "iban",
        label = Res.string.bank_account_iban,
        lens = CreateRequest.bankAccount.iban,
        keyboardOptions = codeKeyboardOptions,
    ) { it.iban }
    val bankContactPhone = createBankAccountTextItems(
        args = args,
        key = "bankContactPhone",
        label = Res.string.bank_account_phone,
        lens = CreateRequest.bankAccount.bankContactPhone,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Phone),
    ) { it.bankContactPhone }
    return accountNumber + routingNumber + branchNumber + pin + swiftCode + iban + bankContactPhone
}

/**
 * A text field of a bank account, followed by the values of the
 * other items when merging.
 */
private suspend fun RememberStateFlowScope.createBankAccountTextItems(
    args: AddRoute.Args,
    key: String,
    label: StringResource,
    lens: Lens<CreateRequest, String?>,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    getValue: (DSecret.BankAccount) -> String?,
): List<AddStateItem> {
    val field = createItem<CreateRequest>(
        prefix = BANK_ACCOUNT_PREFIX,
        key = key,
        label = translate(label),
        initialValue = args.initialValue?.bankAccount?.let(getValue),
        singleLine = true,
        keyboardOptions = keyboardOptions,
        populator = {
            lens.set(this, it.value.text)
        },
    )
    val suggestions = createItem2Txt(
        prefix = BANK_ACCOUNT_PREFIX,
        key = key,
        args = args,
        getSuggestion = { it.bankAccount?.let(getValue) },
        field = field,
    )
    return listOfNotNull(field, suggestions)
}

/**
 * The account type of a bank account: none, one of the types
 * Bitwarden offers, or the text already on the item, which stays
 * an option.
 */
private suspend fun RememberStateFlowScope.createBankAccountTypeItem(
    args: AddRoute.Args,
): AddStateItem.Enum<CreateRequest> {
    val id = "$BANK_ACCOUNT_PREFIX.accountType"
    // Blank text stands for no account type.
    val initialValue = args.initialValue?.bankAccount?.accountType.orEmpty()
    val sink = mutablePersistedFlow(id) {
        initialValue
    }
    val options = buildList {
        add("")
        addAll(bankAccountTypes)
        if (initialValue.isNotBlank() && initialValue !in bankAccountTypes) {
            add(initialValue)
        }
    }
    val state = LocalStateItem<AddStateItem.Enum.State, CreateRequest>(
        flow = sink
            .map { value ->
                val dropdown = buildContextItems {
                    section {
                        this += options.map { option ->
                            FlatItemAction(
                                id = "$id.$option",
                                title = option
                                    .takeIf { it.isNotBlank() }
                                    ?.let(::bankAccountTypeTitle)
                                    ?: Res.string.none.wrap(),
                                selected = option == value,
                                onClick = sink::value::set
                                    .partially1(option),
                            )
                        }
                    }
                }
                AddStateItem.Enum.State(
                    data = value,
                    value = value
                        .takeIf { it.isNotBlank() }
                        ?.let { translate(bankAccountTypeTitle(it)) }
                        .orEmpty(),
                    dropdown = dropdown,
                )
            }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = AddStateItem.Enum.State(),
            ),
        populator = { state ->
            val accountType = (state.data as? String)
                ?.takeIf { it.isNotBlank() }
            CreateRequest.bankAccount.accountType.set(this, accountType)
        },
    )
    return AddStateItem.Enum(
        id = id,
        label = translate(Res.string.bank_account_type),
        state = state,
    )
}

private const val DRIVERS_LICENSE_PREFIX = "driversLicense"

/**
 * The fields of a driver's license, in the order Bitwarden shows
 * them.
 */
internal suspend fun RememberStateFlowScope.produceDriversLicenseState(
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
): List<AddStateItem> {
    val codeKeyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
    val names = createDriversLicenseNameItems(
        args = args,
    )
    val licenseNumber = createDriversLicenseTextItems(
        args = args,
        key = "licenseNumber",
        label = Res.string.license_number,
        lens = CreateRequest.driversLicense.licenseNumber,
        keyboardOptions = codeKeyboardOptions,
    ) { it.licenseNumber }
    val dateOfBirth = createDriversLicenseDateItem(
        args = args,
        dateFormatter = dateFormatter,
        key = "dateOfBirth",
        label = Res.string.date_of_birth,
        lens = CreateRequest.driversLicense.dateOfBirth,
    ) { it.dateOfBirth }
    val issuing = createDriversLicenseIssuingItems(
        args = args,
        dateFormatter = dateFormatter,
    )
    val licenseClass = createDriversLicenseTextItems(
        args = args,
        key = "licenseClass",
        label = Res.string.drivers_license_class,
        lens = CreateRequest.driversLicense.licenseClass,
        keyboardOptions = codeKeyboardOptions,
    ) { it.licenseClass }
    return names + licenseNumber + dateOfBirth + issuing + licenseClass
}

private suspend fun RememberStateFlowScope.createDriversLicenseNameItems(
    args: AddRoute.Args,
): List<AddStateItem> {
    val firstName = createDriversLicenseTextItems(
        args = args,
        key = "firstName",
        label = Res.string.identity_first_name,
        lens = CreateRequest.driversLicense.firstName,
    ) { it.firstName }
    val middleName = createDriversLicenseTextItems(
        args = args,
        key = "middleName",
        label = Res.string.identity_middle_name,
        lens = CreateRequest.driversLicense.middleName,
    ) { it.middleName }
    val lastName = createDriversLicenseTextItems(
        args = args,
        key = "lastName",
        label = Res.string.identity_last_name,
        lens = CreateRequest.driversLicense.lastName,
    ) { it.lastName }
    return firstName + middleName + lastName
}

/**
 * Where and when the license was issued, and when it expires.
 */
private suspend fun RememberStateFlowScope.createDriversLicenseIssuingItems(
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
): List<AddStateItem> {
    val issuingCountry = createDriversLicenseTextItems(
        args = args,
        key = "issuingCountry",
        label = Res.string.issuing_country,
        lens = CreateRequest.driversLicense.issuingCountry,
    ) { it.issuingCountry }
    val issuingState = createDriversLicenseTextItems(
        args = args,
        key = "issuingState",
        label = Res.string.drivers_license_issuing_state,
        lens = CreateRequest.driversLicense.issuingState,
    ) { it.issuingState }
    val issuingAuthority = createDriversLicenseTextItems(
        args = args,
        key = "issuingAuthority",
        label = Res.string.issuing_authority,
        lens = CreateRequest.driversLicense.issuingAuthority,
    ) { it.issuingAuthority }
    val issueDate = createDriversLicenseDateItem(
        args = args,
        dateFormatter = dateFormatter,
        key = "issueDate",
        label = Res.string.issue_date,
        lens = CreateRequest.driversLicense.issueDate,
    ) { it.issueDate }
    val expirationDate = createDriversLicenseDateItem(
        args = args,
        dateFormatter = dateFormatter,
        key = "expirationDate",
        label = Res.string.expiration_date,
        lens = CreateRequest.driversLicense.expirationDate,
    ) { it.expirationDate }
    return issuingCountry + issuingState + issuingAuthority + issueDate + expirationDate
}

/**
 * A text field of a driver's license, followed by the values of the
 * other items when merging.
 */
private suspend fun RememberStateFlowScope.createDriversLicenseTextItems(
    args: AddRoute.Args,
    key: String,
    label: StringResource,
    lens: Lens<CreateRequest, String?>,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    getValue: (DSecret.DriversLicense) -> String?,
): List<AddStateItem> {
    val field = createItem<CreateRequest>(
        prefix = DRIVERS_LICENSE_PREFIX,
        key = key,
        label = translate(label),
        initialValue = args.initialValue?.driversLicense?.let(getValue),
        singleLine = true,
        keyboardOptions = keyboardOptions,
        populator = {
            lens.set(this, it.value.text)
        },
    )
    val suggestions = createItem2Txt(
        prefix = DRIVERS_LICENSE_PREFIX,
        key = key,
        args = args,
        getSuggestion = { it.driversLicense?.let(getValue) },
        field = field,
    )
    return listOfNotNull(field, suggestions)
}

/**
 * A date of a driver's license. Bitwarden keeps only a full
 * `YYYY-MM-DD` date, so the picker writes that.
 */
private suspend fun RememberStateFlowScope.createDriversLicenseDateItem(
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
    key: String,
    label: StringResource,
    lens: Lens<CreateRequest, String?>,
    getValue: (DSecret.DriversLicense) -> String?,
): AddStateItem.Date<CreateRequest> = AddStateItem.Date.produceItem(
    key = "$DRIVERS_LICENSE_PREFIX.$key",
    label = translate(label),
    initialValue = args.initialValue?.driversLicense?.let(getValue),
    dateFormatter = dateFormatter,
    populator = { value ->
        lens.set(this, value)
    },
)

private const val PASSPORT_PREFIX = "passport"

/**
 * The fields of a passport, in the order Bitwarden shows them.
 */
internal suspend fun RememberStateFlowScope.producePassportState(
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
): List<AddStateItem> {
    val holder = createPassportHolderItems(
        args = args,
        dateFormatter = dateFormatter,
    )
    val document = createPassportDocumentItems(
        args = args,
    )
    val issuing = createPassportIssuingItems(
        args = args,
        dateFormatter = dateFormatter,
    )
    return holder + document + issuing
}

/**
 * Who the passport belongs to.
 */
private suspend fun RememberStateFlowScope.createPassportHolderItems(
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
): List<AddStateItem> {
    val givenName = createPassportTextItems(
        args = args,
        key = "givenName",
        label = Res.string.identity_first_name,
        lens = CreateRequest.passport.givenName,
    ) { it.givenName }
    val surname = createPassportTextItems(
        args = args,
        key = "surname",
        label = Res.string.identity_last_name,
        lens = CreateRequest.passport.surname,
    ) { it.surname }
    val dateOfBirth = createPassportDateItem(
        args = args,
        dateFormatter = dateFormatter,
        key = "dateOfBirth",
        label = Res.string.date_of_birth,
        lens = CreateRequest.passport.dateOfBirth,
    ) { it.dateOfBirth }
    val sex = createPassportTextItems(
        args = args,
        key = "sex",
        label = Res.string.passport_sex,
        lens = CreateRequest.passport.sex,
    ) { it.sex }
    val birthPlace = createPassportTextItems(
        args = args,
        key = "birthPlace",
        label = Res.string.passport_birth_place,
        lens = CreateRequest.passport.birthPlace,
    ) { it.birthPlace }
    val nationality = createPassportTextItems(
        args = args,
        key = "nationality",
        label = Res.string.passport_nationality,
        lens = CreateRequest.passport.nationality,
    ) { it.nationality }
    return givenName + surname + dateOfBirth + sex + birthPlace + nationality
}

/**
 * The numbers and the type of the passport.
 */
private suspend fun RememberStateFlowScope.createPassportDocumentItems(
    args: AddRoute.Args,
): List<AddStateItem> {
    val codeKeyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
    val passportNumber = createPassportTextItems(
        args = args,
        key = "passportNumber",
        label = Res.string.passport_number,
        lens = CreateRequest.passport.passportNumber,
        keyboardOptions = codeKeyboardOptions,
    ) { it.passportNumber }
    val passportType = createPassportTextItems(
        args = args,
        key = "passportType",
        label = Res.string.passport_type,
        lens = CreateRequest.passport.passportType,
        keyboardOptions = codeKeyboardOptions,
    ) { it.passportType }
    val nationalIdentificationNumber = createPassportTextItems(
        args = args,
        key = "nationalIdentificationNumber",
        label = Res.string.passport_national_identification_number,
        lens = CreateRequest.passport.nationalIdentificationNumber,
        keyboardOptions = codeKeyboardOptions,
    ) { it.nationalIdentificationNumber }
    return passportNumber + passportType + nationalIdentificationNumber
}

/**
 * Where and when the passport was issued, and when it expires.
 */
private suspend fun RememberStateFlowScope.createPassportIssuingItems(
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
): List<AddStateItem> {
    val issuingCountry = createPassportTextItems(
        args = args,
        key = "issuingCountry",
        label = Res.string.issuing_country,
        lens = CreateRequest.passport.issuingCountry,
    ) { it.issuingCountry }
    val issuingAuthority = createPassportTextItems(
        args = args,
        key = "issuingAuthority",
        label = Res.string.issuing_authority,
        lens = CreateRequest.passport.issuingAuthority,
    ) { it.issuingAuthority }
    val issueDate = createPassportDateItem(
        args = args,
        dateFormatter = dateFormatter,
        key = "issueDate",
        label = Res.string.issue_date,
        lens = CreateRequest.passport.issueDate,
    ) { it.issueDate }
    val expirationDate = createPassportDateItem(
        args = args,
        dateFormatter = dateFormatter,
        key = "expirationDate",
        label = Res.string.expiration_date,
        lens = CreateRequest.passport.expirationDate,
    ) { it.expirationDate }
    return issuingCountry + issuingAuthority + issueDate + expirationDate
}

/**
 * A text field of a passport, followed by the values of the other
 * items when merging.
 */
private suspend fun RememberStateFlowScope.createPassportTextItems(
    args: AddRoute.Args,
    key: String,
    label: StringResource,
    lens: Lens<CreateRequest, String?>,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    getValue: (DSecret.Passport) -> String?,
): List<AddStateItem> {
    val field = createItem<CreateRequest>(
        prefix = PASSPORT_PREFIX,
        key = key,
        label = translate(label),
        initialValue = args.initialValue?.passport?.let(getValue),
        singleLine = true,
        keyboardOptions = keyboardOptions,
        populator = {
            lens.set(this, it.value.text)
        },
    )
    val suggestions = createItem2Txt(
        prefix = PASSPORT_PREFIX,
        key = key,
        args = args,
        getSuggestion = { it.passport?.let(getValue) },
        field = field,
    )
    return listOfNotNull(field, suggestions)
}

/**
 * A date of a passport. Bitwarden keeps only a full `YYYY-MM-DD`
 * date, so the picker writes that.
 */
private suspend fun RememberStateFlowScope.createPassportDateItem(
    args: AddRoute.Args,
    dateFormatter: DateFormatter,
    key: String,
    label: StringResource,
    lens: Lens<CreateRequest, String?>,
    getValue: (DSecret.Passport) -> String?,
): AddStateItem.Date<CreateRequest> = AddStateItem.Date.produceItem(
    key = "$PASSPORT_PREFIX.$key",
    label = translate(label),
    initialValue = args.initialValue?.passport?.let(getValue),
    dateFormatter = dateFormatter,
    populator = { value ->
        lens.set(this, value)
    },
)

private suspend fun RememberStateFlowScope.produceNoteState(
    args: AddRoute.Args,
    markdown: Boolean,
): TmpNote {
    val prefix = "notes"

    val note = kotlin.run {
        val id = "$prefix.note"

        val initialValue = args.note
            ?: args.initialValue?.notes

        val handle = textFieldHandle(
            key = id,
            initial = initialValue.orEmpty(),
        )
        val stateItem = LocalStateItem<TextFieldModel, CreateRequest>(
            flow = handle.sink
                .map { cell ->
                    val model = TextFieldModel(
                        text = cell.text,
                        textRevision = cell.revision,
                        hint = translate(Res.string.additem_note_placeholder),
                        onChange = handle::onChange,
                        onSetText = handle::setText,
                    )
                    model
                }
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(),
                    initialValue = TextFieldModel.empty,
                ),
            populator = { state ->
                CreateRequest.note.set(this, state.text)
            },
        )
        AddStateItem.Note(
            id = id,
            state = stateItem,
            markdown = markdown,
        )
    }
    val noteSuggestions = createItem2(
        prefix = prefix,
        key = "note",
        args = args,
        getSuggestion = { it.notes },
        selectedFlow = note.state.flow.map { it.text },
        onClick = {
            note.state.flow.value.onSetText?.invoke(it)
        },
    )
    return TmpNote(
        note = note,
        items = listOfNotNull<AddStateItem>(
            note,
            noteSuggestions,
        ),
    )
}

@kotlinx.serialization.Serializable
data class KeyPairDecor2(
    @SerialName("privateKey")
    val privateKey: String,
    @SerialName("publicKey")
    val publicKey: String,
    @SerialName("fingerprint")
    val fingerprint: String,
)

data class KeyPairDecor2Brr(
    val keyPair: KeyPairDecor2? = null,
    val onChange: (KeyPair) -> Unit,
    val onImport: () -> Unit,
)

data class GpgKeyDecor2Brr(
    val gpgKey: GeneratedGpgKey? = null,
    val expiration: SupportingRow? = null,
    val identityManagement: SupportingRow? = null,
    val userIds: GpgUserIdsState? = null,
    val enabled: Boolean = true,
    val onChange: (GeneratedGpgKey) -> Unit,
    val onImport: () -> Unit,
) {
    data class SupportingRow(
        val value: String? = null,
        val text: String? = null,
        val onClick: (() -> Unit)? = null,
    )
}

private suspend fun RememberStateFlowScope.produceSshKeyState(
    args: AddRoute.Args,
    textService: TextService,
    fileService: FileService,
    sshKeyImportService: SshKeyImportService,
    sshCertificateParser: SshCertificateParser,
    dateFormatter: DateFormatter,
    showMessage: ShowMessage,
    filePickerIntentSink: EventFlow<FilePickerIntent<*>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
): TmpSshKey {
    val prefix = "sshKey"

    // Importing a -cert.pub file through the key fills the certificate.
    val certificateHandle = textFieldHandle(
        key = "$prefix.certificate",
        initial = args.initialValue?.sshKey?.certificate.orEmpty(),
    )

    val sshKey = kotlin.run {
        val id = "$prefix.sshKey"

        val sink = mutablePersistedFlow(
            id,
            serialize = { json, m: KeyPairDecor2 ->
                json.encodeToString(m)
            },
            deserialize = { json, m: String ->
                json.decodeFromString(m)
            },
        ) {
            KeyPairDecor2(
                privateKey = args.keyPair?.privateKey?.ssh ?: args.initialValue?.sshKey?.privateKey ?: "",
                publicKey = args.keyPair?.publicKey?.ssh ?: args.initialValue?.sshKey?.publicKey ?: "",
                fingerprint = args.keyPair?.publicKey?.fingerprint ?: args.initialValue?.sshKey?.fingerprint ?: "",
            )
        }

        suspend fun importKey(
            fileName: String?,
            content: ByteArray,
            passphrase: String?,
            // callbacks
            onNeedsPassphrase: suspend (SshKeyImportResult.NeedsPassphrase) -> Unit,
        ) = when (
            val result = sshKeyImportService.import(
                SshKeyImportRequest(
                    content = content,
                    fileName = fileName,
                    passphrase = passphrase,
                ),
            )
        ) {
            is SshKeyImportResult.Success -> {
                val msg = ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = translate(Res.string.key_import_success_title, translate(Res.string.protocol_ssh)),
                )
                showMessage.copy(msg)
                // success!
                sink.value = result.keyPair.toDecor()
            }

            is SshKeyImportResult.NeedsPassphrase -> {
                // Redirect to a next flow or
                // exit there!
                onNeedsPassphrase(result)
            }

            is SshKeyImportResult.Error -> {
                val msg = createLocalizedSshKeyImportErrorToast(result.reason)
                showMessage.copy(msg)
            }
        }

        suspend fun onImportKeyWithPassphrase(
            result: SshKeyImportResult.NeedsPassphrase,
            fileName: String?,
            content: ByteArray,
        ) {
            val passphraseTitle = translate(Res.string.key_import_passphrase_title)
            val passphraseHint = translate(Res.string.key_import_passphrase_hint, translate(Res.string.protocol_ssh))

            val passphrase = awaitConfirmationDialog(
                confirmationRouteFactory = confirmationRouteFactory,
                item = ConfirmationRoute.Args.Item.StringItem(
                    key = "$id.passphrase",
                    title = passphraseTitle,
                    hint = passphraseHint,
                    type = ConfirmationRoute.Args.Item.StringItem.Type.Password,
                    canBeEmpty = false,
                ),
                title = passphraseHint,
                message = translate(
                    Res.string.ssh_key_import_passphrase_dialog_message,
                    result.formatLabel,
                ),
            ) ?: return
            importKey(
                content = content,
                fileName = fileName,
                passphrase = passphrase,
                onNeedsPassphrase = {
                    val msg = createLocalizedSshKeyImportPassphraseErrorToast()
                    showMessage.copy(msg)
                },
            )
        }

        // A dropped key arrives as a copy only this import needs.
        suspend fun onImportKey(
            info: FilePickerResult,
        ) = fileService.useDroppedCopy(info.uri.toString()) {
            handleSshKeyFileImport(
                info = info,
                readBytes = textService::readFromFileAsBytes,
                importSshKey = sshKeyImportService::import,
                onSuccess = { keyPair ->
                    val msg = ToastMessage(
                        type = ToastMessage.Type.SUCCESS,
                        title = translate(Res.string.key_import_success_title, translate(Res.string.protocol_ssh)),
                    )
                    showMessage.copy(msg)
                    sink.value = keyPair.toDecor()
                },
                onCertificate = { certificate ->
                    val msg = ToastMessage(
                        type = ToastMessage.Type.SUCCESS,
                        title = translate(Res.string.ssh_certificate_import_success_title),
                    )
                    showMessage.copy(msg)
                    certificateHandle.setText(certificate)
                },
                onNeedsPassphrase = { result, fileName, content ->
                    onImportKeyWithPassphrase(
                        result = result,
                        fileName = fileName,
                        content = content,
                    )
                },
                onImportError = { reason ->
                    val msg = createLocalizedSshKeyImportErrorToast(reason)
                    showMessage.copy(msg)
                },
                onReadError = {
                    val msg = createLocalizedSshKeyImportReadErrorToast()
                    showMessage.copy(msg)
                },
            )
        }

        fun requestImportKey() {
            val intent = FilePickerIntent.OpenDocument(
                mimeTypes = FilePickerIntent.mimeTypesAll,
            ) { info ->
                if (info == null) {
                    return@OpenDocument
                }

                appScope.launch {
                    onImportKey(info)
                }
            }
            filePickerIntentSink.emit(intent)
        }

        val stateItem = LocalStateItem<KeyPairDecor2Brr, CreateRequest>(
            flow = sink
                .map { value ->
                    KeyPairDecor2Brr(
                        keyPair = value,
                        onChange = {
                            sink.value = it.toDecor()
                        },
                        onImport = ::requestImportKey,
                    )
                }
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(),
                    initialValue = KeyPairDecor2Brr(
                        onChange = {
                            // Do nothing
                        },
                        onImport = ::requestImportKey,
                    ),
                ),
            populator = { state ->
                // The certificate has a field of its own.
                CreateRequest.sshKey.modify(this) { sshKey ->
                    sshKey.copy(
                        privateKey = state.keyPair?.privateKey,
                        publicKey = state.keyPair?.publicKey,
                        fingerprint = state.keyPair?.fingerprint,
                    )
                }
            },
        )
        AddStateItem.SshKey(
            id = id,
            fileDrop = FileDrop(
                text = translate(Res.string.ssh_key_import_drop_here),
                onFileDrop = { info ->
                    appScope.launch {
                        onImportKey(info)
                    }
                },
            ),
            state = stateItem,
        )
    }
    val certificate = kotlin.run {
        val label = translate(Res.string.ssh_certificate)
        val publicKeyFlow = sshKey.state.flow
            .map { it.keyPair?.publicKey }
            .distinctUntilChanged()
        val vlFlow = combine(
            certificateHandle.sink
                .map { it.text }
                .debounce(80L)
                .distinctUntilChanged(),
            publicKeyFlow,
        ) { text, publicKey ->
            if (text.isBlank()) return@combine null
            val problem = sshCertificateParser.parse(
                certificate = text,
                publicKey = publicKey,
            ).problemAt(
                epochSeconds = Clock.System.now().epochSeconds,
                // The key may be added after its certificate.
                hasPublicKey = !publicKey.isNullOrBlank(),
            )
                ?: return@combine null
            TextFieldModel.Vl(
                type = TextFieldModel.Vl.Type.WARNING,
                text = formatSshCertificateProblem(
                    problem = problem,
                    dateFormatter = dateFormatter,
                ),
            )
        }
            .flowOn(Dispatchers.Default)
            .onStart { emit(null) }
        val stateFlow = combine(
            certificateHandle.sink,
            vlFlow,
        ) { cell, vl ->
            AddStateItem.Text.State(
                value = TextFieldModel(
                    text = cell.text,
                    textRevision = cell.revision,
                    vl = vl,
                    onChange = certificateHandle::onChange,
                    onSetText = certificateHandle::setText,
                ),
                label = label,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = AddStateItem.Text.State(
                    value = TextFieldModel.empty,
                    label = label,
                ),
            )
        AddStateItem.Text<CreateRequest>(
            id = certificateHandle.id,
            note = translate(Res.string.ssh_certificate_note, SSH_CERTIFICATE_FILE_SUFFIX),
            state = LocalStateItem<AddStateItem.Text.State, CreateRequest>(
                flow = stateFlow,
                populator = { state ->
                    val certificate = state.value.text
                        .trim()
                        .takeIf { it.isNotEmpty() }
                    CreateRequest.sshKey.certificate.set(this, certificate)
                },
            ),
        )
    }
//    val sshKeySuggestions = createItem2(
//        prefix = prefix,
//        key = "sshKey",
//        args = args,
//        getSuggestion = { it.notes },
//        selectedFlow = sshKey.state.flow.map { it.text },
//        onClick = {
//            sshKey.state.flow.value.onChange?.invoke(it)
//        },
//    )
    return TmpSshKey(
        sshKey = sshKey,
        items = listOfNotNull<AddStateItem>(
            sshKey,
            certificate,
//            sshKeySuggestions,
        ),
    )
}

private suspend fun RememberStateFlowScope.produceGpgKeyState(
    args: AddRoute.Args,
    getCiphers: GetCiphers,
    textService: TextService,
    fileService: FileService,
    dateFormatter: DateFormatter,
    gpgKeyImportService: GpgKeyImportService,
    gpgKeyEditorImportReconciler: GpgKeyEditorImportReconciler,
    gpgPublicKeyParser: GpgPublicKeyParser,
    gpgKeyExpirationService: GpgKeyExpirationService,
    gpgUserIdReplacementService: GpgUserIdReplacementService,
    gpgUserIdUpdateService: GpgUserIdUpdateService,
    gpgUserIdRevocationService: GpgUserIdRevocationService,
    showMessage: ShowMessage,
    filePickerIntentSink: EventFlow<FilePickerIntent<*>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
): TmpGpgKey {
    val prefix = "gpgKey"

    val (gpgKey, keyMutationInProgress) = kotlin.run {
        val id = "$prefix.gpgKey"

        val sink = mutablePersistedFlow(
            id,
            serialize = { json, m: GeneratedGpgKey ->
                json.encodeToString(m)
            },
            deserialize = { json, m: String ->
                json.decodeFromString(m)
            },
        ) {
            args.gpgKey
                ?: args.gpgKeyValue?.let { gpgKey ->
                    GeneratedGpgKey(
                        privateKeyArmored = gpgKey.privateKeyArmored.orEmpty(),
                        publicKeyArmored = gpgKey.publicKeyArmored.orEmpty(),
                        fingerprint = gpgKey.fingerprint.orEmpty(),
                        metadata = gpgKey.metadata,
                        userId = "",
                        typeLabel = "",
                    )
                }
                ?: args.initialValue?.gpgKey?.let { gpgKey ->
                    GeneratedGpgKey(
                        privateKeyArmored = gpgKey.privateKeyArmored.orEmpty(),
                        publicKeyArmored = gpgKey.publicKeyArmored.orEmpty(),
                        fingerprint = gpgKey.fingerprint.orEmpty(),
                        metadata = gpgKey.metadata,
                        userId = args.initialValue.name,
                        typeLabel = "",
                    )
                }
                ?: GeneratedGpgKey(
                    privateKeyArmored = "",
                    publicKeyArmored = "",
                    fingerprint = "",
                    metadata = null,
                    userId = "",
                    typeLabel = "",
                )
        }
        val keyMutations = GpgKeyMutationGuard(sink)
        val keyMutationCoordinator = DraftGpgKeyMutationCoordinator(
            mutations = keyMutations,
            loadCandidateRevocationKeys = {
                getCiphers()
                    .first()
                    .toGpgRevocationKeyCandidates()
            },
            expirationService = gpgKeyExpirationService,
            userIdReplacementService = gpgUserIdReplacementService,
            userIdUpdateService = gpgUserIdUpdateService,
            userIdRevocationService = gpgUserIdRevocationService,
        )

        suspend fun showImportConflict() {
            val msg = createGpgKeyImportToast(
                title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
                text = translate(Res.string.gpg_key_import_error_key_changed),
            )
            showMessage.copy(msg)
        }

        suspend fun publishImportedKey(
            snapshot: GpgKeyMutationGuard.Snapshot,
            imported: GeneratedGpgKey,
        ) {
            when (
                val prepared = withContext(Dispatchers.Default) {
                    gpgKeyEditorImportReconciler(snapshot.key, imported)
                }
            ) {
                is GpgKeyEditorImportResult.Error -> {
                    if (!keyMutations.isCurrent(snapshot)) {
                        showImportConflict()
                        return
                    }
                    val msg = createLocalizedGpgKeyEditorImportErrorToast(prepared.reason)
                    showMessage.copy(msg)
                }

                is GpgKeyEditorImportResult.Success -> {
                    if (!keyMutations.commitReplacement(snapshot, prepared.key)) {
                        showImportConflict()
                        return
                    }
                    showMessage.copy(
                        ToastMessage(
                            type = ToastMessage.Type.SUCCESS,
                            title = translate(Res.string.key_import_success_title, translate(Res.string.protocol_gpg)),
                        ),
                    )
                }
            }
        }

        suspend fun importGpgKey(
            request: GpgKeyImportRequest,
        ): GpgKeyImportResult = withContext(Dispatchers.Default) {
            gpgKeyImportService.import(request)
        }

        suspend fun onImportKeyWithPassphrase(
            result: GpgKeyImportResult.NeedsPassphrase,
            fileName: String?,
            content: ByteArray,
            snapshot: GpgKeyMutationGuard.Snapshot,
        ) {
            suspend fun isCurrent(): Boolean = keyMutations.isCurrent(snapshot)
                .also { current -> if (!current) showImportConflict() }

            importGpgKeyWithPassphrases(
                initial = result,
                importGpgKey = { passphrases ->
                    importGpgKey(
                        GpgKeyImportRequest(
                            content = content,
                            fileName = fileName,
                            passphrases = passphrases,
                        ),
                    )
                },
                promptPassphrase = { formatLabel, invalid ->
                    if (isCurrent()) {
                        awaitGpgKeyPassphrase(
                            confirmationRouteFactory = confirmationRouteFactory,
                            key = "$id.passphrase",
                            formatLabel = formatLabel,
                            invalid = invalid,
                        )
                    } else {
                        null
                    }
                },
                promptComponentPassphrases = { components, invalidFingerprints ->
                    if (isCurrent()) {
                        awaitGpgKeyComponentPassphrases(
                            confirmationRouteFactory = confirmationRouteFactory,
                            keyPrefix = "$id.passphrase",
                            components = components,
                            invalidFingerprints = invalidFingerprints,
                        )
                    } else {
                        null
                    }
                },
                onSuccess = { importedGpgKey ->
                    publishImportedKey(snapshot, importedGpgKey)
                },
                onError = { reason ->
                    val msg = createLocalizedGpgKeyImportErrorToast(reason)
                    showMessage.copy(msg)
                },
            )
        }

        // A dropped key arrives as a copy only this import needs.
        suspend fun onImportKey(
            info: FilePickerResult,
        ) = fileService.useDroppedCopy(info.uri.toString()) {
            val snapshot = keyMutations.snapshot()
            handleGpgKeyFileImport(
                info = info,
                readBytes = textService::readFromFileAsBytes,
                importGpgKey = ::importGpgKey,
                onSuccess = { importedGpgKey ->
                    publishImportedKey(snapshot, importedGpgKey)
                },
                onNeedsPassphrase = { result, fileName, content ->
                    onImportKeyWithPassphrase(
                        result = result,
                        fileName = fileName,
                        content = content,
                        snapshot = snapshot,
                    )
                },
                onImportError = { reason ->
                    val msg = createLocalizedGpgKeyImportErrorToast(reason)
                    showMessage.copy(msg)
                },
                onReadError = {
                    val msg = createLocalizedGpgKeyImportReadErrorToast()
                    showMessage.copy(msg)
                },
            )
        }

        fun requestImportKey() {
            if (keyMutationCoordinator.inProgress.value) {
                return
            }
            val intent = FilePickerIntent.OpenDocument(
                mimeTypes = FilePickerIntent.mimeTypesAll,
            ) { info ->
                if (info == null) {
                    return@OpenDocument
                }

                screenScope.launch {
                    onImportKey(info)
                }
            }
            filePickerIntentSink.emit(intent)
        }

        suspend fun showExpirationError(
            reason: GpgKeyExpirationError? = null,
        ) = showMessage.copy(
            createLocalizedGpgKeyExpirationFailureToast(reason),
        )

        suspend fun updateExpiration(
            snapshot: GpgKeyMutationGuard.Snapshot,
            change: GpgKeyExpirationChange,
        ) {
            when (
                val outcome = keyMutationCoordinator.updateExpiration(
                    snapshot = snapshot,
                    change = change,
                )
            ) {
                DraftGpgKeyMutationOutcome.Busy -> Unit
                DraftGpgKeyMutationOutcome.Conflict,
                DraftGpgKeyMutationOutcome.Failed,
                DraftGpgKeyMutationOutcome.Unsupported,
                -> showExpirationError()

                is DraftGpgKeyMutationOutcome.Complete -> when (val result = outcome.result) {
                    is GpgKeyExpirationResult.Success -> showMessage.copy(
                        ToastMessage(
                            type = ToastMessage.Type.SUCCESS,
                            title = translate(Res.string.gpg_key_expiry_success_title),
                            text = translate(Res.string.gpg_key_expiry_success_message),
                        ),
                    )

                    is GpgKeyExpirationResult.Error -> showExpirationError(result.reason)
                }
            }
        }

        suspend fun formatExpiration(
            expiresAt: Instant?,
        ): String = expiresAt
            ?.toLocalDateTime(TimeZone.currentSystemDefault())
            ?.date
            ?.let(dateFormatter::formatDateMedium)
            ?: translate(Res.string.gpg_key_expiry_never)

        suspend fun requestExpirationChange(
            expectedKey: GeneratedGpgKey,
            keyInfo: GpgPublicKeyInfo,
        ) {
            if (keyMutationCoordinator.inProgress.value) {
                return
            }
            val snapshot = keyMutations.snapshot()
            if (snapshot.key != expectedKey) {
                showExpirationError()
                return
            }
            requestGpgKeyExpirationChange(
                keyInfo = keyInfo,
            ) { change ->
                screenScope.launch {
                    updateExpiration(snapshot, change)
                }
            }
        }

        suspend fun createExpirationDecor(
            value: GeneratedGpgKey,
            keyInfo: Loadable<GpgPublicKeyInfo?>,
            updateInProgress: Boolean,
        ): GpgKeyDecor2Brr.SupportingRow? {
            val publicKeyArmored = value.publicKeyArmored
            val loadedKeyInfo = (keyInfo as? Loadable.Ok)?.value
            return when {
                publicKeyArmored.isBlank() || keyInfo == Loadable.Loading -> null

                loadedKeyInfo == null -> GpgKeyDecor2Brr.SupportingRow(
                    value = translate(Res.string.gpg_key_expiry_unknown),
                    text = translate(
                        if (gpgPublicKeyParser.isSupported) {
                            Res.string.gpg_key_expiry_key_unreadable
                        } else {
                            Res.string.gpg_key_expiry_unavailable
                        },
                    ),
                )

                else -> {
                    val canEdit = value.privateKeyArmored.isNotBlank() &&
                        gpgKeyExpirationService.isSupported &&
                        !loadedKeyInfo.revoked &&
                        !updateInProgress
                    val supportingText = when {
                        value.privateKeyArmored.isBlank() ->
                            translate(Res.string.gpg_key_expiry_private_key_required)

                        !gpgKeyExpirationService.isSupported ->
                            translate(Res.string.gpg_key_expiry_unavailable)

                        loadedKeyInfo.revoked ->
                            translate(Res.string.gpg_key_expiry_revoked_message)

                        loadedKeyInfo.expiresAt?.let { it <= Clock.System.now() } == true ->
                            translate(Res.string.expired)

                        else -> null
                    }
                    GpgKeyDecor2Brr.SupportingRow(
                        value = formatExpiration(loadedKeyInfo.expiresAt),
                        text = supportingText,
                        onClick = if (canEdit) {
                            {
                                screenScope.launch {
                                    requestExpirationChange(value, loadedKeyInfo)
                                }
                            }
                        } else {
                            null
                        }
                    )
                }
            }
        }

        val userIds = GpgUserIdsStateProducer(
            scope = screenScope,
            mutations = keyMutations,
            coordinator = keyMutationCoordinator,
            translator = this,
            formatDateTime = dateFormatter::formatDateTimeWithSeconds,
        )

        val parsedKeyFlow = sink.withLatestAsyncDecoration { value ->
            // The secret certificate retains local-only identity history that an
            // ordinary public export intentionally withholds.
            value.privateKeyArmored.ifBlank { value.publicKeyArmored }
                .takeIf { it.isNotBlank() }
                ?.let { keyMaterial ->
                    withContext(Dispatchers.Default) {
                        gpgPublicKeyParser.parsePrimaryKeyInfo(
                            armored = keyMaterial,
                            fingerprint = value.fingerprint,
                        )
                    }
                }
        }
        val stateItem = LocalStateItem<GpgKeyDecor2Brr, CreateRequest>(
            flow = combine(
                parsedKeyFlow,
                keyMutationCoordinator.inProgress,
                userIds.editor,
            ) { (value, keyInfo), updateInProgress, editor ->
                val info = (keyInfo as? Loadable.Ok)?.value
                GpgKeyDecor2Brr(
                    gpgKey = value,
                    expiration = createExpirationDecor(
                        value = value,
                        keyInfo = keyInfo,
                        updateInProgress = updateInProgress,
                    ),
                    identityManagement = if (value.publicKeyArmored.isNotBlank()) {
                        GpgKeyDecor2Brr.SupportingRow(
                            value = info?.userIdDetails?.firstOrNull { it.primary }?.userId,
                            text = info?.let {
                                val count = it.userIdDetails.size
                                translate(Res.plurals.gpg_user_ids_count_plural, count, count)
                            },
                            onClick = (userIds::open).takeUnless { updateInProgress },
                        )
                    } else null,
                    userIds = userIds.state(
                        key = value,
                        info = info,
                        loading = keyInfo == Loadable.Loading,
                        busy = updateInProgress,
                        editor = editor,
                    ),
                    enabled = !updateInProgress,
                    onChange = {
                        if (!keyMutationCoordinator.inProgress.value) {
                            keyMutations.replace(it)
                        }
                    },
                    onImport = ::requestImportKey,
                )
            }
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(),
                    initialValue = GpgKeyDecor2Brr(
                        onChange = {
                            // Do nothing
                        },
                        onImport = ::requestImportKey,
                    ),
                ),
            populator = { state ->
                val gpgKey = CreateRequest.GpgKey(
                    privateKeyArmored = state.gpgKey?.privateKeyArmored,
                    publicKeyArmored = state.gpgKey?.publicKeyArmored,
                    fingerprint = state.gpgKey?.fingerprint,
                    metadata = state.gpgKey?.metadata?.takeIf { it.isCanonical },
                )
                CreateRequest.gpgKey.set(this, gpgKey)
            },
        )
        AddStateItem.GpgKey(
            id = id,
            fileDrop = FileDrop(
                text = translate(Res.string.gpg_key_import_drop_here),
                onFileDrop = { info ->
                    if (!keyMutationCoordinator.inProgress.value) {
                        screenScope.launch {
                            onImportKey(info)
                        }
                    } else {
                        appScope.launch {
                            fileService.deleteDroppedCopy(info.uri.toString())
                        }
                    }
                },
            ),
            state = stateItem,
        ) to keyMutationCoordinator.inProgress
    }
    return TmpGpgKey(
        gpgKey = gpgKey,
        saveEnabled = keyMutationInProgress
            .map { inProgress -> !inProgress }
            .distinctUntilChanged(),
        items = listOfNotNull<AddStateItem>(
            gpgKey,
        ),
    )
}

suspend fun TranslatorScope.createLocalizedGpgKeyImportErrorToast(
    reason: GpgKeyImportError,
): ToastMessage = when (reason) {
    GpgKeyImportError.Empty -> createGpgKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
        text = translate(Res.string.gpg_key_import_error_empty),
    )
    GpgKeyImportError.UnsupportedFormat -> createGpgKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
        text = translate(Res.string.gpg_key_import_error_unsupported_format),
    )
    GpgKeyImportError.UnsupportedPlatform -> createGpgKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
        text = translate(Res.string.gpg_key_import_error_unsupported_platform),
    )
    GpgKeyImportError.InvalidPassphrase -> createGpgKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
        text = translate(Res.string.key_import_error_invalid_passphrase, translate(Res.string.protocol_gpg)),
    )
    GpgKeyImportError.MalformedKey -> createGpgKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
        text = translate(Res.string.key_import_error_malformed_key, translate(Res.string.protocol_gpg)),
    )
    GpgKeyImportError.MultipleKeys -> createGpgKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
        text = translate(Res.string.gpg_key_import_error_multiple_keys),
    )
}

private suspend fun TranslatorScope.createLocalizedGpgKeyEditorImportErrorToast(
    reason: GpgKeyEditorImportError,
): ToastMessage = createGpgKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
    text = translate(gpgKeyEditorImportFailureMessage(reason), translate(Res.string.protocol_gpg)),
)

/**
 * The user-facing explanation for one editor import failure.
 *
 * Kept apart from the toast so the mapping can be read, and tested, without a
 * translator.
 */
internal fun gpgKeyEditorImportFailureMessage(
    reason: GpgKeyEditorImportError,
): StringResource = when (reason) {
    GpgKeyEditorImportError.ExistingMaterialInvalid ->
        Res.string.gpg_key_import_error_existing_malformed

    GpgKeyEditorImportError.IncomingMaterialInvalid ->
        Res.string.key_import_error_malformed_key

    GpgKeyEditorImportError.UnsupportedMaterial ->
        Res.string.gpg_key_import_error_unsupported_format

    GpgKeyEditorImportError.FingerprintMismatch ->
        Res.string.gpg_key_import_error_mismatched_key

    GpgKeyEditorImportError.ConflictingSecretMaterial ->
        Res.string.gpg_key_import_error_secret_conflict

    GpgKeyEditorImportError.ResourceLimit ->
        Res.string.gpg_key_import_error_resource_limit

    GpgKeyEditorImportError.InvalidRebuiltMaterial,
    GpgKeyEditorImportError.MetadataRebuildFailed,
    GpgKeyEditorImportError.UnexpectedFailure,
    -> Res.string.gpg_key_import_error_reconcile
}

suspend fun TranslatorScope.createLocalizedGpgKeyImportReadErrorToast(): ToastMessage = createGpgKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
    text = translate(Res.string.key_import_error_read),
)

private fun createGpgKeyImportToast(
    title: String = "Failed to import GPG key",
    text: String,
): ToastMessage = ToastMessage(
    type = ToastMessage.Type.ERROR,
    title = title,
    text = text,
)

/** Owns the file bytes until [block], including any passphrase prompt/retry, has completed. */
private suspend fun withKeyFileBytes(
    info: FilePickerResult,
    readBytes: suspend (String) -> ByteArray,
    onReadError: suspend () -> Unit,
    block: suspend (ByteArray) -> Unit,
) {
    val content = runCatchingNonFatal {
        readBytes(info.uri.toString())
    }.getOrElse {
        onReadError()
        return
    }
    content.useAndClear { block(it) }
}

internal suspend fun handleGpgKeyFileImport(
    info: FilePickerResult,
    readBytes: suspend (String) -> ByteArray,
    importGpgKey: suspend (GpgKeyImportRequest) -> GpgKeyImportResult,
    onSuccess: suspend (GeneratedGpgKey) -> Unit,
    onNeedsPassphrase: suspend (GpgKeyImportResult.NeedsPassphrase, String?, ByteArray) -> Unit,
    onImportError: suspend (GpgKeyImportError) -> Unit,
    onReadError: suspend () -> Unit,
) = withKeyFileBytes(info, readBytes, onReadError) { content ->
    when (
        val result = importGpgKey(
            GpgKeyImportRequest(
                content = content,
                fileName = info.name,
            ),
        )
    ) {
        is GpgKeyImportResult.Success -> {
            onSuccess(result.gpgKey)
        }

        is GpgKeyImportResult.NeedsPassphrase -> {
            onNeedsPassphrase(result, info.name, content)
        }

        is GpgKeyImportResult.Error -> {
            onImportError(result.reason)
        }
    }
}

suspend fun TranslatorScope.createLocalizedSshKeyImportErrorToast(
    reason: SshKeyImportError,
): ToastMessage = when (reason) {
    SshKeyImportError.UnsupportedFormat -> createSshKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
        text = translate(Res.string.ssh_key_import_error_unsupported_format),
    )
    SshKeyImportError.UnsupportedAlgorithm -> createSshKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
        text = translate(Res.string.ssh_key_import_error_unsupported_algorithm),
    )
    SshKeyImportError.InvalidPassphrase -> createSshKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
        text = translate(Res.string.key_import_error_invalid_passphrase, translate(Res.string.protocol_ssh)),
    )
    SshKeyImportError.MalformedKey -> createSshKeyImportToast(
        title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
        text = translate(Res.string.key_import_error_malformed_key, translate(Res.string.protocol_ssh)),
    )
}

suspend fun TranslatorScope.createLocalizedSshKeyImportReadErrorToast(): ToastMessage = createSshKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
    text = translate(Res.string.key_import_error_read),
)

suspend fun TranslatorScope.createLocalizedSshKeyImportPassphraseErrorToast(): ToastMessage = createSshKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
    text = translate(Res.string.key_import_error_passphrase_required, translate(Res.string.protocol_ssh)),
)

private fun createSshKeyImportToast(
    title: String = "Failed to import SSH key",
    text: String,
): ToastMessage = ToastMessage(
    type = ToastMessage.Type.ERROR,
    title = title,
    text = text,
)

internal suspend fun handleSshKeyFileImport(
    info: FilePickerResult,
    readBytes: suspend (String) -> ByteArray,
    importSshKey: suspend (SshKeyImportRequest) -> SshKeyImportResult,
    onSuccess: suspend (KeyPair) -> Unit,
    onNeedsPassphrase: suspend (SshKeyImportResult.NeedsPassphrase, String?, ByteArray) -> Unit,
    onImportError: suspend (SshKeyImportError) -> Unit,
    onReadError: suspend () -> Unit,
    onCertificate: suspend (String) -> Unit,
) = withKeyFileBytes(info, readBytes, onReadError) { content ->
    if (isSshCertificateFile(content)) {
        // A certificate is public, so its text needs no clearing.
        onCertificate(content.decodeToString().trim())
        return@withKeyFileBytes
    }
    when (
        val result = importSshKey(
            SshKeyImportRequest(
                content = content,
                fileName = info.name,
                passphrase = null,
            ),
        )
    ) {
        is SshKeyImportResult.Success -> {
            onSuccess(result.keyPair)
        }

        is SshKeyImportResult.NeedsPassphrase -> {
            onNeedsPassphrase(result, info.name, content)
        }

        is SshKeyImportResult.Error -> {
            onImportError(result.reason)
        }
    }
}

private fun KeyPair.toDecor() = KeyPairDecor2(
    privateKey = privateKey.ssh,
    publicKey = publicKey.ssh,
    fingerprint = publicKey.fingerprint,
)

suspend fun <Request> RememberStateFlowScope.createItem(
    prefix: String,
    key: String,
    label: String? = null,
    hint: String? = null,
    note: String? = null,
    initialValue: String? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    autocompleteOptions: ImmutableList<String> = persistentListOf(),
    singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    populator: Request.(AddStateItem.Text.State) -> Request,
) = createItem(
    prefix = prefix,
    key = key,
    label = label,
    hint = hint,
    initialValue = initialValue,
    autocompleteOptions = autocompleteOptions,
    singleLine = singleLine,
    keyboardOptions = keyboardOptions,
    visualTransformation = visualTransformation,
    populator = populator,
) { id, state ->
    AddStateItem.Text(
        id = id,
        leading = leading,
        note = note,
        state = state,
    )
}

suspend fun <Item, Request> RememberStateFlowScope.createItem(
    prefix: String,
    key: String,
    label: String? = null,
    hint: String? = null,
    initialValue: String? = null,
    autocompleteOptions: ImmutableList<String> = persistentListOf(),
    singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    populator: Request.(AddStateItem.Text.State) -> Request,
    factory: (String, LocalStateItem<AddStateItem.Text.State, Request>) -> Item,
): Item {
    val id = "$prefix.$key"

    val handle = textFieldHandle(
        key = id,
        initial = initialValue.orEmpty(),
    )
    return factory(
        id,
        LocalStateItem(
            flow = handle.sink
                .map { cell ->
                    val model = TextFieldModel(
                        text = cell.text,
                        textRevision = cell.revision,
                        hint = hint,
                        autocompleteOptions = autocompleteOptions,
                        onChange = handle::onChange,
                        onSetText = handle::setText,
                    )
                    AddStateItem.Text.State(
                        value = model,
                        label = label,
                        singleLine = singleLine,
                        keyboardOptions = keyboardOptions,
                        visualTransformation = visualTransformation,
                    )
                }
                .persistingStateIn(
                    scope = screenScope,
                    started = SharingStarted.WhileSubscribed(),
                    initialValue = AddStateItem.Text.State(
                        value = TextFieldModel.empty,
                        label = label,
                    ),
                ),
            populator = populator,
        ),
    )
}

private suspend fun RememberStateFlowScope.createItem2Txt(
    prefix: String,
    key: String,
    args: AddRoute.Args,
    getSuggestion: (DSecret) -> String?,
    field: AddStateItem.Text<CreateRequest>,
    concealed: Boolean = false,
) = createItem2(
    prefix = prefix,
    key = key,
    args = args,
    getSuggestion = getSuggestion,
    selectedFlow = field.state.flow.map { it.value.text },
    concealed = concealed,
    onClick = {
        field.state.flow.value.value.onSetText?.invoke(it)
    },
)

private suspend fun RememberStateFlowScope.createItem2(
    prefix: String,
    key: String,
    args: AddRoute.Args,
    getSuggestion: (DSecret) -> String?,
    selectedFlow: Flow<String>,
    concealed: Boolean = false,
    onClick: (String) -> Unit,
): AddStateItem.Suggestion<CreateRequest>? {
    val finalKey = "$prefix.$key.suggestions"
    val suggestions = args.merge
        ?.ciphers
        ?.mapNotNull { cipher ->
            val suggestion = getSuggestion(cipher)
                // skip blank suggestions
                ?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            suggestion to cipher
        }
        ?.groupBy { it.first }
        ?.takeIf { it.size > 1 }
        ?: return null

    val items = suggestions
        .map { (suggestion, secrets) ->
            val suggestionKey = "$finalKey.$suggestion"
            val text = if (concealed) {
                obscurePassword(suggestion)
            } else {
                suggestion
            }
            AddStateItem.Suggestion.Item(
                key = suggestionKey,
                value = suggestion,
                text = text,
                source = secrets
                    .joinToString { it.second.name },
                onClick = onClick
                    .partially1(suggestion),
                selected = false,
            )
        }
        .toImmutableList()
    val flow = selectedFlow
        .map { selectedValue ->
            val i = items
                .map { item ->
                    val selected = selectedValue == item.value
                    item.copy(selected = selected)
                }
                .toImmutableList()
            AddStateItem.Suggestion.State(
                items = i,
            )
        }
        .persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = AddStateItem.Suggestion.State(persistentListOf()),
        )
    return AddStateItem.Suggestion(
        id = finalKey,
        state = LocalStateItem(
            flow = flow,
        ),
    )
}

private data class TotpFieldParse(
    val raw: String?,
    val token: TotpToken? = null,
) {
    companion object {
        fun of(raw: String) = TotpFieldParse(
            raw = raw,
            token = raw
                .takeIf { it.isNotBlank() }
                ?.let { TotpToken.parse(it).getOrNull() },
        )
    }

    /**
     * Only reports the [text] that was parsed, so a pending
     * edit does not flash the error.
     */
    fun isUnsupported(text: String) = token == null &&
            !raw.isNullOrBlank() &&
            raw == text
}
