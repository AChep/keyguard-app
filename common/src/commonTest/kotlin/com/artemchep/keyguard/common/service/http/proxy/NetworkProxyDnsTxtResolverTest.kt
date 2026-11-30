package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.service.vault.testDomainSessionAccess
import com.artemchep.keyguard.common.service.vault.testVaultSession
import com.artemchep.keyguard.common.usecase.GetNetworkProxy
import com.artemchep.keyguard.util.dns.DnsTxtResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkProxyDnsTxtResolverTest {
    private val sessions = MutableStateFlow<MasterSession?>(null)

    private val setting = MutableStateFlow(NetworkProxyConfig())

    private val delegate = object : DnsTxtResolver {
        override suspend fun lookupTxt(name: String) = listOf("https://vault.example.com")
    }

    @Test
    fun `looks up while locked or without a manual proxy`() = runTest {
        val resolver = resolver(backgroundScope + UnconfinedTestDispatcher(testScheduler))
        setting.value = socks5
        assertEquals(listOf("https://vault.example.com"), resolver.lookupTxt("_bitwarden.example.com"))

        setting.value = NetworkProxyConfig(mode = NetworkProxyConfig.Mode.NONE)
        sessions.value = unlocked()
        assertEquals(listOf("https://vault.example.com"), resolver.lookupTxt("_bitwarden.example.com"))
    }

    @Test
    fun `refuses to look up with a manual proxy`() = runTest {
        val resolver = resolver(backgroundScope + UnconfinedTestDispatcher(testScheduler))
        setting.value = socks5
        sessions.value = unlocked()
        assertFailsWith<NetworkProxyDnsLookupException> {
            resolver.lookupTxt("_bitwarden.example.com")
        }
    }

    private fun resolver(scope: CoroutineScope) = NetworkProxyDnsTxtResolver(
        delegate = delegate,
        state = NetworkProxyState(
            sessions = sessions,
            sessionAccess = testDomainSessionAccess(),
            scope = scope,
        ),
    )

    /** A vault that has the [setting]; the production session access reads it. */
    private fun unlocked() = MasterSession.Key(
        masterKey = MasterKey(MasterKdfVersion.V0, ByteArray(32)),
        session = testVaultSession {
            scoped<GetNetworkProxy> {
                object : GetNetworkProxy {
                    override fun invoke() = setting
                }
            }
        },
        origin = MasterSession.Key.Authenticated,
        createdAt = Instant.fromEpochSeconds(0),
    )

    private val socks5 = NetworkProxyConfig(
        mode = NetworkProxyConfig.Mode.SOCKS5,
        host = "proxy.example.com",
        port = 1080,
    )
}
