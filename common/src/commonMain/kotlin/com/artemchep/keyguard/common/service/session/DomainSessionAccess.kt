package com.artemchep.keyguard.common.service.session

import com.artemchep.keyguard.common.service.browser.BrowserEmailAliases
import com.artemchep.keyguard.common.service.download.BitwardenAttachmentSourceLoader
import com.artemchep.keyguard.common.NotificationsWorker
import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReader
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.backup.BackupConfigRepository
import com.artemchep.keyguard.common.service.backup.BackupRunner
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.download.KeePassAttachmentSourceLoader
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.common.service.exposedaccount.ExposedAccountSyncer
import com.artemchep.keyguard.common.service.gpgagent.GpgPublicKeySyncer
import com.artemchep.keyguard.common.service.history.HistoryRetentionWorker
import com.artemchep.keyguard.common.service.gpgkeyserver.GpgKeyserverRefreshWorker
import com.artemchep.keyguard.common.service.icon.AccountIconServers
import com.artemchep.keyguard.common.service.keyvalue.VaultSettingsKeyValueStore
import com.artemchep.keyguard.common.service.licensekey.impl.LicenseSyncer
import com.artemchep.keyguard.common.service.pendinghistory.PendingUsageHistoryFlushRunner
import com.artemchep.keyguard.common.service.sshagent.SshAgentPublicKeySyncer
import com.artemchep.keyguard.common.service.sshagent.bookmarks.SshBookmarksSource
import com.artemchep.keyguard.common.service.urlblock.UrlBlockExposedSyncer
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.usecase.AddCipherUsedAutofillHistory
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCipherLastUsed
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetNetworkProxy
import com.artemchep.keyguard.common.usecase.AddCredentialCipher
import com.artemchep.keyguard.common.usecase.AddCipherUsedPasskeyHistory
import com.artemchep.keyguard.common.usecase.AddCliAgentUsageHistory
import com.artemchep.keyguard.common.usecase.AddGpgUsageHistory
import com.artemchep.keyguard.common.usecase.AddSshUsageHistory
import com.artemchep.keyguard.common.usecase.AddUriCipher
import com.artemchep.keyguard.common.usecase.AddUrlBlock
import com.artemchep.keyguard.common.usecase.BlockedUrlCheck
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillCopyTotp
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetLicensePremium
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSuggestions
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetUrlBlocks
import com.artemchep.keyguard.provider.keyguard.applink.AppLinkWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** Returns dependencies only while the supplied vault session is active. */
fun interface AppWorkerSessionAccess {
    operator fun invoke(session: MasterSession.Key): AppWorkerSessionDependencies?
}

class AppWorkerSessionDependencies(
    val notificationsWorker: NotificationsWorker,
    val exposedAccountSyncer: ExposedAccountSyncer,
    val sshAgentPublicKeySyncer: SshAgentPublicKeySyncer,
    val urlBlockExposedSyncer: UrlBlockExposedSyncer,
    val gpgPublicKeySyncer: GpgPublicKeySyncer,
    val gpgKeyserverRefreshWorker: GpgKeyserverRefreshWorker,
    val historyRetentionWorker: HistoryRetentionWorker,
    val editorDraftStore: EditorDraftStore,
    val licenseSyncer: LicenseSyncer,
    val appLinkWorker: AppLinkWorker,
    val offlineAttachmentReconciler: OfflineAttachmentReconciler,
)

fun interface PendingUsageHistorySessionAccess {
    operator fun invoke(session: MasterSession.Key): PendingUsageHistoryFlushRunner?
}

fun interface AccountSessionAccess {
    operator fun invoke(session: MasterSession.Key): GetAccounts?
}

fun interface AccountIconServerSessionAccess {
    operator fun invoke(session: MasterSession.Key): AccountIconServers?
}

fun interface WatchtowerSessionAccess {
    operator fun invoke(session: MasterSession.Key): WatchtowerSessionWorkers?
}

