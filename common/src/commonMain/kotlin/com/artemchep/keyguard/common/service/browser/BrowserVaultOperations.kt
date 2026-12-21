package com.artemchep.keyguard.common.service.browser

import arrow.core.getOrElse
import arrow.optics.Getter
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.AddUriCipherRequest
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.model.UrlBlockScope
import com.artemchep.keyguard.common.model.displayName
import com.artemchep.keyguard.common.model.isPasswordHidden
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.passkey.canStorePasskey
import com.artemchep.keyguard.common.service.passkey.toWebAuthnCredential
import com.artemchep.keyguard.common.service.session.BrowserExtensionSessionDependencies
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.blocksFill
import com.artemchep.keyguard.common.usecase.blocksSave
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserEmailAliasProvider
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserReply
import com.artemchep.keyguard.feature.browserextension.protocol.CreateEmailAliasRequest
import com.artemchep.keyguard.feature.browserextension.protocol.CreateEmailAliasResponse
import com.artemchep.keyguard.feature.browserextension.protocol.FillResponse
import com.artemchep.keyguard.feature.browserextension.protocol.GenerateRequest
import com.artemchep.keyguard.feature.browserextension.protocol.GenerateResponse
import com.artemchep.keyguard.feature.browserextension.protocol.HandleRequest
import com.artemchep.keyguard.feature.browserextension.protocol.ListEmailAliasProvidersRequest
import com.artemchep.keyguard.feature.browserextension.protocol.ListEmailAliasProvidersResponse
import com.artemchep.keyguard.feature.browserextension.protocol.ListLinksRequest
import com.artemchep.keyguard.feature.browserextension.protocol.NeverSaveRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SavePreviewRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SavePreviewResponse
import com.artemchep.keyguard.feature.browserextension.protocol.SaveRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SearchItem
import com.artemchep.keyguard.feature.browserextension.protocol.SearchRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SearchResponse
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestItem
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestPasskey
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestResponse
import com.artemchep.keyguard.feature.browserextension.protocol.TotpResponse
import com.artemchep.keyguard.feature.browserextension.protocol.browserOk
import com.artemchep.keyguard.feature.generator.PasswordGeneratorConfigReader
import com.artemchep.keyguard.util.webauthn.WebAuthnAllowedCredentialDescriptors
import com.artemchep.keyguard.util.webauthn.canAnswer
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * The requests of one session that reach the vault, README section 5:
 * `suggest`, `search`, `list_links`, `fill`, `totp`, `generate`, `save` and `never_save`. The passkey requests
 * are served by [BrowserPasskeyCeremony]. The session checks the
 * gate of each request before it gets here.
 */
