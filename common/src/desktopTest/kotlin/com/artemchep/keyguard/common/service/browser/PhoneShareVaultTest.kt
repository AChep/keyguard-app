package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.feature.sharing.ShareGrant
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareViolation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PhoneShareVaultTest {
    private val fields = listOf("username", "password")
    private val request = ShareMessage.Fill(1, "https://example.com/", fields)
    private val origin = "https://login.example.com"
    private val page = ShareMessage.Fill(1, "$origin/sign-in?work=1#user", fields)
    private val grant = ShareGrant(120_000)

    @Test
    fun onlyCurrentPermittedLoginsCanBeReleased() = browserTest { scope ->
        val f = BrowserFixture(scope)
        val vault = f.shareVault()
        val item = f.login("ok", "https://example.com/sign-in")
        f.login("lookalike", "https://example.com.evil.test")
        f.login("unknown", accountId = "other")
        val match = vault.choices(request, grant).single { it.matches }
        assertEquals("ok", match.ref.id)
        assertEquals("secret-ok", vault.resolve(request, grant, match)?.password)
        for (restricted in listOf(
            item.copy(reprompt = true),
            item.copy(archivedDate = item.revisionDate),
            item.copy(deletedDate = item.revisionDate),
            item.copy(revisionDate = item.revisionDate + 1.seconds),
            item.copy(collectionIds = setOf("missing")),
            item.copy(uris = listOf(DSecret.Uri("https://example.com/login", DSecret.Uri.MatchType.Exact))),
            item.copy(uris = listOf(DSecret.Uri("https://example.com", DSecret.Uri.MatchType.Never))),
        )) {
            f.ciphers.value = listOf(restricted)
            assertNull(vault.resolve(request, grant, match))
        }
        f.ciphers.value = listOf(item)
        f.profiles.value = f.profiles.value.map { it.copy(hidden = true) }
        assertTrue(vault.choices(request, grant).isEmpty())
    }

    @Test
    fun fullPageUsesDesktopUriModesAndOrder() = browserTest { scope ->
        val f = BrowserFixture(scope)
        val vault = f.shareVault()
        val url = page.url
        fun login(
            id: String,
            uri: String,
            mode: DSecret.Uri.MatchType,
        ) = f.login(id).copy(uris = listOf(DSecret.Uri(uri, mode)))

        f.ciphers.value = listOf(
            f.login("domain"),
            login("host", origin, DSecret.Uri.MatchType.Host),
            login("prefix", origin + "/sign", DSecret.Uri.MatchType.StartsWith),
            login(
                "regex",
                "^https://login[.]example[.]com/sign-in[?]work=1#user$",
                DSecret.Uri.MatchType.RegularExpression,
            ),
            login("exact", url, DSecret.Uri.MatchType.Exact),
            login("other", url.replace("work=1", "work=2"), DSecret.Uri.MatchType.Exact),
            login("never", url, DSecret.Uri.MatchType.Never),
        )
        f.autofillHistory += AddCipherOpenedHistoryRequest(ACCOUNT_ID, "prefix", Instant.fromEpochSeconds(1))
        val desktop = checkNotNull(f.vaultAccess.dependencies()).loginMatcher
            .forPage(checkNotNull(BrowserPage.parse(url))).suggest(f.ciphers.value)
        val choices = vault.choices(page, grant)
        val matches = choices.filter { it.matches }
        assertEquals(desktop.items.filter { it.matched }.map { it.cipher.id }, matches.map { it.ref.id })
        assertEquals(setOf("domain", "host", "prefix", "regex", "exact"), matches.map { it.ref.id }.toSet())
        assertEquals("prefix", matches.first().ref.id)
        val exact = matches.single { it.ref.id == "exact" }
        assertEquals("secret-exact", vault.resolve(page, grant, exact)?.password)
        val other = ShareMessage.Fill(2, "$origin/other", fields)
        assertNull(vault.resolve(other, grant, exact))
        assertTrue(choices.any { it.ref.id == "never" && !it.matches })
        grant.begin(1, 0)
        grant.approve(1, exact.ref, setOf(exact.ref), 1)
        assertEquals(exact.ref, vault.choices(page, grant).single().ref)
        assertNull(vault.resolve(page, grant, matches.first()))
    }

    @Test
    fun nameOnlySuggestionIsNeverMarkedAsMatched() = browserTest { scope ->
        val f = BrowserFixture(scope)
        val vault = f.shareVault()
        f.ciphers.value = listOf(f.login("alike", name = "Example").copy(uris = emptyList()))
        val login = vault.choices(request, grant).single()
        assertTrue(login.suggested && !login.matches)
        assertEquals("secret-alike", vault.resolve(request, grant, login)?.password)
    }

    @Test
    fun checksEquivalentDomainsAndBlocksAgainAfterApproval() = browserTest { scope ->
        val f = BrowserFixture(scope)
        val vault = f.shareVault()
        val item = f.login("work", "https://example.net")
        val group = DEquivalentDomains(
            id = "group",
            accountId = item.accountId,
            global = false,
            excluded = false,
            domains = listOf("example.com", "example.net"),
        )
        f.equivalentDomains.value = listOf(group.copy(accountId = "other"))
        assertTrue(vault.choices(page, grant).none { it.matches })
        f.equivalentDomains.value = listOf(group)
        val login = vault.choices(page, grant).single { it.matches }
        assertEquals("secret-work", vault.resolve(page, grant, login)?.password)
        f.equivalentDomains.value = emptyList()
        assertNull(vault.resolve(page, grant, login))
        f.equivalentDomains.value = listOf(group)
        f.urlBlocks.value = listOf(
            DGlobalUrlBlock(
                name = "Sign in",
                description = "",
                uri = page.url,
                mode = MatchDetection.Exact,
                createdDate = Instant.fromEpochSeconds(0),
                enabled = true,
                exposed = false,
            ),
        )
        assertNull(vault.resolve(page, grant, login))
        assertTrue(vault.choices(page, grant).isEmpty())
    }

    @Test
    fun hostBlocksRespectThePortOfPhoneFills() = browserTest { scope ->
        val f = BrowserFixture(scope)
        val vault = f.shareVault()
        f.login("work", origin)
        val login = vault.choices(page, grant).single { it.matches }
        val rule = DGlobalUrlBlock(
            name = "Alternate port",
            description = "",
            uri = "$origin:8443",
            mode = MatchDetection.Host,
            createdDate = Instant.fromEpochSeconds(0),
            enabled = true,
            exposed = false,
        )
        f.urlBlocks.value = listOf(rule)
        assertEquals("secret-work", vault.resolve(page, grant, login)?.password)
        assertTrue(vault.choices(ShareMessage.Fill(1, "$origin:8443/sign-in", fields), grant).isEmpty())
        f.urlBlocks.value = listOf(rule.copy(uri = origin))
        assertNull(vault.resolve(page, grant, login))
    }

    @Test
    fun derivesTheClaimedOriginFromThePage() {
        val url = "https://login.example.com:8443/path?next=https://other.example/#fragment"
        val fill = ShareMessage.Fill(1, url, listOf("password"))
        val review = PhoneReview(fill, false, emptyList()) { _, _ -> }
        assertEquals("https://login.example.com:8443", review.origin)
        assertEquals(url, review.url)
        assertTrue(review.password && !review.username)
        for (port in listOf(443, 99999)) {
            assertFailsWith<ShareViolation> { ShareMessage.Fill(1, "$origin:$port/", fields).page() }
        }
    }
}

internal fun BrowserFixture.shareVault() = with(checkNotNull(vaultAccess.dependencies())) {
    PhoneShareVault(
        getProfiles,
        getCiphers,
        getCollections,
        loginMatcher,
    )
}
