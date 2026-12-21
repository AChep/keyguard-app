package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.isPasswordHidden
import com.artemchep.keyguard.common.service.session.BrowserExtensionSessionDependencies
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityDetails
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityField
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityMode
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentitySuggestion
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserReply
import com.artemchep.keyguard.feature.browserextension.protocol.FillIdentityRequest
import com.artemchep.keyguard.feature.browserextension.protocol.FillIdentityResponse
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestIdentitiesRequest
import com.artemchep.keyguard.feature.browserextension.protocol.SuggestIdentitiesResponse
import com.artemchep.keyguard.feature.browserextension.protocol.browserOk
import kotlinx.coroutines.flow.first
import kotlin.time.Instant

private data class IdentityTarget(
    val origin: String,
    val mode: BrowserIdentityMode?,
    val fields: Set<BrowserIdentityField>,
    val privateWindow: Boolean,
)

private data class IdentityHandle(
    val accountId: String,
    val cipherId: String,
    val revision: Instant,
    val target: IdentityTarget,
) : BrowserHandle

/** One top-level HTTPS origin. The extension binds the exact document and controls. */
internal class BrowserIdentities(
    private val vaultAccess: BrowserVaultAccess,
    private val releases: BrowserReleases,
    private val handles: BrowserHandles,
) {
    suspend fun suggest(request: SuggestIdentitiesRequest): BrowserReply {
        if (request.offset < 0) fail(BrowserError.INVALID_REQUEST)
        val target = identityTarget(request.origin, request.mode, request.fields, request.privateWindow)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val dependencies = vault.dependencies
        dependencies.identityPage(target.origin)
        val limit = BrowserVaultOperations.MAX_SUGGESTIONS
        val matches = dependencies.identities()
            .sortedByDescending { it.favorite }
            .asSequence()
            .mapNotNull { item ->
                val available = requireNotNull(item.identity).available(target.fields)
                if (available.isEmpty()) null else item to available
            }
            .drop(request.offset)
            .take(limit + 1)
            .toList()
        val listed = matches.take(limit)
        val details = request.includeDetails == true && listed.isNotEmpty()
        val accounts = if (details) dependencies.accountNames() else emptyMap()
        val folders = if (details) dependencies.folderNames(listed.map { it.first }) else emptyMap()
        vaultAccess.requireCurrent(vault.key)
        val items = listed.map { (item, available) ->
            BrowserIdentitySuggestion(
                handle = handles.issue(IdentityHandle(item.accountId, item.id, item.revisionDate, target)),
                title = item.name,
                available = available,
                details = if (details) {
                    BrowserIdentityDetails(
                        account = accounts[item.accountId].orEmpty(),
                        folder = item.folderId?.let { folders[item.accountId to it] },
                    )
                } else {
                    null
                },
            )
        }
        return browserOk(SuggestIdentitiesResponse(items, truncated = matches.size > limit))
    }

    suspend fun fill(request: FillIdentityRequest): BrowserReply = releases.recorded(
        CliAgentUsageHistoryRequestType.BROWSER_FILL_IDENTITY,
        request.privateWindow,
    ) { usage ->
        val handle = handles.resolve(request.handle) as? IdentityHandle ?: fail(BrowserError.INVALID_REQUEST)
        val target = identityTarget(request.origin, request.mode, request.fields, request.privateWindow)
        if (handle.target != target) fail(BrowserError.NOT_ALLOWED)
        val vault = vaultAccess.currentVault() ?: fail(BrowserError.VAULT_LOCKED)
        val page = vault.dependencies.identityPage(target.origin, usage)
        val item = vault.dependencies.identity(handle)
        usage.cipherId = item.id
        val identity = requireNotNull(item.identity)
        val available = identity.available(target.fields)
        if (available.isEmpty()) fail(BrowserError.NOT_ALLOWED)
        val to = BrowserReleaseTarget(vault, page, site = page.origin, topSite = null)
        releases.approve(
            to = to,
            item = item,
            username = null,
            coverable = false,
        ) { release -> BrowserOperation.FillIdentity(release, target.mode, available) }
        releases.approvedItem(
            to = to,
            approved = item,
            read = { identity(handle) },
            covers = { it.identity == identity && it.reprompt == item.reprompt },
        )
        val values = available.associateWith { requireNotNull(identity.valueFor(it)) }
        browserOk(FillIdentityResponse(values))
    }
}

