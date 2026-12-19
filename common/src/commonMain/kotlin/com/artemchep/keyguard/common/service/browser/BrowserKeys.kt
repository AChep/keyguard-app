package com.artemchep.keyguard.common.service.browser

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
import com.artemchep.keyguard.feature.browserextension.protocol.FillKeyResponse
import com.artemchep.keyguard.feature.browserextension.protocol.HandleRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestKeysRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestKeysResponse
import com.artemchep.keyguard.feature.browserextension.protocol.browserOk
import kotlinx.coroutines.flow.first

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
internal class BrowserKeys(
    private val vaultAccess: BrowserVaultAccess,
    private val releases: BrowserReleases,
    private val handles: BrowserHandles,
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
        vaultAccess.requireCurrent(vault.key)
        val items = keys.take(BrowserVaultOperations.MAX_SUGGESTIONS).map { item ->
            val handle = KeyHandle(
                accountId = item.accountId,
                cipherId = item.id,
                site = site,
                kind = kind,
            )
            BrowserKeySuggestion(
                icon = item.browserIcon(request.includeIcons),
                handle = handles.issue(handle),
                name = item.name,
                account = accounts[item.accountId].orEmpty(),
                fingerprint = item.fingerprint(kind),
                reprompt = item.reprompt,
                favorite = true.takeIf { item.favorite },
            )
        }
        val truncated = keys.size > BrowserVaultOperations.MAX_SUGGESTIONS
        return browserOk(SuggestKeysResponse(blocked = false, truncated = truncated, items = items))
    }

    /** The public key of the item of the handle, once the user approves. A key fill is not a use of the item. */
    suspend fun fill(request: HandleRequest): BrowserReply = releases.recorded(
        CliAgentUsageHistoryRequestType.BROWSER_FILL_KEY,
        request.privateWindow,
    ) { usage ->
        val handle = handles.resolve(request.handle) as? KeyHandle
            ?: fail(BrowserError.INVALID_REQUEST)
        val to = releases.open(request, handle.site, usage)
        val item = to.vault.dependencies.key(handle)
            ?: fail(BrowserError.INVALID_REQUEST)
        usage.cipherId = item.id
        val publicKey = requireNotNull(item.publicKey(handle.kind))
        releases.approve(
            to = to,
            item = item,
            username = item.fingerprint(handle.kind),
            // A public key has no URI to match the page: its approval window
            // covers the site, as a matched login's does.
            matched = true,
        ) { release -> BrowserOperation.FillKey(release, handle.kind) }
        val approved = releases.approvedItem(
            to = to,
            approved = item,
            read = { key(handle) },
            covers = { it.publicKey(handle.kind) == publicKey },
        )
        browserOk(FillKeyResponse(publicKey = publicKey, name = approved.name))
    }
}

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
