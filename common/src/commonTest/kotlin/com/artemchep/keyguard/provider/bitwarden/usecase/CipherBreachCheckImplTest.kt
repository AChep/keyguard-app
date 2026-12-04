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
    fun `empty uris and non login ciphers short circuit without url lookups`() = runTest {
        val strictUrlCheck = object : CipherUrlCheck {
            override fun invoke(
                uri: DSecret.Uri,
                url: String,
                matchType: DSecret.Uri.MatchType,
                equivalentDomains: EquivalentDomains,
            ): IO<Boolean> = ioEffect { error("CipherUrlCheck must not be invoked") }
        }
        val check = CipherBreachCheckImpl(strictUrlCheck)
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

        assertFalse(check(emptyUriLogin, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(check(cardCipher, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(check(neverOnlyLogin, breaches, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())

        val prepared = check.prepare(breaches).bind()
        assertFalse(prepared(emptyUriLogin, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(prepared(cardCipher, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
        assertFalse(prepared(neverOnlyLogin, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains).bind())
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
            else -> normalizedHost
        }
    }
}
