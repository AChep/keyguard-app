package com.artemchep.keyguard.common.service.browser

import arrow.core.getOrElse
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.isPasswordHidden
import com.artemchep.keyguard.common.service.session.BrowserExtensionSessionDependencies
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserCardDetails
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserCardSuggestion
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserCardTargets
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserReply
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import com.artemchep.keyguard.feature.browserextension.protocol.FillCardRequest
import com.artemchep.keyguard.feature.browserextension.protocol.FillCardResponse
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestCardsRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestCardsResponse
import com.artemchep.keyguard.feature.browserextension.protocol.browserOk
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.todayIn

private const val PAGE_SIZE = 50
private val CARD_LENGTHS = 12..19
private val CARD_MONTH = Regex("0?[1-9]|1[0-2]")
private val CARD_YEAR = Regex("[0-9]{2}|[0-9]{4}")

private data class CardHandle(
    val accountId: String,
    val cipherId: String,
    val revision: Instant,
    val origin: String,
    val targets: BrowserCardTargets,
    val privateWindow: Boolean,
) : BrowserHandle

/** Cards can be used anywhere. Only the explicit, one-time approval authorizes their release. */
@Suppress("LongParameterList")
internal class BrowserCards(
    private val vaultAccess: BrowserVaultAccess,
    private val approvals: BrowserApprovals,
    private val handles: BrowserHandles,
    private val requestLog: BrowserRequestLog,
    private val session: () -> BrowserExtensionSession,
    private val pairing: () -> BrowserPairing?,
    private val runId: () -> String?,
    private val tldService: TldService,
) {
    suspend fun suggest(request: SuggestCardsRequest): BrowserReply {
        if (request.offset < 0) fail(BrowserError.INVALID_REQUEST)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        vault.dependencies.checkTargets(request.origin, request.targets, tldService)
        val cards = vault.dependencies.cards().drop(request.offset)
        val listed = cards.take(PAGE_SIZE)
        val details = if (request.includeDetails == true) {
            vault.dependencies.cardDetails(listed)
        } else {
            emptyList()
        }
        checkVault(vault)
        val items = listed.mapIndexed { index, item ->
            val card = requireNotNull(item.card)
            val handle = CardHandle(
                accountId = item.accountId,
                cipherId = item.id,
                revision = item.revisionDate,
                origin = request.origin,
                targets = request.targets,
                privateWindow = request.privateWindow == true,
            )
            BrowserCardSuggestion(
                handle = handles.issue(handle),
                brand = card.creditCardType?.name,
                last4 = card.digits().takeLast(4),
                details = details.getOrNull(index),
            )
        }
        return browserOk(SuggestCardsResponse(items, truncated = cards.size > PAGE_SIZE))
    }

    suspend fun fill(request: FillCardRequest): BrowserReply = requestLog.recorded(
        session, pairing, CliAgentUsageHistoryRequestType.BROWSER_FILL_CARD, request.privateWindow == true,
    ) { usage ->
        val handle = handles.resolve(request.handle) as? CardHandle
            ?: fail(BrowserError.INVALID_REQUEST)
        if (handle.origin != request.origin || handle.targets != request.targets ||
            handle.privateWindow != (request.privateWindow == true)
        ) fail(BrowserError.NOT_ALLOWED)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val page = vault.dependencies.checkTargets(handle.origin, handle.targets, tldService)
        val item = vault.dependencies.card(handle)
        usage.origin = page.origin
        usage.cipherId = item.id
        val card = requireNotNull(item.card)
        val targets = request.targets.copy(
            name = request.targets.name.takeUnless { card.cardholderName.isNullOrBlank() },
            brand = request.targets.brand.takeIf { card.creditCardType != null },
            code = request.targets.code.takeUnless { card.code.isNullOrBlank() },
        )
        approve(vault, page, item, targets)
        vault.dependencies.checkTargets(handle.origin, handle.targets, tldService)
        val current = vault.dependencies.card(handle)
        if (current.card != card || current.reprompt != item.reprompt) {
            fail(BrowserError.NOT_ALLOWED)
        }
        checkVault(vault)
        browserOk(
            FillCardResponse(
                number = card.digits(),
                brand = targets.brand?.let { card.creditCardType?.name },
                name = targets.name?.let { card.cardholderName },
                month = targets.month?.let { card.expMonth?.trim() },
                year = targets.year?.let { card.expYear?.trim() },
                code = targets.code?.let { card.code },
            ),
        )
    }

    private suspend fun approve(vault: BrowserVault, page: BrowserPage, item: DSecret, targets: BrowserCardTargets) {
        val run = runId() ?: fail(BrowserError.UNAUTHORIZED)
        val account = vault.dependencies.accountNames()[item.accountId]
        val masked = "•••• " + requireNotNull(item.card).digits().takeLast(4)
        approvals.approveRelease(
            key = vault.key,
            session = session(),
            pairing = pairing() ?: fail(BrowserError.UNPAIRED),
            runId = run,
            grant = BrowserGrant(run, page.origin, item.accountId, item.id),
            reprompt = item.reprompt,
            // Cards have no URI match and can never use a remembered grant.
            matched = false,
        ) { window ->
            val release = item.toRelease(page, page.origin, masked, account, window)
            BrowserOperation.FillCard(release, targets)
        }.getOrElse { fail(it) }
    }

    private suspend fun checkVault(vault: BrowserVault) {
        currentCoroutineContext().ensureActive()
        if (!vaultAccess.isCurrent(vault.key)) fail(BrowserError.VAULT_LOCKED)
    }
}

