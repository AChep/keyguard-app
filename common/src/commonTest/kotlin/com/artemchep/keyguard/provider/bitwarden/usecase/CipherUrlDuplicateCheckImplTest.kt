package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.testCipherFilterContext
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.common.usecase.matchesOrFalse
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CipherUrlDuplicateCheckImplTest {
    private val equivalentDomains = EquivalentDomains(
        domains = mapOf("example.com" to listOf("example.com", "example.net")),
    )

    @Test
    fun `prepared pairs resolve a target once and respect direction and match mode`() = runTest {
        val lookups = mutableListOf<String>()
        val tld = object : TldService {
            override val version = "test"
            override fun getDomainName(host: String): IO<String> = {
                lookups += host
                host.substringAfter('.')
            }
        }
        val check = CipherUrlDuplicateCheckImpl(CipherUrlCheckImpl(tld))
        val uris = listOf(
            DSecret.Uri("https://login.example.net"),
            DSecret.Uri("https://other.example.net", DSecret.Uri.MatchType.Host),
            DSecret.Uri("https://login.example.com", DSecret.Uri.MatchType.Host),
        )
        val prepared = check.prepare(uris, DSecret.Uri.MatchType.Domain, equivalentDomains)
        assertTrue(lookups.isEmpty())
        assertTrue(prepared(0, 2))
        assertFalse(prepared(1, 2))
        assertFalse(prepared(2, 0))
        assertEquals(listOf("login.example.com", "login.example.net"), lookups)
    }

    @Test
    fun `prepared pairs distinguish a site from its public suffix`() = runTest {
        val tld = object : TldService {
            override val version = "test"
            override fun getDomainName(host: String): IO<String> = { host.removePrefix("login.") }
        }
        val prepared = CipherUrlDuplicateCheckImpl(CipherUrlCheckImpl(tld)).prepare(
            listOf("github.io", "a.github.io", "login.a.github.io").map { DSecret.Uri("https://$it") },
            DSecret.Uri.MatchType.Domain,
            equivalentDomains,
        )
        assertFalse(prepared(1, 0))
        assertFalse(prepared(2, 0))
        assertTrue(prepared(2, 1))
    }

    @Test
    fun `an app link requires host matching only for pairs that contain the link`() = runTest {
        val tld = object : TldService {
            override val version = "test"
            override fun getDomainName(host: String): IO<String> = { host.substringAfter('.') }
        }
        val check = CipherUrlDuplicateCheckImpl(CipherUrlCheckImpl(tld))
        val uris = listOf(
            DSecret.Uri("https://one.example.com"),
            DSecret.Uri("https://two.example.com"),
            DSecret.Uri("androidapp://one.example.com"),
            DSecret.Uri("iosapp://two.example.com"),
        )
        val prepared = check.prepare(uris, DSecret.Uri.MatchType.Domain, equivalentDomains)
        assertTrue(prepared(0, 1))
        assertTrue(prepared(2, 0))
        assertTrue(prepared(1, 3))
        assertFalse(prepared(2, 1))
        assertFalse(prepared(0, 3))

        val malformed = listOf(uris[2], DSecret.Uri("https://one.example.com/?query=%"))
        val invalid = check.prepare(malformed, DSecret.Uri.MatchType.Domain, equivalentDomains)
        assertFalse(invalid.matchesOrFalse(0, 1))
        assertFalse(invalid.matchesOrFalse(1, 0))
    }

    @Test
    fun `duplicate filter retries failed lookups and propagates cancellation`() = runTest {
        var calls = 0
        val tld = object : TldService {
            override val version = "test"
            override fun getDomainName(host: String): IO<String> = {
                when (++calls) {
                    1 -> error("Temporary lookup failure")
                    2, 4 -> "example.com"
                    3 -> "other.net"
                    else -> throw CancellationException()
                }
            }
        }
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
            cipherUrlDuplicateCheck = CipherUrlDuplicateCheckImpl(CipherUrlCheckImpl(tld)),
        )
        val login = createSecret(
            id = "login",
            uris = listOf(
                DSecret.Uri("https://other.net"),
                DSecret.Uri("https://one.example.com", DSecret.Uri.MatchType.Host),
                DSecret.Uri("https://two.example.com"),
            ),
        )
        val filter = DFilter.ByDuplicateWebsites
        assertEquals(1, filter.count(context, listOf(login)))
        assertEquals(4, calls)
        assertFailsWith<CancellationException> { filter.count(context, listOf(login)) }
    }

    @Test
    fun `never match on either side is not a duplicate`() = runTest {
        val duplicateCheck = CipherUrlDuplicateCheckImpl(RecordingDuplicateCipherUrlCheck(result = true))
        val never = DSecret.Uri("https://example.com", DSecret.Uri.MatchType.Never)
        val exact = DSecret.Uri("https://example.com", DSecret.Uri.MatchType.Exact)

        listOf(never to exact, exact to never).forEach { (a, b) ->
            val result = duplicateCheck(
                a = a,
                b = b,
                defaultMatchDetection = DSecret.Uri.MatchType.Domain,
                equivalentDomains = equivalentDomains,
            ).bind()

            assertNull(result, "$a, $b")
        }
    }

    @Test
    fun `identical regular expressions are duplicates without delegation`() = runTest {
        val fakeCipherUrlCheck = RecordingDuplicateCipherUrlCheck(result = false)
        val duplicateCheck = CipherUrlDuplicateCheckImpl(fakeCipherUrlCheck)
        val regexUri = DSecret.Uri("https://example\\.com/.*", DSecret.Uri.MatchType.RegularExpression)

        val result = duplicateCheck(
            a = regexUri,
            b = regexUri,
            defaultMatchDetection = DSecret.Uri.MatchType.Domain,
            equivalentDomains = equivalentDomains,
        ).bind()

        assertEquals(regexUri, result)
        assertNull(fakeCipherUrlCheck.uri)
    }

    @Test
    fun `different regular expressions are not duplicates without delegation`() = runTest {
        val fakeCipherUrlCheck = RecordingDuplicateCipherUrlCheck(result = true)
        val duplicateCheck = CipherUrlDuplicateCheckImpl(fakeCipherUrlCheck)

        val result = duplicateCheck(
            a = DSecret.Uri("https://example\\.com/.*", DSecret.Uri.MatchType.RegularExpression),
            b = DSecret.Uri("https://example\\.net/.*", DSecret.Uri.MatchType.RegularExpression),
            defaultMatchDetection = DSecret.Uri.MatchType.Domain,
            equivalentDomains = equivalentDomains,
        ).bind()

        assertNull(result)
        assertNull(fakeCipherUrlCheck.uri)
    }

    @Test
    fun `delegated match returns first uri as duplicate`() = runTest {
        val fakeCipherUrlCheck = RecordingDuplicateCipherUrlCheck(result = true)
        val duplicateCheck = CipherUrlDuplicateCheckImpl(fakeCipherUrlCheck)
        val a = DSecret.Uri("login.example.net", DSecret.Uri.MatchType.Host)
        val b = DSecret.Uri("login.example.com", DSecret.Uri.MatchType.Host)

        val result = duplicateCheck(
            a = a,
            b = b,
            defaultMatchDetection = DSecret.Uri.MatchType.Domain,
            equivalentDomains = equivalentDomains,
        ).bind()

        assertEquals(a, result)
        assertEquals(a, fakeCipherUrlCheck.uri)
        assertEquals(b.uri, fakeCipherUrlCheck.url)
        assertEquals(DSecret.Uri.MatchType.Domain, fakeCipherUrlCheck.defaultMatchDetection)
        assertEquals(equivalentDomains, fakeCipherUrlCheck.equivalentDomains)
    }

    @Test
    fun `delegated miss is not a duplicate`() = runTest {
        val duplicateCheck = CipherUrlDuplicateCheckImpl(RecordingDuplicateCipherUrlCheck(result = false))

        val result = duplicateCheck(
            a = DSecret.Uri("login.example.net", DSecret.Uri.MatchType.Host),
            b = DSecret.Uri("vault.example.com", DSecret.Uri.MatchType.Host),
            defaultMatchDetection = DSecret.Uri.MatchType.Domain,
            equivalentDomains = equivalentDomains,
        ).bind()

        assertNull(result)
    }
}

private class RecordingDuplicateCipherUrlCheck(
    private val result: Boolean,
) : CipherUrlCheck {
    var uri: DSecret.Uri? = null
    var url: String? = null
    var defaultMatchDetection: DSecret.Uri.MatchType? = null
    var equivalentDomains: EquivalentDomains? = null

    override fun invoke(
        uri: DSecret.Uri,
        url: String,
        defaultMatchDetection: DSecret.Uri.MatchType,
        equivalentDomains: EquivalentDomains,
    ): IO<Boolean> = {
        this.uri = uri
        this.url = url
        this.defaultMatchDetection = defaultMatchDetection
        this.equivalentDomains = equivalentDomains
        result
    }
}
