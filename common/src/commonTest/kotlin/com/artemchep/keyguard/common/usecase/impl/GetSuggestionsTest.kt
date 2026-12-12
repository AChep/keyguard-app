package com.artemchep.keyguard.common.usecase.impl

import arrow.optics.Getter
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.UrlBlockScope
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.common.usecase.GetUrlBlocks
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherUrlCheckImpl
import com.artemchep.keyguard.test.createSecret
import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class GetSuggestionsTest {
    private val first = "https://example.org"
    private val second = "https://another.net"
    private val a = login("a", first)
    private val b = login("b", second)

    @Test
    fun `unusable targets skip the vault scan`() = runTest {
        val browserOnly = target(emptyList()).copy(links = listOf(LinkInfoPlatform.Android("org.mozilla.firefox")))
        val noHints = target(listOf(first)).copy(hints = emptyList())
        for (request in listOf(browserOnly, noHints)) {
            val items = object : AbstractList<DSecret>() {
                override val size = 1
                override fun get(index: Int): DSecret = error("Unexpected vault scan")
            }
            assertEquals(emptyList(), autofillSuggestionIds(request, items))
        }
    }

    @Test
    fun `cancelling during matching stops the remaining vault scan`() = runTest {
        var reads = 0
        val count = 10
        val request = launch {
            val job = coroutineContext.job
            val items = object : AbstractList<DSecret>() {
                override val size = count
                override fun get(index: Int): DSecret {
                    // The first pass collects account IDs, the second matches items.
                    if (++reads == count + 1) job.cancel()
                    return a
                }
            }
            autofillSuggestionIds(target(listOf(first)), items)
        }
        request.join()
        assertEquals(count + 1, reads)
    }

    @Test
    fun `a native URI is not evidence for a same-named website in a browser`() = runTest {
        val page = target(listOf("https://com.example.app"))
        val browser = page.copy(links = page.links + LinkInfoPlatform.Android("org.mozilla.firefox"))
        for (mode in listOf(DSecret.Uri.MatchType.Host, DSecret.Uri.MatchType.Domain)) {
            val android = DSecret.Uri(
                uri = "androidapp://com.example.app",
                match = mode,
                signatures = listOf(DSecret.Uri.Signature("ab".repeat(32))),
            )
            val ios = DSecret.Uri("iosapp://com.example.app", mode)
            val item = a.copy(uris = listOf(android, ios))
            assertEquals(emptyList(), autofillSuggestionIds(browser, listOf(item)))
        }
    }

    @Test
    fun `a website block matching the package text leaves other websites available`() = runTest {
        val page = target(listOf(first))
        val embedded = page.copy(links = page.links + LinkInfoPlatform.Android("com.example.app"))
        for (mode in listOf(MatchDetection.Domain, MatchDetection.Host)) {
            val web = block("https://com.example.app", mode)
            val app = block("androidapp://com.example.app", mode)
            assertEquals(listOf("a"), autofillSuggestionIds(embedded, listOf(a), listOf(web)))
            assertEquals(emptyList(), autofillSuggestionIds(embedded, listOf(a), listOf(app)))
        }
    }

    @Test
    fun `an app cannot replace a blocked website even with an explicit URI or username`() = runTest {
        val app = LinkInfoPlatform.Android("com.acme.mobile")
        val page = target(listOf(first))
        val request = page.copy(links = page.links + app)
        val rules = listOf(block(first, MatchDetection.Host))
        val linked = login("linked", app.uri)
        val user = login("user")
        val byUsername = request.copy(username = "user")
        assertEquals(listOf("linked"), autofillSuggestionIds(request, listOf(linked)))
        assertEquals(listOf("user"), autofillSuggestionIds(byUsername, listOf(user)))
        assertEquals(emptyList(), autofillSuggestionIds(request, listOf(linked), rules))
        assertEquals(emptyList(), autofillSuggestionIds(byUsername, listOf(user), rules))

        val cards = request.copy(hints = listOf(AutofillHint.CREDIT_CARD_NUMBER))
        assertEquals(emptyList(), autofillSuggestionIds(cards, listOf(card), rules))
        val mixed = request.copy(links = request.links + target(listOf(second)).links)
        assertEquals(emptyList(), autofillSuggestionIds(mixed, listOf(a, b), rules))
    }

    @Test
    fun `only the first website identifies the request`() = runTest {
        val both = login("both", first, second)
        val ciphers = listOf(b, a, both)
        assertEquals(listOf("a", "both"), autofillSuggestionIds(target(listOf(first, second)), ciphers))
        assertEquals(listOf("b", "both"), autofillSuggestionIds(target(listOf(second, first)), ciphers))
    }

    @Test
    fun `only the strongest matching URI determines website rank`() = runTest {
        val domain = DSecret.Uri(first, DSecret.Uri.MatchType.Domain)
        val exact = DSecret.Uri(first, DSecret.Uri.MatchType.Exact)
        val strongest = a.copy(id = "exact", uris = listOf(exact))
        val duplicate = a.copy(id = "duplicate", uris = listOf(domain, domain))
        for (uris in listOf(listOf(exact, domain), listOf(domain, exact))) {
            val mixed = a.copy(id = "mixed", uris = uris)
            val items = listOf(duplicate, strongest, mixed)
            assertEquals(listOf("exact", "mixed", "duplicate"), autofillSuggestionIds(target(listOf(first)), items))
        }
    }

    @Test
    fun `exact mode checks only the first website path`() = runTest {
        val target = target(listOf("$first/one", "$first/two"))
        val path = DSecret.Uri("$first/two", DSecret.Uri.MatchType.Exact)
        val item = a.copy(uris = listOf(path))
        assertEquals(emptyList(), autofillSuggestionIds(target, listOf(item)))
        val reversed = target.copy(links = target.links.reversed())
        assertEquals(listOf("a"), autofillSuggestionIds(reversed, listOf(item)))
    }

    @Test
    fun `website blocks respect equivalent domains per account`() = runTest {
        val group = DEquivalentDomains(
            id = "group",
            accountId = "work",
            global = false,
            excluded = false,
            domains = listOf("example.org", "example.net"),
        )
        val rule = block("https://example.net", MatchDetection.Domain)
        val items = listOf(a.copy(id = "work", accountId = "work"), a, b)
        val request = target(listOf(first, second))
        assertEquals(listOf("a"), autofillSuggestionIds(request, items, listOf(rule), listOf(group)))
        val reversed = request.copy(links = request.links.reversed())
        assertEquals(listOf("b"), autofillSuggestionIds(reversed, items, listOf(rule), listOf(group)))
        val saveOnly = rule.copy(scope = UrlBlockScope.SAVE)
        val result = autofillSuggestionIds(target(listOf(first)), items, listOf(saveOnly), listOf(group))
        assertEquals(listOf("work", "a"), result)
    }

    @Test
    fun `a requested username is required and can match without a URI`() = runTest {
        val target = target(listOf(first, second)).copy(username = "a")
        val user = a.copy(id = "user", uris = emptyList())
        assertEquals(listOf("a", "user"), autofillSuggestionIds(target, listOf(b, user, a)))
        assertEquals(emptyList(), autofillSuggestionIds(target.copy(links = emptyList()), listOf(user)))
    }

    @Test
    fun `login hints take precedence over card hints and a card still needs an allowed target`() = runTest {
        val target = target(listOf(first)).copy(hints = listOf(AutofillHint.CREDIT_CARD_NUMBER))
        assertEquals(listOf("card"), autofillSuggestionIds(target, listOf(card)))
        val mixed = target.copy(hints = target.hints + AutofillHint.PASSWORD)
        assertEquals(emptyList(), autofillSuggestionIds(mixed, listOf(card)))
        assertEquals(emptyList(), autofillSuggestionIds(target.copy(links = emptyList()), listOf(card)))
    }

    @Test
    fun `card-only browser requests need no website but respect package and website blocks`() = runTest {
        val browser = LinkInfoPlatform.Android("org.mozilla.firefox")
        val request = AutofillTarget(links = listOf(browser), hints = listOf(AutofillHint.CREDIT_CARD_NUMBER))
        val appBlock = block(browser.uri, MatchDetection.Domain)
        val website = request.copy(links = request.links + target(listOf(first)).links)
        val mixed = request.copy(hints = request.hints + AutofillHint.PASSWORD)
        val items = listOf(a, card)
        assertEquals(listOf("card"), autofillSuggestionIds(request, items))
        assertEquals(emptyList(), autofillSuggestionIds(request, items, listOf(appBlock)))
        assertEquals(emptyList(), autofillSuggestionIds(website, items, listOf(block(first, MatchDetection.Host))))
        assertEquals(emptyList(), autofillSuggestionIds(mixed, items))
        // Card hints still affect ranking through hint coverage.
        assertEquals(listOf("a"), autofillSuggestionIds(request, listOf(a)))
    }

    private val card = createSecret(
        id = "card",
        type = DSecret.Type.Card,
        card = DSecret.Card(number = "1234"),
    )

    private fun block(uri: String, mode: MatchDetection) = DGlobalUrlBlock(
        name = "Work",
        uri = uri,
        description = "",
        mode = mode,
        createdDate = Instant.DISTANT_PAST,
        enabled = true,
        exposed = false,
    )

    private fun target(sites: List<String>) = AutofillTarget(
        links = sites.map { Url(it).let { url -> LinkInfoPlatform.Web(url, url) } },
        hints = listOf(AutofillHint.USERNAME),
    )

    private fun login(id: String, vararg sites: String) = createSecret(
        id = id,
        uris = sites.map { DSecret.Uri(it) },
        login = DSecret.Login(username = id),
    )
}

