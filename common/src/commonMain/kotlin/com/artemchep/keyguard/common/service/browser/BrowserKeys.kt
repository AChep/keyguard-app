package com.artemchep.keyguard.common.service.browser

import arrow.core.getOrElse
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPublicKeyArmored
import com.artemchep.keyguard.common.service.session.BrowserExtensionSessionDependencies
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserKeySuggestion
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserReply
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import com.artemchep.keyguard.feature.browserextension.protocol.FillKeyResponse
import com.artemchep.keyguard.feature.browserextension.protocol.HandleRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestKeysRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestKeysResponse
import com.artemchep.keyguard.feature.browserextension.protocol.browserOk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

private const val PAGE_SIZE = 50

/** What a key handle stands for: a key item of the [kind], on the site of the `suggest_keys` that issued it. */
private data class KeyHandle(
    val accountId: String,
    val cipherId: String,
    /** See [BrowserPage.site]. */
    val site: String,
    val kind: BrowserKeyKind,
) : BrowserHandle

/**
 * The public keys of SSH and GPG key items, README `suggest_keys`, `fill_key`.
 * A key matches no page: every page that isn't blocked lists the same keys.
 */
@Suppress("LongParameterList")
internal class BrowserKeys(
    private val vaultAccess: BrowserVaultAccess,
    private val approvals: BrowserApprovals,
    private val handles: BrowserHandles,
    private val requestLog: BrowserRequestLog,
    private val session: () -> BrowserExtensionSession,
    private val pairing: () -> BrowserPairing?,
    private val runId: () -> String?,
    private val tldService: TldService,
) {
    suspend fun suggest(request: SuggestKeysRequest): BrowserReply {
        val page = BrowserPage.parse(request.url) ?: fail(BrowserError.INVALID_REQUEST)
        val kind = BrowserKeyKind.of(request.kind) ?: fail(BrowserError.INVALID_REQUEST)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val dependencies = vault.dependencies
        if (dependencies.isBlocked(page)) {
            return browserOk(SuggestKeysResponse(blocked = true, truncated = false, items = emptyList()))
        }
        val keys = dependencies.keys(kind)
            .sortedWith(
                compareByDescending<DSecret> { it.favorite }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
        val site = page.site(tldService)
        val accounts = dependencies.accountNames()
        checkVault(vault)
        val items = keys.take(PAGE_SIZE).map { item ->
            val handle = KeyHandle(
                accountId = item.accountId,
                cipherId = item.id,
                site = site,
                kind = kind,
            )
            BrowserKeySuggestion(
                handle = handles.issue(handle),
                name = item.name,
                account = accounts[item.accountId].orEmpty(),
                fingerprint = item.fingerprint(kind),
                reprompt = item.reprompt,
                favorite = true.takeIf { item.favorite },
            )
        }
        return browserOk(SuggestKeysResponse(blocked = false, truncated = keys.size > PAGE_SIZE, items = items))
    }

    /** The public key of the item of the handle, once the user approves. A key fill is not a use of the item. */
    suspend fun fill(request: HandleRequest): BrowserReply = requestLog.recorded(
        session, pairing, CliAgentUsageHistoryRequestType.BROWSER_FILL_KEY, request.privateWindow == true,
    ) { usage ->
        val handle = handles.resolve(request.handle) as? KeyHandle
            ?: fail(BrowserError.INVALID_REQUEST)
        val (page, topPage) = request.pages()
            ?: fail(BrowserError.INVALID_REQUEST)
        usage.origin = page.origin
        // A handle never leaves the site of the page it was issued for.
        if (page.site(tldService) != handle.site) fail(BrowserError.NOT_ALLOWED)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val dependencies = vault.dependencies
        if (dependencies.isBlocked(page)) fail(BrowserError.NOT_ALLOWED)
        val item = dependencies.key(handle) ?: fail(BrowserError.INVALID_REQUEST)
        usage.cipherId = item.id
        val publicKey = requireNotNull(item.publicKey(handle.kind))
        approve(vault, handle, page, topPage, item)
        // The item as it is now: the approval covers it only if it asks for no more.
        val current = dependencies.key(handle)
        val blocked = dependencies.isBlocked(page)
        // After the reads: a lock during them ends the release too.
        currentCoroutineContext().ensureActive()
        val approved = when {
            !vaultAccess.isCurrent(vault.key) -> fail(BrowserError.VAULT_LOCKED)
            blocked -> fail(BrowserError.NOT_ALLOWED)
            current == null -> fail(BrowserError.INVALID_REQUEST)
            // Only an item with re-prompt asks for the user's identity to approve it.
            current.reprompt && !item.reprompt -> fail(BrowserError.NOT_ALLOWED)
            current.publicKey(handle.kind) != publicKey -> fail(BrowserError.NOT_ALLOWED)
            else -> current
        }
        browserOk(FillKeyResponse(publicKey = publicKey, name = approved.name))
    }

    private suspend fun approve(
        vault: BrowserVault,
        handle: KeyHandle,
        page: BrowserPage,
        topPage: BrowserPage?,
        item: DSecret,
    ) {
        val pairing = pairing() ?: fail(BrowserError.UNPAIRED)
        val run = runId() ?: fail(BrowserError.UNAUTHORIZED)
        val account = vault.dependencies.accountNames()[item.accountId]
        // A frame of another site's page: the page around it may be anyone's.
        val topSite = topPage
            ?.site(tldService)
            ?.takeIf { it != handle.site }
        approvals.approveRelease(
            key = vault.key,
            session = session(),
            pairing = pairing,
            runId = run,
            grant = BrowserGrant(run, handle.site, handle.accountId, handle.cipherId),
            reprompt = item.reprompt,
            // A public key has no URI to match the page: its approval window
            // covers the site, as a matched login's does.
            matched = true,
            crossSite = topSite != null,
        ) { window ->
            val release = item.toRelease(
                page = page,
                site = handle.site,
                username = item.fingerprint(handle.kind),
                accountName = account,
                approvalWindow = window,
                topSite = topSite,
            )
            BrowserOperation.FillKey(release, handle.kind)
        }.getOrElse { fail(it) }
    }

    private suspend fun checkVault(vault: BrowserVault) {
        currentCoroutineContext().ensureActive()
        if (!vaultAccess.isCurrent(vault.key)) fail(BrowserError.VAULT_LOCKED)
    }
}

private fun fail(error: BrowserError): Nothing = throw BrowserRequestException(error)

/** The type of the items of the [BrowserKeyKind]. */
private val BrowserKeyKind.type: DSecret.Type
    get() = when (this) {
        BrowserKeyKind.SSH -> DSecret.Type.SshKey
        BrowserKeyKind.GPG -> DSecret.Type.GpgKey
    }

/**
 * The OpenSSH public key line or the armored public key block, as the
 * agents read it; `null` if blank.
 */
private fun DSecret.publicKey(kind: BrowserKeyKind): String? = when (kind) {
    BrowserKeyKind.SSH -> sshKey?.publicKey
    BrowserKeyKind.GPG -> getGpgAgentPublicKeyArmored()
}?.takeIf { it.isNotBlank() }

private fun DSecret.fingerprint(kind: BrowserKeyKind): String? = when (kind) {
    BrowserKeyKind.SSH -> sshKey?.fingerprint
    BrowserKeyKind.GPG -> getGpgAgentFingerprint()
}?.takeIf { it.isNotBlank() }

/**
 * Whether the item is a key of the [kind] that a browser may see: with a
 * public key, not in the trash or the archive. [keys] leaves out the items
 * of hidden accounts.
 */
private fun DSecret.isKey(kind: BrowserKeyKind): Boolean =
    type == kind.type && !deleted && !archived && publicKey(kind) != null

/** The keys of the [kind] that a browser may see, see [isKey]. */
private suspend fun BrowserExtensionSessionDependencies.keys(kind: BrowserKeyKind): List<DSecret> =
    filterHiddenProfiles(getCiphers = getCiphers, getProfiles = getProfiles)
        .first()
        .filter { it.isKey(kind) }

/** The key of the [handle], as it is now. */
private suspend fun BrowserExtensionSessionDependencies.key(handle: KeyHandle): DSecret? =
    keys(handle.kind).firstOrNull { it.accountId == handle.accountId && it.id == handle.cipherId }
