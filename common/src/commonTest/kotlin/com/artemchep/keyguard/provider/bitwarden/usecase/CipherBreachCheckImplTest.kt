package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.testCipherFilterContext
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetBreaches
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachGroup
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachResponse
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate

class CipherBreachCheckImplTest {
    private val cipherUrlCheck = CountingCipherUrlCheck(CipherUrlCheckImpl(TestTldService))
    private val breachCheck = CipherBreachCheckImpl(cipherUrlCheck)

    @Test
    fun `a prepared catalogue only resolves unrelated domains once`() = runTest {
        val lookups = mutableListOf<String>()
        val tld = object : TldService by TestTldService {
            override fun getDomainName(host: String): IO<String> {
                lookups += host
                return TestTldService.getDomainName(host)
            }
        }
        val breaches = HibpBreachGroup(
            List(32) { breach("other-$it.org", LocalDate(2025, 1, 1)) },
        )
        val prepared = CipherBreachCheckImpl(CipherUrlCheckImpl(tld)).prepare(breaches).bind()
        val uri = DSecret.Uri("https://safe.org/login")
        val newer = loginCipher(
            uris = listOf(uri),
            passwordRevisionDate = Instant.parse("2025-02-01T00:00:00Z"),
        )
        assertFalse(prepared(newer, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        val exact = loginCipher(uris = listOf(uri))
        assertFalse(prepared(exact, DSecret.Uri.MatchType.Exact, emptyEquivalentDomains).bind())
        assertTrue(lookups.isEmpty())

        repeat(10) {
            val login = loginCipher(
                uris = listOf(
                    uri,
                    DSecret.Uri("other.org", DSecret.Uri.MatchType.Host),
                    DSecret.Uri("androidapp://com.example.app"),
                    DSecret.Uri("https://EXAMPLE.com:8443/"),
                ),
            )
            assertFalse(prepared(login, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        }
        assertEquals(breaches.breaches.size, lookups.size)
    }

    @Test
    fun `indexed breaches do not match a site against its public suffix`() = runTest {
        val breaches = HibpBreachGroup(
            listOf("github.io", "example.com").map { breach(it, LocalDate(2025, 1, 1)) },
        )
        val prepared = CipherBreachCheckImpl(CipherUrlCheckImpl(TestTldService)).prepare(breaches).bind()
        suspend fun matches(host: String) = prepared(
            loginCipher(uris = listOf(DSecret.Uri("https://$host"))),
            DSecret.Uri.MatchType.Domain,
            emptyEquivalentDomains,
        ).bind()

        assertFalse(matches("a.github.io"))
        assertTrue(matches("github.io"))
        assertTrue(matches("login.example.com"))
    }

    @Test
    fun `exact matches keep the latest date when catalogue entries differ by whitespace or slash`() = runTest {
        val breaches = HibpBreachGroup(
            listOf(
                breach("example.org", LocalDate(2023, 2, 1)),
                breach(" example.org/ ", LocalDate(2024, 1, 1)),
                breach("newer.org", LocalDate(2025, 1, 1)),
                breach("old.org", LocalDate(2023, 1, 1)),
            ),
        )
        val prepared = CipherBreachCheckImpl(CipherUrlCheckImpl(TestTldService)).prepare(breaches).bind()
        suspend fun matches(uri: String) = prepared(
            loginCipher(uris = listOf(DSecret.Uri(uri))),
            DSecret.Uri.MatchType.Exact,
            emptyEquivalentDomains,
        ).bind()

        assertTrue(matches("example.org"))
        assertTrue(matches("  example.org/  "))
        assertFalse(matches("example.org//"))
        assertFalse(matches("Example.org"))
        assertFalse(matches("old.org"))
    }

    @Test
    fun `breach candidates respect one-way aliases and account changes`() = runTest {
        val breaches = HibpBreachGroup(
            listOf(
                breach("old.org", LocalDate(2023, 1, 1)),
                breach("accounts.example.com", LocalDate(2025, 1, 1)),
                breach("other.net", LocalDate(2025, 2, 1)),
            ),
        )
        val prepared = CipherBreachCheckImpl(CipherUrlCheckImpl(TestTldService)).prepare(breaches).bind()
        val aliases = EquivalentDomains(
            mapOf(
                "example.com" to listOf("alias.org"),
                "old.org" to listOf("alias.org", "old-alias.org"),
            ),
        )
        suspend fun matches(
            url: String,
            mode: DSecret.Uri.MatchType,
            domains: EquivalentDomains = aliases,
        ) = prepared(loginCipher(uris = listOf(DSecret.Uri(url))), mode, domains).bind()

        assertTrue(matches("https://accounts.alias.org/login", DSecret.Uri.MatchType.Host))
        assertTrue(matches("https://ACCOUNTS.alias.org:8443/", DSecret.Uri.MatchType.Host))
        assertTrue(matches("androidapp://accounts.alias.org", DSecret.Uri.MatchType.Domain))
        assertFalse(matches("androidapp://other.alias.org", DSecret.Uri.MatchType.Domain))
        assertTrue(matches(" accounts.example.com/ ", DSecret.Uri.MatchType.Exact))
        assertFalse(matches("https://other.alias.org", DSecret.Uri.MatchType.Host))
        assertTrue(matches("https://other.alias.org", DSecret.Uri.MatchType.Domain))
        assertFalse(matches("old-alias.org", DSecret.Uri.MatchType.Domain))
        assertFalse(matches("example.com", DSecret.Uri.MatchType.Domain))
        assertFalse(matches("other.alias.org", DSecret.Uri.MatchType.Domain, emptyEquivalentDomains))
        val updated = EquivalentDomains(mapOf("example.com" to listOf("new.org")))
        assertFalse(matches("other.alias.org", DSecret.Uri.MatchType.Domain, updated))
        assertTrue(matches("other.new.org", DSecret.Uri.MatchType.Domain, updated))
    }

    @Test
    fun `prepared and exhaustive breach checks agree for mixed and nonstandard uris`() = runTest {
        val breaches = HibpBreachGroup(
            listOf("example.com", "accounts.example.com", "https://bad.org:bad", "OTHER.org", "iosapp://foo")
                .map { breach(it, LocalDate(2025, 1, 1)) },
        )
        val indexed = CipherBreachCheckImpl(CipherUrlCheckImpl(TestTldService)).prepare(breaches).bind()
        val exhaustive = breachCheck.prepare(breaches).bind()
        val urls = listOf(
            "https://example.com:443", "https://www.example.com.", "other.org", "https://foo.alias.net",
            "androidapp://com.example", "iosapp://foo", "badexample.com", ".*example[.]com.*", "[",
        )
        val aliases = EquivalentDomains(mapOf("example.com" to listOf("example.com", "Alias.Net.")))
        for (mode in DSecret.Uri.MatchType.entries) {
            for (url in urls) {
                val login = loginCipher(
                    uris = listOf(DSecret.Uri("safe.test", DSecret.Uri.MatchType.Host), DSecret.Uri(url)),
                )
                assertEquals(
                    exhaustive(login, mode, aliases).bind(),
                    indexed(login, mode, aliases).bind(),
                    "$mode, $url",
                )
            }
        }
    }

    @Test
    fun `empty uris and non login ciphers short circuit without url lookups`() = runTest {
        val breaches = HibpBreachGroup(
            breaches = listOf(
                breach(domain = "example.com", date = LocalDate(2025, 1, 1)),
            ),
        )

        val emptyUriLogin = loginCipher(uris = emptyList())
        val cardCipher = createSecret(
            id = "card",
            type = DSecret.Type.Card,
            uris = listOf(DSecret.Uri(uri = "https://example.com")),
            login = null,
        )
        val neverOnlyLogin = loginCipher(
            uris = listOf(DSecret.Uri(uri = "https://example.com", match = DSecret.Uri.MatchType.Never)),
        )

        assertFalse(breachCheck(emptyUriLogin, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(breachCheck(cardCipher, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(breachCheck(neverOnlyLogin, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())

        val prepared = breachCheck.prepare(breaches).bind()
        assertFalse(prepared(emptyUriLogin, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(prepared(cardCipher, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(prepared(neverOnlyLogin, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        // A lookup that fails is skipped, so only the record of them tells that there was none.
        assertEquals(emptyList<String>(), cipherUrlCheck.checkedUrls)
    }

    @Test
    fun `password newer than every breach makes no url checks`() = runTest {
        val breaches = HibpBreachGroup(
            breaches = listOf(
                breach(domain = "example.com", date = LocalDate(2025, 1, 1)),
                breach(domain = "other.org", date = LocalDate(2025, 3, 1)),
            ),
        )
        val cipher = loginCipher(
            uris = listOf(DSecret.Uri("https://example.com/login")),
            passwordRevisionDate = Instant.parse("2025-06-01T00:00:00Z"),
        )

        val prepared = breachCheck.prepare(breaches).bind()
        assertFalse(prepared(cipher, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertEquals(emptyList<String>(), cipherUrlCheck.checkedUrls)
    }

    @Test
    fun `scan stops at the first breach older than the password`() = runTest {
        val breaches = HibpBreachGroup(
            breaches = listOf(
                breach(domain = "old.org", date = LocalDate(2024, 1, 1)),
                breach(domain = "new.org", date = LocalDate(2025, 3, 1)),
                breach(domain = "boundary.org", date = LocalDate(2025, 1, 1)),
                breach(domain = "older.org", date = LocalDate(2023, 1, 1)),
            ),
        )
        val cipher = loginCipher(
            uris = listOf(DSecret.Uri("https://safe.net/login")),
            passwordRevisionDate = Instant.parse("2025-01-01T00:00:00Z"),
        )

        val prepared = breachCheck.prepare(breaches).bind()
        assertFalse(prepared(cipher, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertEquals(listOf("new.org", "boundary.org"), cipherUrlCheck.checkedUrls)
    }

    @Test
    fun `domain of several breaches is checked once per uri`() = runTest {
        val breaches = HibpBreachGroup(
            breaches = listOf(
                breach(domain = "example.com", date = LocalDate(2025, 1, 1)),
                breach(domain = "example.com", date = LocalDate(2025, 2, 1)),
                breach(domain = "example.com", date = LocalDate(2024, 6, 1)),
            ),
        )
        val cipher = loginCipher(
            uris = listOf(
                DSecret.Uri("https://safe.net/login"),
                DSecret.Uri("https://safe.org/login"),
            ),
        )

        assertFalse(breachCheck(cipher, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertEquals(listOf("example.com", "example.com"), cipherUrlCheck.checkedUrls)
    }

    @Test
    fun `malformed breach domain does not hide a match of another uri`() = runTest {
        val breaches = HibpBreachGroup(
            breaches = listOf(
                breach(domain = "example.com", date = LocalDate(2025, 1, 1)),
                // Newer, so it is checked first.
                breach(domain = "https://bad.org:bad", date = LocalDate(2025, 2, 1)),
            ),
        )
        val cipher = loginCipher(
            uris = listOf(
                DSecret.Uri("https://other.org", DSecret.Uri.MatchType.Domain),
                DSecret.Uri("example.com", DSecret.Uri.MatchType.Exact),
            ),
        )

        val prepared = breachCheck.prepare(breaches).bind()
        assertTrue(breachCheck(cipher, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertTrue(prepared(cipher, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
    }

    @Test
    fun `malformed cipher uri does not hide a match of another uri`() = runTest {
        val breaches = HibpBreachGroup(
            breaches = listOf(
                breach(domain = "example.com", date = LocalDate(2025, 1, 1)),
            ),
        )
        val matchTypes = listOf(
            DSecret.Uri.MatchType.Domain,
            DSecret.Uri.MatchType.Host,
        )

        val prepared = breachCheck.prepare(breaches).bind()
        for (matchType in matchTypes) {
            val cipher = loginCipher(
                uris = listOf(
                    DSecret.Uri("https://bad.org:bad", matchType),
                    DSecret.Uri("https://example.com/login", matchType),
                ),
            )
            assertTrue(
                breachCheck(cipher, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind(),
                "Check for $matchType",
            )
            assertTrue(
                prepared(cipher, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind(),
                "Prepared check for $matchType",
            )
        }
    }

    @Test
    fun `sensitive dataclasses and breach date boundaries`() = runTest {
        val breaches = HibpBreachGroup(
            breaches = listOf(
                breach(
                    domain = "nonsensitive.test",
                    date = LocalDate(2025, 5, 1),
                    dataClasses = listOf("Email addresses"),
                ),
                breach(domain = "addeddate.test", date = null, addedDate = LocalDate(2025, 1, 1)),
                breach(domain = "nodate.test", date = null, addedDate = null),
                breach(domain = "multi.test", date = LocalDate(2023, 1, 1)),
                breach(domain = "multi.test", date = LocalDate(2025, 1, 1)),
                breach(domain = "boundary.test", date = LocalDate(2024, 6, 15)),
            ),
        )

        val ciphers = listOf(
            loginCipher(id = "nonsensitive", uris = listOf(DSecret.Uri("https://nonsensitive.test"))),
            loginCipher(id = "added", uris = listOf(DSecret.Uri("https://addeddate.test"))),
            loginCipher(id = "nodate", uris = listOf(DSecret.Uri("https://nodate.test"))),
            loginCipher(
                id = "multi",
                uris = listOf(DSecret.Uri("https://multi.test")),
                passwordRevisionDate = Instant.parse("2024-01-01T00:00:00Z"),
            ),
            loginCipher(
                id = "boundary-equal",
                uris = listOf(DSecret.Uri("https://boundary.test")),
                passwordRevisionDate = Instant.parse("2024-06-15T23:59:59Z"),
            ),
            loginCipher(
                id = "boundary-after",
                uris = listOf(DSecret.Uri("https://boundary.test")),
                passwordRevisionDate = Instant.parse("2024-06-16T00:00:00Z"),
            ),
            loginCipher(
                id = "cipher-rev-fallback",
                uris = listOf(DSecret.Uri("https://boundary.test")),
                passwordRevisionDate = null,
                revisionDate = Instant.parse("2024-06-15T12:00:00Z"),
            ),
        )

        val expected = listOf(false, true, false, true, true, false, true)
        val prepared = breachCheck.prepare(breaches).bind()
        val actual = ciphers.map { cipher ->
            prepared(cipher, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind()
        }
        assertEquals(expected, actual)
    }

    @Test
    fun `by website pwned filter skips empty uri and ignored ciphers without loading breaches`() = runTest {
        var getBreachesCalls = 0
        val context = testCipherFilterContext(
            getAutofillDefaultMatchDetection = object : GetAutofillDefaultMatchDetection {
                override fun invoke() = flowOf(DSecret.Uri.MatchType.Domain)
            },
            equivalentDomainsBuilderFactory = EquivalentDomainsBuilderFactory(
                logRepository = LogRepositoryBridge(emptyList()),
                getEquivalentDomains = object : GetEquivalentDomains {
                    override fun invoke() = flowOf(emptyList<DEquivalentDomains>())
                },
            ),
            cipherBreachCheck = breachCheck,
            getBreaches = object : GetBreaches {
                override fun invoke(forceRefresh: Boolean): IO<HibpBreachGroup> = ioEffect {
                    getBreachesCalls += 1
                    HibpBreachGroup(
                        breaches = listOf(
                            breach(domain = "example.com", date = LocalDate(2025, 1, 1)),
                        ),
                    )
                }
            },
        )

        val nonCandidateCiphers = listOf(
            loginCipher(id = "empty-uri", uris = emptyList()),
            createSecret(
                id = "ignored",
                uris = listOf(DSecret.Uri("https://example.com")),
                login = DSecret.Login(),
                ignoredAlerts = mapOf(DWatchtowerAlertType.PWNED_WEBSITE to DEFAULT_REVISION),
            ),
        )
        assertEquals(0, DFilter.ByWebsitePwned.count(context, nonCandidateCiphers))
        assertEquals(0, getBreachesCalls)

        val mixed = nonCandidateCiphers + loginCipher(
            id = "breached",
            uris = listOf(DSecret.Uri("https://sub.example.com/login")),
        )
        assertEquals(1, DFilter.ByWebsitePwned.count(context, mixed))
        assertEquals(1, getBreachesCalls)
    }

    private fun loginCipher(
        id: String = "cipher-1",
        uris: List<DSecret.Uri>,
        passwordRevisionDate: Instant? = DEFAULT_REVISION,
        revisionDate: Instant = DEFAULT_REVISION,
    ): DSecret = createSecret(
        id = id,
        uris = uris,
        login = DSecret.Login(passwordRevisionDate = passwordRevisionDate),
        revisionDate = revisionDate,
    )

    private fun breach(
        domain: String,
        date: LocalDate?,
        addedDate: LocalDate? = null,
        dataClasses: List<String> = listOf("Passwords"),
    ): HibpBreachResponse = HibpBreachResponse(
        name = "Breach-$domain-$date",
        domain = domain,
        breachDate = date,
        addedDate = addedDate,
        dataClasses = dataClasses,
    )

    private companion object {
        val DEFAULT_REVISION = Instant.parse("2024-01-01T00:00:00Z")

        val emptyEquivalentDomains = EquivalentDomains(emptyMap())
    }
}

private class CountingCipherUrlCheck(
    private val delegate: CipherUrlCheck,
) : CipherUrlCheck {
    val checkedUrls = mutableListOf<String>()

    override fun invoke(
        uri: DSecret.Uri,
        url: String,
        matchType: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = ioEffect {
        checkedUrls += url
        delegate(uri, url, matchType, equivalentDomains)
            .bind()
    }
}

private object TestTldService : TldService {
    override val version: String = "test"

    override fun getDomainName(
        host: String,
    ): IO<String> = ioEffect {
        val normalizedHost = host.removeSuffix(".").lowercase()
        when {
            normalizedHost.endsWith(".example.com") || normalizedHost == "example.com" -> "example.com"
            normalizedHost.endsWith(".alias.org") -> "alias.org"
            normalizedHost.endsWith(".new.org") -> "new.org"
            else -> normalizedHost
        }
    }
}