private fun fail(error: BrowserError): Nothing = throw BrowserRequestException(error)

private suspend fun BrowserExtensionSessionDependencies.checkTargets(
    origin: String,
    targets: BrowserCardTargets,
    tldService: TldService,
): BrowserPage {
    val expiry = setOfNotNull(targets.month, targets.year)
    if (expiry.size > 1 || listOfNotNull(targets.name, targets.brand).any { it != origin && it != targets.number }) {
        fail(BrowserError.NOT_ALLOWED)
    }
    val recipients = setOfNotNull(origin, targets.number, targets.code) + expiry
    val pages = recipients.associateWith {
        val page = BrowserPage.parseOrigin(it) ?: fail(BrowserError.INVALID_REQUEST)
        if (page.scheme != "https" || isBlocked(page)) fail(BrowserError.NOT_ALLOWED)
        page
    }
    // A merchant can host expiry separately. A separate security code must stay
    // within the number provider's site, even when both share a public suffix.
    val number = pages.getValue(targets.number)
    val extra = setOfNotNull(targets.code, expiry.singleOrNull()?.takeUnless { it == origin }) - targets.number
    for (recipient in extra) {
        val page = pages.getValue(recipient)
        if (recipient == origin ||
            page.url.port != number.url.port ||
            page.site(tldService) != number.site(tldService)
        ) {
            fail(BrowserError.NOT_ALLOWED)
        }
    }
    return pages.getValue(origin)
}

private fun DSecret.Card.digits() = number.orEmpty().replace(" ", "").replace("-", "")

private suspend fun BrowserExtensionSessionDependencies.cardDetails(items: List<DSecret>): List<BrowserCardDetails> {
    if (items.isEmpty()) return emptyList()
    val accounts = accountNames()
    val folders = folderNames(items)
    return items.map { item ->
        BrowserCardDetails(
            title = item.name,
            account = accounts[item.accountId].orEmpty(),
            folder = item.folderId?.let { folders[item.accountId to it] },
            revisionDate = item.revisionDate.toString(),
        )
    }
}

private fun cardYearMonth(month: String?, year: String?): YearMonth? {
    val m = month?.trim()?.takeIf(CARD_MONTH::matches)
    val y = year?.trim()?.takeIf(CARD_YEAR::matches)
    if (m == null || y == null) return null
    val fullYear = if (y.length == 2) 2000 + y.toInt() else y.toInt()
    return YearMonth(fullYear, m.toInt())
}

/** Both printed months are inclusive. Only the start date may be absent. */
internal fun DSecret.Card.isActiveForAutofill(today: LocalDate): Boolean {
    val expiry = cardYearMonth(expMonth, expYear) ?: return false
    val hasStart = !fromMonth.isNullOrBlank() || !fromYear.isNullOrBlank()
    val start = cardYearMonth(fromMonth, fromYear)
    return today <= expiry.lastDay && (!hasStart || (start != null && start.firstDay <= today))
}

private suspend fun BrowserExtensionSessionDependencies.cards(): List<DSecret> {
    val collections = getCollections().first()
    val items = filterHiddenProfiles(getCiphers = getCiphers, getProfiles = getProfiles).first()
    val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
    return items
        .filter { item ->
            val card = item.card ?: return@filter false
            val number = card.digits()
            item.type == DSecret.Type.Card && !item.archived && !item.deleted && !item.isPasswordHidden(collections) &&
                number.length in CARD_LENGTHS && number.all { it in '0'..'9' } && card.isActiveForAutofill(today)
        }
        .sortedByDescending { it.favorite }
}

private suspend fun BrowserExtensionSessionDependencies.card(handle: CardHandle): DSecret =
    cards().firstOrNull {
        it.accountId == handle.accountId && it.id == handle.cipherId && it.revisionDate == handle.revision
    } ?: fail(BrowserError.NOT_ALLOWED)
