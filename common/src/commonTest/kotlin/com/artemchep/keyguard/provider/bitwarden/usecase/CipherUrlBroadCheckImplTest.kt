package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilder
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class CipherUrlBroadCheckImplTest {
    @Test
    fun `a vault with a single match mode needs no domain lookups`() = runTest {
        val lookups = mutableListOf<String>()
        val broadCheck = CipherUrlBroadCheckImpl(object : TldService by BroadHostOnlyTldService {
            override fun getDomainName(host: String): IO<String> {
                lookups += host
                return BroadHostOnlyTldService.getDomainName(host)
            }
        })
        for (mode in listOf(DSecret.Uri.MatchType.Domain, DSecret.Uri.MatchType.Host)) {
            val result = broadCheck(
                ciphers = listOf(
                    secret(id = "default", uris = listOf(DSecret.Uri("https://example.com"))),
                    secret(id = "explicit", uris = listOf(DSecret.Uri("example.net", mode))),
                ),
                defaultMatchDetection = mode,
                equivalentDomainsBuilder = equivalentDomainsBuilder(),
            ).bind()

            assertTrue(result.isEmpty())
        }
        assertTrue(lookups.isEmpty())
    }

    @Test
    fun `domain uri is broad when equivalent host detection uri exists`() = runTest {
        val broadCheck = CipherUrlBroadCheckImpl(BroadHostOnlyTldService)

        val result = broadCheck(
            ciphers = listOf(
                secret(
                    id = "host-cipher",
                    uris = listOf(DSecret.Uri("login.example.net", DSecret.Uri.MatchType.Host)),
                ),
                secret(
                    id = "domain-cipher",
                    uris = listOf(DSecret.Uri("example.com", DSecret.Uri.MatchType.Domain)),
                ),
            ),
            defaultMatchDetection = DSecret.Uri.MatchType.Domain,
            equivalentDomainsBuilder = equivalentDomainsBuilder(),
        ).bind()

        assertEquals(listOf("example.com|example.com"), result.map { it.value })
    }

    @Test
    fun `host detection full url contributes base domain to broad detection`() = runTest {
        val broadCheck = CipherUrlBroadCheckImpl(BroadHostOnlyTldService)

        val result = broadCheck(
            ciphers = listOf(
                secret(
                    id = "host-cipher",
                    uris = listOf(DSecret.Uri("https://login.example.net/path", DSecret.Uri.MatchType.Host)),
                ),
                secret(
                    id = "domain-cipher",
                    uris = listOf(DSecret.Uri("https://example.com/login", DSecret.Uri.MatchType.Domain)),
                ),
            ),
            defaultMatchDetection = DSecret.Uri.MatchType.Domain,
            equivalentDomainsBuilder = equivalentDomainsBuilder(),
        ).bind()

        assertEquals(listOf("example.com|https://example.com/login"), result.map { it.value })
    }

    @Test
    fun `app protocol uris are ignored for broad detection`() = runTest {
        val broadCheck = CipherUrlBroadCheckImpl(BroadHostOnlyTldService)

        // The host of the app is the domain of the website, so
        // that only the protocol keeps them apart.
        listOf(
            "androidapp://example.com" to "example.com",
            "iosapp://example.com" to "example.com",
            "example.com" to "androidapp://example.com",
            "example.com" to "iosapp://example.com",
        ).forEach { (hostUri, domainUri) ->
            val result = broadCheck(
                ciphers = listOf(
                    secret(
                        id = "host-cipher",
                        uris = listOf(DSecret.Uri(hostUri, DSecret.Uri.MatchType.Host)),
                    ),
                    secret(
                        id = "domain-cipher",
                        uris = listOf(DSecret.Uri(domainUri, DSecret.Uri.MatchType.Domain)),
                    ),
                ),
                defaultMatchDetection = DSecret.Uri.MatchType.Domain,
                equivalentDomainsBuilder = equivalentDomainsBuilder(),
            ).bind()

            assertTrue(result.isEmpty(), "$hostUri, $domainUri")
        }
    }

    @Test
    fun `tld failures are skipped during broad detection`() = runTest {
        val broadCheck = CipherUrlBroadCheckImpl(ThrowingBroadTldService)

        val result = broadCheck(
            ciphers = listOf(
                secret(
                    id = "host-cipher",
                    uris = listOf(DSecret.Uri("broken.example.net", DSecret.Uri.MatchType.Host)),
                ),
                secret(
                    id = "domain-cipher",
                    uris = listOf(DSecret.Uri("example.com", DSecret.Uri.MatchType.Domain)),
                ),
            ),
            defaultMatchDetection = DSecret.Uri.MatchType.Domain,
            equivalentDomainsBuilder = equivalentDomainsBuilder(),
        ).bind()

        assertTrue(result.isEmpty())
    }

    private fun equivalentDomainsBuilder() = EquivalentDomainsBuilder(
        logRepository = LogRepositoryBridge(emptyList()),
        sharedAllEquivalentDomains = {
            listOf(
                DEquivalentDomains(
                    id = "equivalent-domains-id",
                    accountId = "account-id",
                    global = true,
                    excluded = false,
                    domains = listOf("example.com", "example.net"),
                ),
            )
        },
    )

    private fun secret(
        id: String,
        uris: List<DSecret.Uri>,
    ) = createSecret(
        id = id,
        uris = uris,
        revisionDate = Instant.fromEpochMilliseconds(0),
        createdDate = Instant.fromEpochMilliseconds(0),
    )
}

private object BroadHostOnlyTldService : TldService {
    override val version: String = "test"

    override fun getDomainName(
        host: String,
    ): IO<String> = {
        when {
            host.endsWith(".example.com") || host == "example.com" -> "example.com"
            host.endsWith(".example.net") || host == "example.net" -> "example.net"
            else -> host.lowercase()
        }
    }
}

private object ThrowingBroadTldService : TldService {
    override val version: String = "test"

    override fun getDomainName(
        host: String,
    ): IO<String> = {
        if (host.startsWith("broken.")) {
            error("Broken test host.")
        }

        BroadHostOnlyTldService.getDomainName(host).bind()
    }
}