@Suppress("TooManyFunctions", "LongParameterList") // One function per step of the requests, one dependency per concern.
internal class BrowserVaultOperations(
    private val vaultAccess: BrowserVaultAccess,
    approvals: BrowserApprovals,
    private val saveWindows: BrowserSaveWindows,
    private val requestLog: BrowserRequestLog,
    private val cryptoGenerator: CryptoGenerator,
    private val tldService: TldService,
    private val passwordGenerator: PasswordGeneratorConfigReader,
    /** Checks the relying party of a `suggest`. */
    private val passkeys: BrowserPasskeys,
    private val logRepository: LogRepository,
    private val session: () -> BrowserExtensionSession,
    private val pairing: () -> BrowserPairing?,
    runId: () -> String?,
    private val handles: BrowserHandles = BrowserHandles(cryptoGenerator),
) {
    private val releases = BrowserReleases(
        vaultAccess, approvals, requestLog, tldService, session, pairing, runId,
    )

    val cards = BrowserCards(vaultAccess, releases, handles, tldService)

    val identities = BrowserIdentities(vaultAccess, releases, handles)

    val keys = BrowserKeys(vaultAccess, releases, handles, tldService)

    /**
     * The logins that match the page of the request, by a URI or by a name
     * alike its site, and with `"passkey"`, the logins with a passkey of the
     * relying party; with their handles. Only the logins that match the page
     * by a URI are matched, see [uriMatcher]. The one used last on this device
     * comes first, marked.
     */
    @Suppress("ReturnCount") // Each refusal has its own error code.
    suspend fun suggest(request: SuggestRequest): BrowserReply {
        val page = BrowserPage.parse(request.url) ?: fail(BrowserError.INVALID_REQUEST)
        val kinds = request.kinds ?: listOf(KIND_LOGIN)
        val requestedRpId = request.rpId?.takeIf { KIND_PASSKEY in kinds }
        if (KIND_PASSKEY in kinds && requestedRpId.isNullOrBlank()) {
            return BrowserReply.Error(BrowserError.INVALID_REQUEST)
        }
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val dependencies = vault.dependencies
        val blocks = dependencies.urlBlocksOf(page)
        // A rule that blocks autofill blocks saving too.
        if (blocks.any { it.blocksFill }) {
            val response = SuggestResponse(blocked = true, saveBlocked = true, truncated = false, items = emptyList())
            return browserOk(response)
        }
        // The page learns only the passkeys of a relying party it may use.
        val rpId = requestedRpId?.let { passkeys.validateRpId(it, page.origin) }
        if (requestedRpId != null && rpId == null) return BrowserReply.Error(BrowserError.SECURITY)
        val logins = if (KIND_LOGIN in kinds) dependencies.matches(page) else emptyList()
        val pageLogins = logins.mapTo(mutableSetOf()) { it.accountId to it.id }
        val passkeyLogins = rpId
            ?.let { dependencies.passkeyLogins(it) }
            .orEmpty()
            // A login of the page is listed once, with its passkeys.
            .filter { login -> (login.accountId to login.id) !in pageLogins }
        val found = logins + passkeyLogins
        val lastUsed = dependencies.lastUsed(found)
        // Most recently used first, before the list is cut. The sort is
        // stable: the logins never used follow in the order of the match.
        val matches = found.sortedByDescending { lastUsed[it.id] }
        val listed = matches.take(MAX_SUGGESTIONS)
        val site = page.site(tldService)
        val accountNames = dependencies.accountNames()
        val collections = dependencies.getCollections().first()
        val folderNames = dependencies.folderNames(listed)
        val isMatched = dependencies.uriMatcher(page, strictHttp = true)
        // Finish the suspending URI checks before issuing any handles.
        val checked = listed.map { cipher ->
            val matched = (cipher.accountId to cipher.id) in pageLogins && isMatched(cipher)
            cipher to matched
        }
        vaultAccess.requireCurrent(vault.key)
        val items = checked
            .mapIndexed { index, (cipher, matched) ->
                suggestion(
                    cipher = cipher,
                    site = site,
                    rpId = rpId,
                    accountNames = accountNames,
                    collections = collections,
                    folderNames = folderNames,
                    matched = matched,
                    lastUsed = index == 0 && cipher.id in lastUsed,
                    includeIcons = request.includeIcons,
                )
            }
        val response = SuggestResponse(
            blocked = false,
            saveBlocked = blocks.any { it.blocksSave },
            truncated = matches.size > MAX_SUGGESTIONS,
            items = items,
        )
        return browserOk(response)
    }

    private fun suggestion(
        cipher: DSecret,
        site: String,
        rpId: String?,
        accountNames: Map<String, String>,
        collections: List<DCollection>,
        folderNames: Map<Pair<String, String>, String>,
        matched: Boolean,
        lastUsed: Boolean,
        includeIcons: Boolean?,
    ): SuggestItem {
        // Unmatched for a login listed by its name or for its passkeys: a release of it always prompts.
        val handle = BrowserItemHandle(
            accountId = cipher.accountId,
            cipherId = cipher.id,
            site = site,
            matched = matched,
        )
        val passkeys = rpId?.let { id ->
            cipher.discoverablePasskeys(id).map { passkey ->
                val passkeyHandle = BrowserPasskeyHandle(
                    accountId = cipher.accountId,
                    cipherId = cipher.id,
                    credentialId = passkey.credentialId,
                    rpId = id,
                )
                SuggestPasskey(
                    handle = handles.issue(passkeyHandle),
                    userName = passkey.userName.orEmpty(),
                    userDisplayName = passkey.userDisplayName?.takeIf { it.isNotEmpty() },
                )
            }
        }
        val uris = cipher.itemUris()
        return SuggestItem(
            icon = cipher.browserIcon(includeIcons),
            handle = handles.issue(handle),
            name = cipher.name,
            username = cipher.login?.username?.takeIf { it.isNotEmpty() },
            account = accountNames[cipher.accountId].orEmpty(),
            hasPassword = !cipher.login?.password.isNullOrEmpty(),
            hasTotp = cipher.totpToken() != null,
            reprompt = cipher.reprompt,
            passkeys = passkeys,
            lastUsed = true.takeIf { lastUsed },
            passwordHidden = true.takeIf { cipher.isPasswordHidden(collections) },
            favorite = true.takeIf { cipher.favorite },
            matched = matched,
            uris = uris.listed,
            uriCount = uris.count,
            regexUris = uris.regexIndices,
            folder = cipher.folderId?.let { folderNames[cipher.accountId to it] },
            revisionDate = cipher.revisionDate.toString(),
        )
    }

    /**
     * The logins whose name, username or URI host holds the query, with
     * their handles: those that match the page by a URI first, see
     * [uriMatcher], then those whose name starts with it. Metadata only; a
     * release of an unmatched one prompts.
     */
    @Suppress("ReturnCount") // Each refusal has its own error code.
    suspend fun search(request: SearchRequest): BrowserReply {
        val query = request.query.trim()
        if (!query.isValidQuery()) {
            return BrowserReply.Error(BrowserError.INVALID_REQUEST)
        }
        val page = BrowserPage.parse(request.url)
            ?: return BrowserReply.Error(BrowserError.INVALID_REQUEST)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val dependencies = vault.dependencies
        if (dependencies.isBlocked(page)) {
            return browserOk(SearchResponse(blocked = true, truncated = false, items = emptyList()))
        }
        val needle = query.lowercase()
        val isMatched = dependencies.uriMatcher(page, strictHttp = true)
        val found = dependencies.logins()
            .filter { it.holds(needle) }
            // By a URI only: search doesn't list by a name alike the page.
            .map { cipher -> cipher to isMatched(cipher) }
            .sortedWith(
                compareBy<Pair<DSecret, Boolean>> { (cipher, matched) ->
                    when {
                        matched -> 0
                        cipher.name.startsWith(query, ignoreCase = true) -> 1
                        else -> 2
                    }
                }.thenBy(String.CASE_INSENSITIVE_ORDER) { (cipher, _) -> cipher.name },
            )
        val site = page.site(tldService)
        val accountNames = dependencies.accountNames()
        val collections = dependencies.getCollections().first()
        vaultAccess.requireCurrent(vault.key)
        val items = found
            .take(MAX_SEARCH_RESULTS)
            .map { (cipher, matched) ->
                searchItem(cipher, site, matched, accountNames, collections, request.includeIcons)
            }
        val response = SearchResponse(
            blocked = false,
            truncated = found.size > MAX_SEARCH_RESULTS,
            items = items,
        )
        return browserOk(response)
    }

    /** Navigation from the popup also works on a new tab, where there is no page to fill. */
    suspend fun listLinks(request: ListLinksRequest): BrowserReply {
        val query = request.query?.trim()
        if (request.offset < 0 || (query != null && !query.isValidQuery())) {
            return BrowserReply.Error(BrowserError.INVALID_REQUEST)
        }
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val result = vault.dependencies.logins().linkPage(query, request.offset, request.includeIcons)
        return browserOk(result)
    }

    private fun searchItem(
        cipher: DSecret,
        site: String,
        matched: Boolean,
        accountNames: Map<String, String>,
        collections: List<DCollection>,
        includeIcons: Boolean?,
    ): SearchItem {
        val handle = BrowserItemHandle(
            accountId = cipher.accountId,
            cipherId = cipher.id,
            site = site,
            matched = matched,
        )
        val uris = cipher.itemUris()
        return SearchItem(
            icon = cipher.browserIcon(includeIcons),
            handle = handles.issue(handle),
            name = cipher.name,
            username = cipher.login?.username?.takeIf { it.isNotEmpty() },
            account = accountNames[cipher.accountId].orEmpty(),
            hasPassword = !cipher.login?.password.isNullOrEmpty(),
            hasTotp = cipher.totpToken() != null,
            reprompt = cipher.reprompt,
            matched = matched,
            passwordHidden = true.takeIf { cipher.isPasswordHidden(collections) },
            favorite = true.takeIf { cipher.favorite },
            uris = uris.listed,
            uriCount = uris.count,
            regexUris = uris.regexIndices,
        )
    }

    private data class ItemUris(
        val listed: List<String>?,
        val regexIndices: List<Int>?,
        val count: Int?,
    )

    /** The same linked URIs for a login in both `suggest` and `search`. */
    private fun DSecret.itemUris(): ItemUris {
        // A long URI such as a data URL could exceed the reply size limit.
        // Skip it in full so a copy always gives the exact saved value.
        val listed = uris.asSequence()
            .filter { it.uri.length <= MAX_ITEM_URI_LENGTH }
            .take(MAX_ITEM_URIS)
            .toList()
        return ItemUris(
            listed = listed.map { it.uri }.takeIf { it.isNotEmpty() },
            regexIndices = listed.indices
                .filter { listed[it].match == DSecret.Uri.MatchType.RegularExpression }
                .takeIf { it.isNotEmpty() },
            count = uris.size.takeIf { it > listed.size },
        )
    }

    /**
     * The username and the password of the item of the handle, once the user
     * approves. Also its current one-time password, if the request asks for
     * it and the user turned on auto-copy of one-time passwords.
     */
    suspend fun fill(request: HandleRequest): BrowserReply =
        release(request, CliAgentUsageHistoryRequestType.BROWSER_FILL, BrowserOperation::Fill) { dependencies, cipher ->
            val login = cipher.login
            // A code that can't be generated is left out: it never fails the fill.
            val totp = if (request.totp == true && dependencies.getAutofillCopyTotp().first()) {
                currentTotpCode(dependencies, cipher)?.code
            } else {
                null
            }
            browserOk(
                FillResponse(
                    username = login?.username?.takeIf { it.isNotEmpty() },
                    password = login?.password?.takeIf { it.isNotEmpty() },
                    totp = totp,
                ),
            )
        }

    /** The current one-time password of the item of the handle, once the user approves. */
    suspend fun totp(request: HandleRequest, automaticStep: Boolean = false): BrowserReply =
        release(
            request,
            CliAgentUsageHistoryRequestType.BROWSER_TOTP,
            BrowserOperation::Totp,
            automaticStep = automaticStep,
        ) { dependencies, cipher ->
            val code = currentTotpCode(dependencies, cipher)
                ?: fail(BrowserError.INVALID_REQUEST)
            // The item recheck can suspend. Never send a code that needs another wait.
            if (automaticStep && code.waitUntil(Clock.System.now()) != null) fail(BrowserError.NOT_ALLOWED)
            browserOk(TotpResponse(code = code.code))
        }

    /** The current time-based one-time password of [cipher], or `null` if it has none or it can't be generated. */
    private suspend fun currentTotpCode(
        dependencies: BrowserExtensionSessionDependencies,
        cipher: DSecret,
    ): TotpCode? {
        val token = cipher.totpToken() ?: return null
        return dependencies.getTotpCode(token).first().getOrNull()
    }

    private suspend fun BrowserVault.requireAliasAccess(page: BrowserPage) {
        if (dependencies.isBlocked(page)) fail(BrowserError.NOT_ALLOWED)
        vaultAccess.requireCurrent(key)
    }

    suspend fun listEmailAliasProviders(request: ListEmailAliasProvidersRequest): BrowserReply {
        val page = BrowserPage.parse(request.url) ?: fail(BrowserError.INVALID_REQUEST)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        vault.requireAliasAccess(page)
        val providers = vault.dependencies.emailAliases
            .providers(vault.key.session.id, page.origin, cryptoGenerator)
            .map { (key, config) ->
                BrowserEmailAliasProvider(handles.issue(key), key.name, config.emailRelay.name)
            }
        vault.requireAliasAccess(page)
        return browserOk(ListEmailAliasProvidersResponse(providers))
    }

    suspend fun createEmailAlias(request: CreateEmailAliasRequest): BrowserReply =
        recorded(CliAgentUsageHistoryRequestType.BROWSER_CREATE_EMAIL_ALIAS, request.privateWindow) { usage ->
            val page = BrowserPage.parse(request.url)
                ?: fail(BrowserError.INVALID_REQUEST)
            usage.origin = page.origin
            val vault = vaultAccess.currentVault()
                ?: fail(BrowserError.VAULT_LOCKED)
            val key = handles.resolve(request.handle) as? BrowserAliasProviderHandle
                ?: fail(BrowserError.INVALID_REQUEST)
            val aliases = vault.dependencies.emailAliases
            val config = aliases.providers(vault.key.session.id, page.origin, cryptoGenerator, onlyId = key.id)[key]
                ?: fail(BrowserError.INVALID_REQUEST)
            vault.requireAliasAccess(page)
            val alias = aliases.create(config, request.privateWindow == true)
                ?: fail(BrowserError.NOT_ALLOWED)
            vault.requireAliasAccess(page)
            browserOk(CreateEmailAliasResponse(alias))
        }

    /** A new password with the user's generator settings. Works while the vault is locked. */
    suspend fun generate(request: GenerateRequest): BrowserReply {
        val page = request.url?.let(BrowserPage::parse)
        if (request.url != null && page == null) return BrowserReply.Error(BrowserError.INVALID_REQUEST)
        val password = passwordGenerator.generate(page?.host)
        return password
            ?.let { browserOk(GenerateResponse(password = it)) }
            ?: BrowserReply.Error(BrowserError.NOT_SUPPORTED)
    }

    /**
     * Opens the app's window that saves the login, and answers with no fields
     * once it is on screen. The window shows the login of the same site and
     * username with the new password, or else a new login. One window per
     * session at a time.
     */
    suspend fun save(request: SaveRequest): BrowserReply =
        recorded(CliAgentUsageHistoryRequestType.BROWSER_SAVE, request.privateWindow) { usage ->
            val page = BrowserPage.parse(request.url)
                ?: return@recorded BrowserReply.Error(BrowserError.INVALID_REQUEST)
            usage.origin = page.origin
            val dependencies = vaultAccess.dependencies()
                ?: return@recorded BrowserReply.Error(BrowserError.VAULT_LOCKED)
            if (dependencies.isSaveBlocked(page)) return@recorded BrowserReply.Error(BrowserError.NOT_ALLOWED)
            val existing = dependencies.existingLogin(page, request)
            usage.cipherId = existing?.id
            val save = BrowserSaveRequest(
                id = cryptoGenerator.uuid(),
                session = session(),
                pairingName = pairing()?.name,
                webScheme = page.scheme,
                webDomain = page.host,
                username = request.username?.takeIf { it.isNotEmpty() },
                password = request.password?.takeIf { it.isNotEmpty() },
                cipherId = existing?.id,
            )
            if (!saveWindows.open(save)) return@recorded BrowserReply.Error(BrowserError.BUSY)
            val error = try {
                saveWindows.awaitShown(save.id)
            } catch (e: CancellationException) {
                // The request was cancelled before the window showed: it closes.
                saveWindows.close(save.id)
                throw e
            }
            error?.let { return@recorded BrowserReply.Error(it) }
            browserOk()
        }

    /**
     * Adds a blocked URI that stops the offer to save a login on the site of
     * the page, as the user asked in the save bar; answers with no fields.
     * Adds nothing if saving is already blocked there.
     */
    suspend fun neverSave(request: NeverSaveRequest): BrowserReply =
        recorded(CliAgentUsageHistoryRequestType.BROWSER_NEVER_SAVE, request.privateWindow) { usage ->
            val page = BrowserPage.parse(request.url)
                ?: return@recorded BrowserReply.Error(BrowserError.INVALID_REQUEST)
            usage.origin = page.origin
            val dependencies = vaultAccess.dependencies()
                ?: return@recorded BrowserReply.Error(BrowserError.VAULT_LOCKED)
            if (!dependencies.isSaveBlocked(page)) {
                val rule = DGlobalUrlBlock(
                    name = page.host,
                    description = "",
                    // The base domain of the host: the whole site.
                    uri = "${page.scheme}://${page.host}",
                    mode = MatchDetection.Domain,
                    createdDate = Clock.System.now(),
                    enabled = true,
                    // Autofill skips the offer while the vault is locked as well.
                    exposed = true,
                    scope = UrlBlockScope.SAVE,
                )
                dependencies.addUrlBlock(rule)
                    .attempt()
                    .bind()
                    .onLeft { e ->
                        val message = "Failed to add a blocked URI: ${e::class.simpleName}"
                        logRepository.post(TAG, message, LogLevel.WARNING)
                        return@recorded BrowserReply.Error(BrowserError.NOT_ALLOWED)
                    }
            }
            browserOk()
        }

    /** A step never prompts. If the code is about to roll over, recheck the grant after waiting. */
    private suspend fun approveTotpStep(
        request: HandleRequest,
        to: BrowserReleaseTarget,
        cipher: DSecret,
        matched: Boolean,
    ): BrowserApproval.Approved {
        if (!matched || request.topOrigin != null || to.page.scheme != "https") fail(BrowserError.NOT_ALLOWED)
        suspend fun checkGrant() = releases.approve(
            to = to,
            item = cipher,
            username = cipher.login?.username,
            allowPrompt = false,
            operation = BrowserOperation::Totp,
        )
        val grant = checkGrant()
        val code = currentTotpCode(to.vault.dependencies, cipher) ?: fail(BrowserError.INVALID_REQUEST)
        val now = Clock.System.now()
        val boundary = code.waitUntil(now) ?: return grant
        // Expiration uses wall time and delay uses monotonic time. Allow for
        // small differences without following a backwards clock adjustment.
        delay((boundary - now).coerceAtMost(ROLLOVER_WINDOW) + ROLLOVER_MARGIN)
        if (Clock.System.now() < boundary) fail(BrowserError.NOT_ALLOWED)
        return checkGrant()
    }

    /** The next usable period boundary, or null when this code is ready to fill. */
    private fun TotpCode.waitUntil(now: Instant): Instant? {
        val period = counter as? TotpCode.TimeBasedCounter ?: fail(BrowserError.INVALID_REQUEST)
        // Rounding to the nearest second can produce the next code before its period starts.
        val start = period.expiration - period.duration
        return when {
            now < start -> start
            period.expiration - now <= ROLLOVER_WINDOW -> period.expiration
            else -> null
        }
    }

    /**
     * Releases a secret of the item of the handle in [request] to its page:
     * checks that the page is on the site of the handle and that the user
     * approves the [operation], then answers with what [answer] reads from
     * the item as it is, if the approval still covers it, see
     * [BrowserReleases.approvedItem]. Then records the use of the item,
     * unless the page is of a private window, and adds the page to an
     * unmatched item, if the user asked. One vault session serves the whole
     * release.
     */
    private suspend fun release(
        request: HandleRequest,
        type: CliAgentUsageHistoryRequestType,
        operation: (BrowserRelease) -> BrowserOperation,
        automaticStep: Boolean = false,
        answer: suspend (BrowserExtensionSessionDependencies, DSecret) -> BrowserReply,
    ): BrowserReply = releases.recorded(type, request.privateWindow) { usage ->
        val handle = handles.resolve(request.handle) as? BrowserItemHandle
            ?: fail(BrowserError.INVALID_REQUEST)
        val to = releases.open(request, handle.site, usage)
        val dependencies = to.vault.dependencies
        val cipher = dependencies.login(handle)
            ?: fail(BrowserError.INVALID_REQUEST)
        usage.cipherId = cipher.id
        if (type == CliAgentUsageHistoryRequestType.BROWSER_TOTP && cipher.totpToken() == null) {
            fail(BrowserError.INVALID_REQUEST)
        }
        // A matched handle doesn't outlive an edit of the item's URIs.
        val matched = handle.matched && dependencies.uriMatcher(to.page, strictHttp = true)(cipher)
        // What `AddUriCipher` writes; offered only for an item the user can edit.
        val addUri = "${to.page.scheme}://${to.page.host}"
            .takeIf { !matched && dependencies.canEdit(cipher) }
        val approval = if (automaticStep) {
            approveTotpStep(request, to, cipher, matched)
        } else {
            releases.approve(
                to = to,
                item = cipher,
                username = cipher.login?.username,
                matched = matched,
                addUri = addUri,
                operation = operation,
            )
        }
        val item = releases.approvedItem(
            to = to,
            approved = cipher,
            read = { login(handle) },
            // An item matched at approval must still match.
            covers = { !matched || uriMatcher(to.page, strictHttp = true)(it) },
        )
        answer(dependencies, item).also { reply ->
            if (reply is BrowserReply.Ok) {
                // A private window leaves no use, which would rank the item first on the site.
                if (request.privateWindow != true) {
                    val history = AddCipherOpenedHistoryRequest(
                        accountId = item.accountId,
                        cipherId = item.id,
                    )
                    dependencies.addCipherUsedAutofillHistory(history).attempt().bind()
                }
                if (approval.addUri) dependencies.addPage(item, to.page)
            }
        }
    }

    /** See [BrowserRequestLog.recorded]; [privateWindow] is the field of the request. */
    private suspend fun recorded(
        type: CliAgentUsageHistoryRequestType,
        privateWindow: Boolean?,
        block: suspend (BrowserUsage) -> BrowserReply,
    ): BrowserReply = requestLog.recorded(session, pairing, type, privateWindow == true, block)

    /** The logins of the visible accounts, best match first. */
    private suspend fun BrowserExtensionSessionDependencies.matches(page: BrowserPage): List<DSecret> {
        val logins = logins()
        if (logins.isEmpty()) return emptyList()
        val target = AutofillTarget(
            links = listOf(page.link),
            hints = listOf(AutofillHint.USERNAME, AutofillHint.PASSWORD),
            maxCount = MAX_SUGGESTIONS,
        )
        return getSuggestions(logins, Getter { it as DSecret }, target, equivalentDomainsBuilderFactory)
            .bind()
            .filterIsInstance<DSecret>()
    }

    /**
     * When each of the [logins] was last used on this device, by a fill or a
     * passkey sign-in; none if the history can't be read.
     */
    private suspend fun BrowserExtensionSessionDependencies.lastUsed(logins: List<DSecret>): Map<String, Instant> =
        getCipherLastUsed(logins.mapTo(mutableSetOf()) { it.id })
            .attempt()
            .bind()
            .getOrElse { e ->
                val message = "Failed to read the last use of the logins: ${e::class.simpleName}"
                logRepository.post(TAG, message, LogLevel.WARNING)
                emptyMap()
            }

    /** The logins of the visible accounts with a discoverable passkey of the relying party [rpId]. */
    private suspend fun BrowserExtensionSessionDependencies.passkeyLogins(rpId: String): List<DSecret> =
        logins().filter { it.discoverablePasskeys(rpId).isNotEmpty() }

    /**
     * Tells whether a URI of a login matches the [page], as the suggestions
     * score it; a name alike doesn't count. With [strictHttp], on an `http`
     * page only a URI that names `http://` counts, so an `https` login never
     * fills silently on the `http` page of its host.
     */
    private suspend fun BrowserExtensionSessionDependencies.uriMatcher(
        page: BrowserPage,
        strictHttp: Boolean,
    ): suspend (DSecret) -> Boolean {
        val httpOnly = strictHttp && page.scheme == SCHEME_HTTP
        val defaultMatchDetection = getAutofillDefaultMatchDetection().first()
        val equivalentDomainsBuilder = equivalentDomainsBuilderFactory.build()
        val url = page.link.url.toString()
        return { cipher ->
            val equivalentDomains = equivalentDomainsBuilder.getAndCache(cipher.accountId)
            cipher.uris.any { uri ->
                (!httpOnly || uri.uri.trim().startsWith("$SCHEME_HTTP://", ignoreCase = true)) &&
                    cipherUrlCheck(uri, url, defaultMatchDetection, equivalentDomains)
                        .attempt()
                        .bind()
                        .getOrElse { false }
            }
        }
    }

    /**
     * Adds the scheme and host of the [page] to the [item], as autofill does;
     * an item the user can't edit is skipped. A failure doesn't fail the release.
     */
    private suspend fun BrowserExtensionSessionDependencies.addPage(item: DSecret, page: BrowserPage) {
        if (!canEdit(item)) return
        val request = AddUriCipherRequest(
            cipherId = item.id,
            webDomain = page.host,
            webScheme = page.scheme,
        )
        addUriCipher(request)
            .attempt()
            .bind()
            .onLeft { e ->
                logRepository.post(TAG, "Failed to add the page to an item: ${e::class.simpleName}", LogLevel.WARNING)
            }
    }

    /** Whether the user may edit the login, as for storing a passkey in it. */
    private suspend fun BrowserExtensionSessionDependencies.canEdit(cipher: DSecret): Boolean =
        cipher.canStorePasskey(getCanWrite().first(), getCollections().first())

    /** The login of the [handle], as it is now. */
    private suspend fun BrowserExtensionSessionDependencies.login(handle: BrowserItemHandle): DSecret? =
        logins().firstOrNull { it.id == handle.cipherId && it.accountId == handle.accountId }

    /**
     * The login that saving [request] updates: with a URI that matches the
     * page and the same username, preferring the one with the previous
     * password. An item that asks for the master password, or that the user
     * can't edit, is never opened this way.
     */
    private suspend fun BrowserExtensionSessionDependencies.existingLogin(
        page: BrowserPage,
        request: SaveRequest,
    ): DSecret? {
        val username = request.username?.takeIf { it.isNotEmpty() } ?: return null
        val candidates = saveCandidates(page, username)
        val previousPassword = request.previousPassword
            ?.takeIf { it.isNotEmpty() }
        return candidates.firstOrNull { previousPassword != null && it.login?.password == previousPassword }
            ?: candidates.firstOrNull()
    }

    private suspend fun BrowserExtensionSessionDependencies.saveCandidates(
        page: BrowserPage,
        username: String,
    ): List<DSecret> {
        // By a URI only; on an `http` page a URI need not name `http://`.
        val matchesPage = uriMatcher(page, strictHttp = false)
        return matches(page)
            .filter { !it.reprompt && it.login?.username == username }
            .filter { matchesPage(it) && canEdit(it) }
    }

    /** An ambiguous update depends on the previous password, which the preview never receives. */
    suspend fun savePreview(request: SavePreviewRequest): BrowserReply {
        val page = BrowserPage.parse(request.url) ?: fail(BrowserError.INVALID_REQUEST)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val dependencies = vault.dependencies
        val icon = if (request.username.isNotEmpty() && !dependencies.isSaveBlocked(page)) {
            dependencies.saveCandidates(page, request.username).singleOrNull()?.browserIcon(true)
        } else {
            null
        }
        return browserOk(SavePreviewResponse(icon))
    }

    companion object {
        private const val TAG = "BrowserVaultOperations"

        private val ROLLOVER_WINDOW = 3.seconds
        private val ROLLOVER_MARGIN = 25.milliseconds

        /** The most items of a `suggest`, `suggest_cards`, `suggest_identities` or `suggest_keys` response. */
        const val MAX_SUGGESTIONS = 50

        /** The most URIs listed per item in `suggest` and `search`. */
        const val MAX_ITEM_URIS = 5

        /** The longest URI, in characters, listed in `suggest` and `search`. */
        const val MAX_ITEM_URI_LENGTH = 1024

        /** The most items of a `search` response. */
        const val MAX_SEARCH_RESULTS = 20

        /** The bounds of a `search` query, in code points once trimmed. */
        const val MIN_QUERY_LENGTH = 2
        const val MAX_QUERY_LENGTH = 100

        private const val KIND_LOGIN = "login"
        private const val KIND_PASSKEY = "passkey"

        private const val SCHEME_HTTP = "http"
    }
}