private fun identityTarget(
    origin: String,
    mode: BrowserIdentityMode?,
    fields: List<BrowserIdentityField>,
    privateWindow: Boolean?,
): IdentityTarget {
    if (fields.size !in 1..BrowserIdentityField.entries.size) fail(BrowserError.INVALID_REQUEST)
    val checked = fields.toSet()
    if (checked.size != fields.size) fail(BrowserError.INVALID_REQUEST)
    return IdentityTarget(origin, mode, checked, privateWindow == true)
}

private fun DSecret.Identity.available(fields: Set<BrowserIdentityField>) = fields.filter { valueFor(it) != null }

private suspend fun BrowserExtensionSessionDependencies.identityPage(
    origin: String,
    usage: BrowserUsage? = null,
): BrowserPage {
    val page = BrowserPage.parseOrigin(origin) ?: fail(BrowserError.INVALID_REQUEST)
    usage?.origin = page.origin
    if (page.scheme != "https" || isBlocked(page)) fail(BrowserError.NOT_ALLOWED)
    return page
}

private suspend fun BrowserExtensionSessionDependencies.identities(): List<DSecret> {
    val collections = getCollections().first()
    return filterHiddenProfiles(getCiphers = getCiphers, getProfiles = getProfiles).first()
        .filter { item ->
            item.type == DSecret.Type.Identity && item.identity != null &&
                !item.archived && !item.deleted && !item.isPasswordHidden(collections)
        }
}

private suspend fun BrowserExtensionSessionDependencies.identity(handle: IdentityHandle): DSecret =
    identities().firstOrNull {
        it.accountId == handle.accountId && it.id == handle.cipherId && it.revisionDate == handle.revision
    } ?: fail(BrowserError.NOT_ALLOWED)

/** A composite request releases only its combined answer. Never fall back to login data. */
@Suppress("CyclomaticComplexMethod") // Exhaustive mapping of the supported enum entries.
private fun DSecret.Identity.valueFor(field: BrowserIdentityField): String? = when (field) {
    BrowserIdentityField.HONORIFIC_PREFIX -> title

    BrowserIdentityField.GIVEN_NAME -> firstName

    BrowserIdentityField.ADDITIONAL_NAME -> middleName

    BrowserIdentityField.FAMILY_NAME -> lastName

    BrowserIdentityField.NAME -> combine(" ", firstName, middleName, lastName)

    BrowserIdentityField.ORGANIZATION -> company

    BrowserIdentityField.EMAIL -> email

    BrowserIdentityField.TEL -> phone

    BrowserIdentityField.STREET_ADDRESS -> combine("\n", address1, address2, address3)

    BrowserIdentityField.ADDRESS_LINE1 -> address1

    BrowserIdentityField.ADDRESS_LINE2 -> address2

    BrowserIdentityField.ADDRESS_LINE3 -> address3

    BrowserIdentityField.ADDRESS_LEVEL2 -> city

    BrowserIdentityField.ADDRESS_LEVEL1 -> state

    BrowserIdentityField.POSTAL_CODE -> postalCode

    // The vault stores free text. The extension fits it to the target control.
    BrowserIdentityField.COUNTRY, BrowserIdentityField.COUNTRY_NAME -> country
}?.takeIf { it.hasIdentityValue() }

// JavaScript trim() also treats a byte order mark as whitespace.
private fun String.hasIdentityValue(): Boolean = any { !it.isWhitespace() && it != '\uFEFF' }

private fun combine(
    separator: String,
    vararg parts: String?,
): String = parts.filterNotNull().filter { it.hasIdentityValue() }.joinToString(separator)