class WatchtowerSessionWorkers(
    private val launchClient: (CoroutineScope) -> Job,
    private val launchNotifications: (CoroutineScope) -> Job,
) {
    fun launch(scope: CoroutineScope) {
        launchClient(scope)
        launchNotifications(scope)
    }
}

fun interface VaultLicenseSessionAccess {
    operator fun invoke(session: MasterSession.Key): GetLicensePremium?
}

fun interface NetworkProxySessionAccess {
    operator fun invoke(session: MasterSession.Key): GetNetworkProxy?
}

internal fun interface AttachmentSessionAccess {
    operator fun invoke(session: MasterSession.Key): KeePassAttachmentSourceLoader?
}

fun interface OfflineAttachmentSessionAccess {
    operator fun invoke(session: MasterSession.Key): OfflineAttachmentReader?
}

fun interface BackupConfigSessionAccess {
    operator fun invoke(session: MasterSession.Key): BackupConfigRepository?
}

fun interface BackupRunnerSessionAccess {
    operator fun invoke(session: MasterSession.Key): BackupRunner?
}

fun interface SshAgentSessionAccess {
    operator fun invoke(session: MasterSession.Key): SshAgentSessionDependencies?
}

class SshAgentSessionDependencies(
    val getCiphers: GetCiphers,
    val addSshUsageHistory: AddSshUsageHistory?,
    val filterContext: CipherFilterContext,
)

fun interface SshBookmarksSessionAccess {
    operator fun invoke(session: MasterSession.Key): SshBookmarksSource?
}

fun interface GpgAgentSessionAccess {
    operator fun invoke(session: MasterSession.Key): GpgAgentSessionDependencies?
}

class GpgAgentSessionDependencies(
    val getCiphers: GetCiphers,
    val addGpgUsageHistory: AddGpgUsageHistory?,
    val metadataResolver: GpgKeyMetadataResolver?,
    val filterContext: CipherFilterContext,
)

internal fun interface BitwardenAttachmentSessionAccess {
    operator fun invoke(session: com.artemchep.keyguard.common.model.MasterSession.Key):
        BitwardenAttachmentSourceLoader?
}

fun interface CliAgentSessionAccess {
    operator fun invoke(session: MasterSession.Key): AddCliAgentUsageHistory?
}

/**
 * The vault of the browser extension integration: what its operations read
 * and write while the vault session is active.
 */
fun interface BrowserExtensionSessionAccess {
    operator fun invoke(session: MasterSession.Key): BrowserExtensionSessionDependencies?
}

/** What the operations of the browser extensions read and write in the vault. */
@Suppress("LongParameterList") // One dependency per concern of the operations.
class BrowserExtensionSessionDependencies(
    val emailAliases: BrowserEmailAliases,
    val getCiphers: GetCiphers,
    val getProfiles: GetProfiles,
    val getSuggestions: GetSuggestions<Any?>,
    val equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
    val getUrlBlocks: GetUrlBlocks,
    /** Checks a blocked URI against a page. */
    val blockedUrlCheck: BlockedUrlCheck,
    val cipherUrlCheck: CipherUrlCheck,
    val getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    /** Whether a login fill also releases the item's current one-time password. */
    val getAutofillCopyTotp: GetAutofillCopyTotp,
    val getTotpCode: GetTotpCode,
    val addCipherUsedAutofillHistory: AddCipherUsedAutofillHistory,
    /** Orders the logins of a page by their last use on this device. */
    val getCipherLastUsed: GetCipherLastUsed,
    /** Adds the page to an item the user found by search, if they ask. */
    val addUriCipher: AddUriCipher,
    /** Adds the blocked URI of "Never save on this site". */
    val addUrlBlock: AddUrlBlock,
    // Passkeys.
    val getCanWrite: GetCanWrite,
    val getCollections: GetCollections,
    /** Names the folder of each item that `suggest` lists. */
    val getFolders: GetFolders,
    val addCredentialCipher: AddCredentialCipher,
    val addCipherUsedPasskeyHistory: AddCipherUsedPasskeyHistory,
    /** Holds the vault's record of the pairings, which confirms the one outside of it. */
    val vaultSettings: VaultSettingsKeyValueStore,
)
