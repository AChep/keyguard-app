package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportReconciler
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationService
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportService
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParserUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgUserIdReplacementService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdReplacementServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgUserIdRevocationService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdRevocationServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.GpgUserIdUpdateService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdUpdateServiceUnsupported
import com.artemchep.keyguard.common.service.crypto.SshCertificateParser
import com.artemchep.keyguard.common.service.crypto.SshKeyImportService
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.usecase.AddCipher
import com.artemchep.keyguard.common.usecase.CipherMerge
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.OwnershipState
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize

internal const val SHARING_STOP_TIMEOUT_MS = 5_000L

// Android restores the original Parcelable class by name from saved screen state.
typealias VaultOwnershipData = AddItemOwnershipData

@kotlinx.serialization.Serializable
@LeParcelize
data class AddItemOwnershipData(
    override val accountId: String?,
    val folder: FolderInfo,
    val organizationId: String?,
    val collectionIds: Set<String>,
) : LeParcelable,
    OwnershipState

class VaultEditorDependencies(
    val drafts: EditorDraftStore,
    val getAccounts: GetAccounts,
    val getProfiles: GetProfiles,
    val getOrganizations: GetOrganizations,
    val getCollections: GetCollections,
    val getCanWrite: GetCanWrite,
    val getFolders: GetFolders,
    val getCiphers: GetCiphers,
    val iconVault: VaultDatabaseManager,
    val cipherMerge: CipherMerge,
    val getAppIcons: GetAppIcons,
    val getWebsiteIcons: GetWebsiteIcons,
    val getGravatarUrl: GetGravatarUrl,
    val getMarkdown: GetMarkdown,
    val textService: TextService,
    val fileService: FileService,
    val dateFormatter: DateFormatter,
    val sshKeyImportService: SshKeyImportService,
    val sshCertificateParser: SshCertificateParser,
    val gpgKeyImportService: GpgKeyImportService,
    val gpgKeyEditorImportReconciler: GpgKeyEditorImportReconciler,
    val gpgPublicKeyParser: GpgPublicKeyParser,
    val gpgKeyExpirationService: GpgKeyExpirationService,
    val gpgUserIdReplacementService: GpgUserIdReplacementService,
    val gpgUserIdUpdateService: GpgUserIdUpdateService,
    val gpgUserIdRevocationService: GpgUserIdRevocationService,
    val otpMigrationService: OtpMigrationService,
    val getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    val cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
    val showMessage: ShowMessage,
    val addCipher: AddCipher,
    val confirmationRouteFactory: ConfirmationRouteFactory,
)

fun org.koin.core.scope.Scope.vaultEditorDependencies() = VaultEditorDependencies(
    drafts = get(),
    getAccounts = get(),
    getProfiles = get(),
    getOrganizations = get(),
    getCollections = get(),
    getCanWrite = get(),
    getFolders = get(),
    getCiphers = get(),
    iconVault = get(),
    cipherMerge = get(),
    getAppIcons = get(),
    getWebsiteIcons = get(),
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
    otpMigrationService = get(),
    getAutofillDefaultMatchDetection = get(),
    cipherUnsecureUrlCheck = get(),
    showMessage = get(),
    addCipher = get(),
    confirmationRouteFactory = get(),
)