internal suspend fun autofillSuggestionIds(
    target: AutofillTarget,
    ciphers: List<DSecret>,
    blocks: List<DGlobalUrlBlock> = emptyList(),
    groups: List<DEquivalentDomains> = emptyList(),
): List<String> {
    val cipherUrlCheck = CipherUrlCheckImpl(object : TldService {
        override val version = "test"
        override fun getDomainName(host: String): IO<String> = { host }
    })
    val getSuggestions = GetSuggestionsImpl(
        getAutofillDefaultMatchDetection = object : GetAutofillDefaultMatchDetection {
            override fun invoke() = flowOf(DSecret.Uri.MatchType.Domain)
        },
        getUrlBlocks = object : GetUrlBlocks {
            override fun invoke() = flowOf(blocks)
        },
        cipherUrlCheck = cipherUrlCheck,
    )
    val equivalentDomains = EquivalentDomainsBuilderFactory(
        logRepository = LogRepositoryBridge(emptyList()),
        getEquivalentDomains = object : GetEquivalentDomains {
            override fun invoke() = flowOf(groups)
        },
    )
    return getSuggestions(
        ciphers = ciphers,
        getter = Getter { it as DSecret },
        target = target,
        equivalentDomainsBuilderFactory = equivalentDomains,
    ).bind().map { (it as DSecret).id }
}
