package com.artemchep.keyguard.android.autofill

import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.android.AutofillActivity
import com.artemchep.keyguard.android.autofill.v2.model.NormalizedStructureV2
import com.artemchep.keyguard.android.autofill.v2.model.ParseResultV2
import com.artemchep.keyguard.autofillTarget
import com.artemchep.keyguard.common.model.AutofillFormKind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.UrlBlockScope
import com.artemchep.keyguard.common.usecase.impl.autofillSuggestionIds
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

class AutofillMatchingIntegrationTest {
    @Test
    fun `web matches outrank the explicit app fallback and order by match type`() = runTest {
        val app = adapt("com.acme.mobile", webDomain = "example.org")
        val domain = secret("domain", listOf(DSecret.Uri("https://example.org")))
        val exact = secret("exact", listOf(DSecret.Uri("https://example.org", DSecret.Uri.MatchType.Exact)))
        val linked = secret("linked", listOf(DSecret.Uri("androidapp://com.acme.mobile")))

        assertEquals(listOf("exact", "domain"), suggestions(app, listOf(domain, linked, exact)))
    }

    @Test
    fun `favorites break ties and equal matches keep their input order`() = runTest {
        val site = adapt("org.mozilla.firefox", webDomain = "example.org")
        val uris = listOf(DSecret.Uri("https://example.org"))
        val ciphers = listOf(
            secret("one", uris),
            secret("two", uris),
            secret("three", uris).copy(favorite = true),
        )

        assertEquals(listOf("three", "one", "two"), suggestions(site, ciphers))
    }

    @Test
    fun `a browser suggests logins for the website only`() = runTest {
        val ciphers = listOf(
            secret("Mozilla", listOf(DSecret.Uri("https://accounts.firefox.com"))),
            secret("Cloudflare", listOf(DSecret.Uri("https://dash.cloudflare.com"))),
        )
        val browser = adapt("org.mozilla.firefox", webDomain = "account.stepfun.com")

        assertTrue(suggestions(browser, ciphers).isEmpty())
        assertEquals(
            listOf("Cloudflare"),
            suggestions(browser.copy(webDomain = "dash.cloudflare.com"), ciphers),
        )
        assertEquals(
            listOf("Mozilla"),
            suggestions(browser.copy(webDomain = "accounts.firefox.com"), ciphers),
        )
    }

    @Test
    fun `a native browser form only suggests explicitly linked logins`() = runTest {
        val id = "org.mozilla.firefox"
        val form = AutofillFormClassifier(NormalizedStructureV2(applicationId = id))
        form.recordEditor(true, id, "password", "android.widget.EditText")
        val native = adapt(id, webDomain = null).copy(formKind = form.kind)
        val uri = DSecret.Uri("androidapp://$id")
        val linked = secret("linked", listOf(uri))
        val fuzzy = secret("Mozilla Firefox", emptyList())
        val never = secret("never", listOf(uri.copy(match = DSecret.Uri.MatchType.Never)))
        val signed = secret("signed", listOf(uri.copy(signatures = listOf(DSecret.Uri.Signature("ab".repeat(32))))))
        val items = listOf(fuzzy, never, signed, linked)
        assertEquals(AutofillFormKind.Native, native.toAutofillTarget().formKind)
        assertEquals(listOf("linked"), suggestions(native, items))
        assertTrue(suggestions(native, listOf(fuzzy)).isEmpty())
        assertTrue(autofillSuggestionIds(native.target().copy(username = "user"), listOf(fuzzy)).isEmpty())
        assertTrue(suggestions(native.copy(webDomain = "example.org"), items).isEmpty())
        assertTrue(suggestions(native.copy(webScheme = "https"), items).isEmpty())
        assertTrue(suggestions(native.copy(formKind = AutofillFormKind.Web), items).isEmpty())
    }

    @Test
    fun `known browsers ignore explicit app URIs even when the website is unknown`() = runTest {
        for (browser in listOf("org.mozilla.firefox", "org.mozilla.focus")) {
            val ciphers = listOf(secret("app", listOf(DSecret.Uri("androidapp://$browser"))))

            assertTrue(suggestions(adapt(browser, webDomain = "example.org"), ciphers).isEmpty())
            assertTrue(suggestions(adapt(browser, webDomain = null), ciphers).isEmpty())
        }
    }

