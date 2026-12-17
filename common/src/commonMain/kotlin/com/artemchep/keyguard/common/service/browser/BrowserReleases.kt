package com.artemchep.keyguard.common.service.browser

import arrow.core.getOrElse
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.session.BrowserExtensionSessionDependencies
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserReply
import com.artemchep.keyguard.feature.browserextension.protocol.HandleRequest

/**
 * Where a release goes, and the [vault] session that serves it: the
 * [page], and [topSite] when the page is a frame of another site's page.
 * The prompt shows the [site], and a grant covers the item on it: the site
 * of the page, see [BrowserPage.site], or a card's origin.
 */
internal class BrowserReleaseTarget(
    val vault: BrowserVault,
    val page: BrowserPage,
    val site: String,
    val topSite: String?,
)

/**
 * The steps of one session that release a secret of an item to a page:
 * the request log, the checks of the page, the prompt, and the check of
 * the item after the user approved it.
 */
@Suppress("LongParameterList") // One dependency per concern.
internal class BrowserReleases(
    private val vaultAccess: BrowserVaultAccess,
    private val approvals: BrowserApprovals,
    private val requestLog: BrowserRequestLog,
    private val tldService: TldService,
    private val session: () -> BrowserExtensionSession,
    private val pairing: () -> BrowserPairing?,
    /** The run token of the session, which the approvals of the run belong to; `null` without one. */
    private val runId: () -> String?,
) {
    /** See [BrowserRequestLog.recorded]; [privateWindow] is the field of the request. */
    suspend fun recorded(
        type: CliAgentUsageHistoryRequestType,
        privateWindow: Boolean?,
        block: suspend (BrowserUsage) -> BrowserReply,
    ): BrowserReply = requestLog.recorded(session, pairing, type, privateWindow == true, block)

    /**
     * The page of a `fill`, `totp` or `fill_key` [request] on the [site] of
     * its handle, in the unlocked vault, if the user doesn't block autofill
     * on it; with the page that embeds its frame, if the request names one.
     * Records the origin of the page in the [usage].
     */
    suspend fun open(
        request: HandleRequest,
        site: String,
        usage: BrowserUsage,
    ): BrowserReleaseTarget {
        val page = BrowserPage.parse(request.url)
            ?: fail(BrowserError.INVALID_REQUEST)
        val topPage = request.topOrigin?.let { origin ->
            BrowserPage.parseOrigin(origin) ?: fail(BrowserError.INVALID_REQUEST)
        }
        usage.origin = page.origin
        // A handle never leaves the site of the page it was issued for.
        if (page.site(tldService) != site) fail(BrowserError.NOT_ALLOWED)
        val vault = vaultAccess.currentVault()
            ?: fail(BrowserError.VAULT_LOCKED)
        if (vault.dependencies.isBlocked(page)) fail(BrowserError.NOT_ALLOWED)
        val topSite = topPage
            ?.site(tldService)
            ?.takeIf { it != site }
        return BrowserReleaseTarget(vault, page, site, topSite)
    }

    /**
     * Asks the user to approve the [operation] that releases the [item] to
     * the target [to], unless a grant covers it, see
     * [BrowserApprovals.approveRelease].
     *
     * @param username What the prompt shows as the username of the [item].
     * @param matched Whether the [item] matches the page. The prompt notes
     *   that an unmatched item isn't saved for the site.
     * @param coverable Whether a grant may cover the release, as it may for
     *   an item that matches the page. A frame of another site's page is
     *   never covered.
     * @param allowPrompt When false, refuse any release that would require a prompt.
     * @param addUri What the prompt offers to add to the [item], if anything.
     */
    suspend fun approve(
        to: BrowserReleaseTarget,
        item: DSecret,
        username: String?,
        matched: Boolean = true,
        coverable: Boolean = matched,
        addUri: String? = null,
        allowPrompt: Boolean = true,
        operation: (BrowserRelease) -> BrowserOperation,
    ): BrowserApproval.Approved {
        val pairing = pairing()
            ?: fail(BrowserError.UNPAIRED)
        val runId = runId()
            ?: fail(BrowserError.UNAUTHORIZED)
        val accountName = to.vault.dependencies.accountNames()[item.accountId]
        val grant = BrowserGrant(
            runId = runId,
            site = to.site,
            accountId = item.accountId,
            cipherId = item.id,
        )
        return approvals.approveRelease(
            key = to.vault.key,
            session = session(),
            pairing = pairing,
            runId = runId,
            grant = grant,
            reprompt = item.reprompt,
            // A frame of another site's page: the page around it may be anyone's.
            coverable = coverable && to.topSite == null,
            allowPrompt = allowPrompt,
        ) { approvalWindow ->
            val release = item.toRelease(
                page = to.page,
                site = to.site,
                username = username,
                accountName = accountName,
                approvalWindow = approvalWindow,
                topSite = to.topSite,
                matched = matched,
                addUri = addUri,
            )
            operation(release)
        }.getOrElse { fail(it) }
    }

    /**
     * The item as it is now, after the user approved its release to the
     * target [to] as the [approved] item: [read] reads it. Refuses if the
     * approval no longer covers it: the vault session ended, the page was
     * blocked, the item is gone, it turned on master-password re-prompt, or
     * [covers] is false. A change that asks for less, such as turning
     * re-prompt off, is still covered.
     */
    suspend fun approvedItem(
        to: BrowserReleaseTarget,
        approved: DSecret,
        read: suspend BrowserExtensionSessionDependencies.() -> DSecret?,
        covers: suspend BrowserExtensionSessionDependencies.(DSecret) -> Boolean,
    ): DSecret {
        val dependencies = to.vault.dependencies
        val current = dependencies.read()
        val blocked = dependencies.isBlocked(to.page)
        val covered = current == null || dependencies.covers(current)
        // After the reads: a lock during them ends the release too.
        vaultAccess.requireCurrent(to.vault.key)
        return when {
            blocked -> fail(BrowserError.NOT_ALLOWED)
            current == null -> fail(BrowserError.INVALID_REQUEST)
            // Only an item with re-prompt asks for the user's identity to approve it.
            current.reprompt && !approved.reprompt -> fail(BrowserError.NOT_ALLOWED)
            !covered -> fail(BrowserError.NOT_ALLOWED)
            else -> current
        }
    }
}
