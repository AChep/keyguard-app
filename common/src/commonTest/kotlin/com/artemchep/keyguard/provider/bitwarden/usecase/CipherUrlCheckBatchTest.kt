package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.service.tld.TldService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CipherUrlCheckBatchTest {
    private val emptyEquivalentDomains = EquivalentDomains(domains = emptyMap())
    private val defaultEquivalentDomains = EquivalentDomains(
        domains = mapOf("example.com" to listOf("example.com", "example.net")),
    )

    private fun checker(lookup: suspend (String) -> String) = CipherUrlCheckImpl(object : TldService {
        override val version = "test"
        override fun getDomainName(host: String): IO<String> = { lookup(host) }
    })

    @Test
    fun `app and website pairs compare full hosts and respect ports in repeated checks`() = runTest {
        val check = checker { "example.com" }.forRepeatedChecks("login.example.com")
        val domain = DSecret.Uri.MatchType.Domain
        for (scheme in listOf("androidapp", "iosapp")) {
            val app = "$scheme://login.example.com"
            val web = "https://login.example.com"
            assertTrue(check(DSecret.Uri(app), web, domain, emptyEquivalentDomains).bind())
            assertTrue(check(DSecret.Uri(app), "$web/path", domain, emptyEquivalentDomains).bind())
            assertFalse(check(DSecret.Uri("https://example.com"), app, domain, emptyEquivalentDomains).bind())
            val saved = DSecret.Uri("$app:8443", DSecret.Uri.MatchType.Host)
            assertFalse(check(saved, "$web:8080", domain, emptyEquivalentDomains).bind())
        }
    }

    @Test
    fun `repeated checks reuse only the requested hosts within one request`() = runTest {
        val lookups = mutableListOf<String>()
        val check = checker { host ->
            lookups += host
            host
        }
        val host = "example.com"
        val batch = check.forRepeatedChecks(host)
        val login = DSecret.Uri("https://example.net")
        val domain = DSecret.Uri.MatchType.Domain
        val url = "https://example.com"
        assertFalse(batch(login, url, DSecret.Uri.MatchType.Exact, defaultEquivalentDomains).bind())
        assertTrue(lookups.isEmpty())
        assertTrue(batch(login, "$url/one", domain, defaultEquivalentDomains).bind())
        assertFalse(batch(login, "$url/two", domain, emptyEquivalentDomains).bind())
        assertEquals(listOf("example.com"), lookups)

        assertTrue(batch(login, login.uri, domain, emptyEquivalentDomains).bind())
        assertTrue(check.forRepeatedChecks(host)(login, url, domain, defaultEquivalentDomains).bind())
        assertEquals(listOf("example.com", "example.net", "example.com"), lookups)
    }

    @Test
    fun `repeated checks retry a failed domain lookup`() = runTest {
        var attempts = 0
        val check = checker { host ->
            if (++attempts == 1) error("Unavailable")
            host
        }.forRepeatedChecks("example.com")
        val uri = DSecret.Uri("https://example.com")
        val match = check(uri, uri.uri, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains)
        assertFailsWith<IllegalStateException> { match.bind() }
        assertTrue(match.bind())
        assertTrue(match.bind())
        assertEquals(2, attempts)
    }

    @Test
    fun `cancelling a lookup stops its work and lets a waiter retry`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var attempts = 0
        val batch = checker { host ->
            if (++attempts == 1) {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    finished.complete(Unit)
                }
            }
            host
        }.forRepeatedChecks("example.com")
        val uri = DSecret.Uri("https://example.com")
        val match = batch(uri, uri.uri, DSecret.Uri.MatchType.Domain, emptyEquivalentDomains)
        val first = launch { match.bind() }
        entered.await()
        val waiter = async { match.bind() }
        first.cancelAndJoin()
        assertTrue(finished.isCompleted)
        assertTrue(waiter.await())
        assertTrue(match.bind())
        assertEquals(2, attempts)
    }

    @Test
    fun `prefix and regex fallback propagate cancellation and fatal errors`() = runTest {
        for (mode in listOf(DSecret.Uri.MatchType.StartsWith, DSecret.Uri.MatchType.RegularExpression)) {
            for (failure in listOf(CancellationException("cancelled"), AssertionError("fatal"))) {
                val check = checker { throw failure }.forRepeatedChecks("example.com")
                val uri = DSecret.Uri("https://example.com")
                val match = check(uri, uri.uri, mode, emptyEquivalentDomains)
                if (failure is CancellationException) {
                    assertFailsWith<CancellationException> { match.bind() }
                } else {
                    assertFailsWith<AssertionError> { match.bind() }
                }
            }
        }
    }
}