    @Test
    fun `a web domain disables fuzzy app matching but preserves explicit app URIs`() = runTest {
        val app = adapt("com.acme.mobile", webDomain = "example.org")
        val fuzzy = secret("Acme", emptyList())
        val explicit = secret("linked", listOf(DSecret.Uri("androidapp://com.acme.mobile")))

        assertTrue(suggestions(app, listOf(fuzzy)).isEmpty())
        assertEquals(listOf("linked"), suggestions(app, listOf(fuzzy, explicit)))
        val native = adapt("com.acme.mobile", webDomain = null)
        assertEquals(listOf("Acme"), suggestions(native, listOf(fuzzy)))
    }

    @Test
    fun `web evidence without a domain requires an explicit app link`() = runTest {
        val id = "com.acme.mobile"
        val fuzzy = secret("Acme", emptyList())
        val linked = secret("linked", listOf(DSecret.Uri("androidapp://$id")))
        val app = NormalizedStructureV2(applicationId = id)
        for (structure in listOf(
            app.copy(hasWebContent = true),
            app.copy(webView = true),
            app.copy(webScheme = "https"),
        )) {
            val form = ParseResultV2(structure = structure).toAutofillStructure2()
            assertTrue(suggestions(form, listOf(fuzzy)).isEmpty())
            assertEquals(listOf("linked"), suggestions(form, listOf(linked)))
        }
    }

    @Test
    fun `a vault-only package block also stops website suggestions in that app`() = runTest {
        val web = secret("login", listOf(DSecret.Uri("https://example.org")))
        for (id in listOf("org.mozilla.firefox", "com.acme.mobile")) {
            val app = adapt(id, webDomain = "example.org")
            val block = DGlobalUrlBlock(
                name = "App",
                description = "",
                uri = "androidapp://$id",
                mode = MatchDetection.Exact,
                createdDate = Instant.DISTANT_PAST,
                enabled = true,
                exposed = false,
            )

            assertTrue(suggestions(app, listOf(web), listOf(block)).isEmpty())
            val saveOnly = block.copy(scope = UrlBlockScope.SAVE)
            assertEquals(listOf("login"), suggestions(app, listOf(web), listOf(saveOnly)))
            val other = adapt("org.mozilla.focus", webDomain = "example.org")
            assertEquals(listOf("login"), suggestions(other, listOf(web), listOf(block)))
        }
    }

    @Test
    fun `blocking the website does not restore fuzzy app matching`() = runTest {
        val app = adapt("com.acme.mobile", webDomain = "example.org")
        val block = DGlobalUrlBlock(
            name = "Example",
            description = "",
            uri = "https://example.org",
            mode = MatchDetection.Host,
            createdDate = Instant.DISTANT_PAST,
            enabled = true,
            exposed = false,
        )
        val ciphers = listOf(secret("Acme", listOf(DSecret.Uri(block.uri))))

        assertTrue(suggestions(app, ciphers, blocks = listOf(block)).isEmpty())
    }

    @Test
    fun `picker keeps HTTPS matching while service targets retain the reported scheme`() {
        val form = adapt("org.mozilla.firefox", webDomain = "example.org").copy(webScheme = "http")
        val picker = form.target().links.last() as LinkInfoPlatform.Web
        val (app, service) = form.toAutofillTarget().links
        assertEquals("https://example.org", picker.url.toString())
        assertEquals(LinkInfoPlatform.Android("org.mozilla.firefox"), app)
        assertEquals("http://example.org", (service as LinkInfoPlatform.Web).url.toString())
    }

    private fun adapt(
        applicationId: String?,
        webDomain: String?,
    ) = ParseResultV2(
        structure = NormalizedStructureV2(
            applicationId = applicationId,
            webDomain = webDomain,
            webScheme = webDomain?.let { "https" },
            webView = webDomain != null,
        ),
    ).toAutofillStructure2()

    private fun AutofillStructure2.target() = AppMode.Pick(
        args = AutofillActivity.Args(
            autofillStructure2 = this,
            applicationId = applicationId,
            webDomain = webDomain,
            webScheme = webScheme,
        ),
        onAutofill = { _, _ -> },
    ).autofillTarget!!.copy(hints = listOf(AutofillHint.USERNAME, AutofillHint.PASSWORD))

    private fun secret(id: String, uris: List<DSecret.Uri>) = createSecret(
        id = id,
        uris = uris,
        login = DSecret.Login(username = "user", password = "password"),
    )

    private suspend fun suggestions(
        structure: AutofillStructure2,
        ciphers: List<DSecret>,
        blocks: List<DGlobalUrlBlock> = emptyList(),
    ) = autofillSuggestionIds(structure.target(), ciphers, blocks)
}