/** Whether a blocked URI of the user stops autofill on the page; see [blocksFill]. */
internal suspend fun BrowserExtensionSessionDependencies.isBlocked(page: BrowserPage): Boolean =
    urlBlocksOf(page).any { it.blocksFill }

/** Whether a blocked URI of the user stops the offer to save a login on the page; see [blocksSave]. */
internal suspend fun BrowserExtensionSessionDependencies.isSaveBlocked(page: BrowserPage): Boolean =
    urlBlocksOf(page).any { it.blocksSave }

/**
 * The enabled blocked URIs of the user that match the page, also by the
 * equivalent domains of any account: a rule belongs to no account.
 */
private suspend fun BrowserExtensionSessionDependencies.urlBlocksOf(page: BrowserPage): List<DGlobalUrlBlock> {
    val defaultMatchDetection = getAutofillDefaultMatchDetection().first()
    // Keep host-wide blocks and also honor an exact origin on a non-default port.
    val host = "${page.scheme}://${page.host}"
    val withPort = "$host:${page.url.port}"
    val targets = if (page.url.port == page.url.protocol.defaultPort) listOf(host) else listOf(host, withPort)
    // Host matching treats a missing target port as unknown. Browsers know even the default port.
    val hostTargets = listOf(withPort)
    val equivalentDomains = equivalentDomainsBuilderFactory.build().getAndCacheAll()
    return getUrlBlocks()
        .first()
        .filter { block ->
            if (!block.enabled) return@filter false
            val mode = block.mode.matchType ?: defaultMatchDetection
            val candidates = if (mode == DSecret.Uri.MatchType.Host) hostTargets else targets
            // A rule that can't be checked, such as an invalid regular expression, blocks nothing.
            candidates.any { target ->
                blockedUrlCheck(block, target, defaultMatchDetection, equivalentDomains)
                    .attempt()
                    .bind()
                    .getOrElse { false }
            }
        }
}

