package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilder
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.service.twofa.TwoFaService
import com.artemchep.keyguard.common.service.twofa.TwoFaServiceInfo
import com.artemchep.keyguard.common.usecase.GetCheckTwoFA
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.common.usecase.GetTwoFa
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchtowerInactiveTfaTest {
    @Test
    fun `service batches retry a failed catalogue load and reuse success only for one scan`() = runTest {
        val domains = object : GetEquivalentDomains {
            override fun invoke() = flowOf(emptyList<DEquivalentDomains>())
        }
        var loads = 0
        val catalog = object : TwoFaService, GetTwoFa {
            override val version = "1"
            override fun get() = invoke()
            override fun invoke() = ioEffect {
                when (++loads) {
                    1 -> error("Test catalogue unavailable")
                    2 -> listOf(service(name = "site", domain = "example.com"))
                    else -> emptyList()
                }
            }
        }
        val tld = RecordingTfaTldService("example.com")
        val processor = WatchtowerInactiveTfa(
            tldService = tld,
            tfaService = catalog,
            getTwoFa = catalog,
            equivalentDomainsBuilderFactory = EquivalentDomainsBuilderFactory(
                LogRepositoryBridge(emptyList()),
                domains,
            ),
            getEquivalentDomains = domains,
            getCheckTwoFA = object : GetCheckTwoFA {
                override fun invoke() = flowOf(true)
            },
        )
        val ciphers = listOf(domainLoginSecret("https://example.com"))
        assertFalse(processor.appliesTo(domainLoginSecret("androidapp://example.com", "example.com")))
        assertTrue(processor.appliesTo(domainLoginSecret("iosapp://example.com", "HTTPS://example.com")))

        val batch = processor.newBatchProcessor()
        assertNull(batch(ciphers).single().value)
        assertEquals("example.com", batch(ciphers).single().value)
        assertEquals("example.com", batch(ciphers).single().value)
        assertEquals(2, loads)
        assertNull(processor.newBatchProcessor()(ciphers).single().value)
        assertEquals(3, loads)
        assertEquals(0, tld.callCount)
    }

    @Test
    fun `direct catalog match skips equivalent-domain lookup`() = runTest {
        val tldService = RecordingTfaTldService("example.com")
        val service = service(
            name = "direct",
            domain = "login.example.com",
        )

        val result = with(tldService) {
            WatchtowerInactiveTfa.match(
                cipher = domainLoginSecret("https://login.example.com/path"),
                tfaLibrary = listOf(service),
                equivalentDomains = EquivalentDomains(emptyMap()),
            ).toList()
        }

        assertEquals(listOf(service), result)
        assertEquals(0, tldService.callCount)
    }

    @Test
    fun `direct non-totp entry blocks equivalent fallback`() = runTest {
        val tldService = RecordingTfaTldService("source.com")
        val direct = service(
            name = "direct",
            domain = "login.source.com",
            tfa = emptySet(),
        )
        val equivalent = service(
            name = "equivalent",
            domain = "login.target.com",
        )

        val result = with(tldService) {
            WatchtowerInactiveTfa.match(
                cipher = domainLoginSecret("https://login.source.com/path"),
                tfaLibrary = listOf(direct, equivalent),
                equivalentDomains = EquivalentDomains(
                    mapOf("source.com" to listOf("source.com", "target.com")),
                ),
            ).toList()
        }

        assertEquals(emptyList(), result)
        assertEquals(0, tldService.callCount)
    }

    @Test
    fun `equivalent domain is checked after direct miss`() = runTest {
        val tldService = RecordingTfaTldService("source.com")
        val equivalent = service(
            name = "equivalent",
            domain = "login.target.com",
        )

        val result = with(tldService) {
            WatchtowerInactiveTfa.match(
                cipher = domainLoginSecret("https://login.source.com/path"),
                tfaLibrary = listOf(equivalent),
                equivalentDomains = EquivalentDomains(
                    mapOf("source.com" to listOf("source.com", "target.com")),
                ),
            ).toList()
        }

        assertEquals(listOf(equivalent), result)
        assertEquals(1, tldService.callCount)
    }

    @Test
    fun `an unsupported one-time password counts as set up`() = runTest {
        val tldService = RecordingTfaTldService("example.com")
        val cipher = domainLoginSecret("https://login.example.com/path")
            .let { secret ->
                secret.copy(
                    login = DSecret.Login(totpUnsupported = "otpauth://totp/Example?secret=JBSWY3DP&digits=10"),
                )
            }
        val equivalentDomainsBuilder = EquivalentDomainsBuilder(
            logRepository = LogRepositoryBridge(emptyList()),
            sharedAllEquivalentDomains = { emptyList() },
        )

        val tfaLibrary = listOf(service(name = "direct", domain = "login.example.com"))

        val (withoutTotp, withUnsupportedTotp) = with(tldService) {
            WatchtowerInactiveTfa.hasAlert(
                cipher = cipher.copy(login = DSecret.Login()),
                tfaLibrary = tfaLibrary,
                equivalentDomainsBuilder = equivalentDomainsBuilder,
            ) to WatchtowerInactiveTfa.hasAlert(
                cipher = cipher,
                tfaLibrary = tfaLibrary,
                equivalentDomainsBuilder = equivalentDomainsBuilder,
            )
        }

        assertEquals("login.example.com", withoutTotp)
        assertNull(withUnsupportedTotp)
    }

    @Test
    fun `domain index only matches exact catalog domains`() {
        val parent = service(name = "parent", domain = "example.com")
        val exact = service(name = "exact", domain = "login.example.com")
        val index = TwoFaServiceDomainIndex(listOf(parent, exact))

        assertEquals(exact, index.findFirstMatchOrNull("login.example.com"))
        assertNull(index.findFirstMatchOrNull("other.example.com"))
    }

    private fun service(
        name: String,
        domain: String,
        tfa: Set<String> = setOf("totp"),
    ) = TwoFaServiceInfo(
        name = name,
        domain = domain,
        domains = setOf(domain),
        tfa = tfa,
    )
}

private class RecordingTfaTldService(
    private val domain: String,
) : TldService {
    override val version: String = "test"

    var callCount: Int = 0

    override fun getDomainName(host: String): IO<String> {
        callCount += 1
        return io(domain)
    }
}