/** The logins that a browser may see: not of a hidden account, not in the trash or the archive. */
internal suspend fun BrowserExtensionSessionDependencies.logins(): List<DSecret> =
    filterHiddenProfiles(getCiphers = getCiphers, getProfiles = getProfiles)
        .first()
        .filter { it.type == DSecret.Type.Login && !it.deleted && !it.archived }

/**
 * The name of each folder of the [items], by its account and ID; none of
 * a hidden account. Reads no folders if none of the items is in one.
 */
internal suspend fun BrowserExtensionSessionDependencies.folderNames(
    items: List<DSecret>,
): Map<Pair<String, String>, String> {
    val keys = items.mapNotNullTo(mutableSetOf()) { item -> item.folderId?.let { item.accountId to it } }
    if (keys.isEmpty()) return emptyMap()
    return filterHiddenProfiles(getFolders = getFolders, getProfiles = getProfiles)
        .first()
        .filter { (it.accountId to it.id) in keys }
        .associate { (it.accountId to it.id) to it.name }
}

/** The display name of each account. */
internal suspend fun BrowserExtensionSessionDependencies.accountNames(): Map<String, String> =
    getProfiles()
        .first()
        .associate { it.accountId to it.displayName }

/**
 * The passkeys of a login for the relying party [rpId] that answer a request
 * without `allowCredentials`, which `suggest` lists.
 */
internal fun DSecret.discoverablePasskeys(rpId: String): List<DSecret.Login.Fido2Credentials> =
    login?.fido2Credentials
        .orEmpty()
        .filter { it.toWebAuthnCredential().canAnswer(rpId, WebAuthnAllowedCredentialDescriptors.NONE) }

/** The time-based one-time password of a login; a counter-based one is not a TOTP. */
private fun DSecret.totpToken(): TotpToken? = login?.totp?.token
    ?.takeUnless { it is TotpToken.HotpAuth }

/** Whether a trimmed `search` or `list_links` query has an allowed length. */
private fun String.isValidQuery(): Boolean =
    countCodePoints() in BrowserVaultOperations.MIN_QUERY_LENGTH..BrowserVaultOperations.MAX_QUERY_LENGTH

/** The number of Unicode code points: a surrogate pair counts once. */
internal fun String.countCodePoints(): Int = length - (1 until length).count { i ->
    this[i].isLowSurrogate() && this[i - 1].isHighSurrogate()
}
