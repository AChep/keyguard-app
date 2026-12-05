package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.common.model.NetworkProxyConfig
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

class KeyguardNetworkProxyJvmTest {
    private val systemProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("system.example.com", 3128))

    private val systemProxySelector = object : ProxySelector() {
        override fun select(uri: URI) = listOf(systemProxy)

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
    }

    private val proxySetting = TestNetworkProxySetting()

    private val networkProxy = KeyguardNetworkProxyJvm(
        state = proxySetting.state,
        scope = proxySetting.scope,
        systemProxySelector = systemProxySelector,
        loadTimeout = 200.milliseconds,
    )

    private val uri = URI("https://vault.example.com/")

    @AfterTest
    fun tearDown() {
        Authenticator.setDefault(null)
        proxySetting.close()
    }

    @Test
    fun `uses the system proxy while locked`() {
        proxySetting.setting.value = socks5(PORT)
        assertEquals(listOf(systemProxy), networkProxy.proxySelector.select(uri))
    }

    @Test
    fun `uses the system proxy in the system mode`() {
        unlock(NetworkProxyConfig(mode = NetworkProxyConfig.Mode.SYSTEM))
        assertEquals(listOf(systemProxy), networkProxy.proxySelector.select(uri))
    }

    @Test
    fun `goes direct in the none mode`() {
        unlock(NetworkProxyConfig(mode = NetworkProxyConfig.Mode.NONE))
        assertEquals(listOf(Proxy.NO_PROXY), networkProxy.proxySelector.select(uri))
    }

    @Test
    fun `returns only the manual proxy`() {
        unlock(socks5(PORT))
        val socks = networkProxy.proxySelector.select(uri).single()
        assertEquals(Proxy.Type.SOCKS, socks.type())
        assertEquals(InetSocketAddress.createUnresolved("127.0.0.1", PORT), socks.address())

        proxySetting.setting.value = http(port = 8080)
        val http = networkProxy.proxySelector.select(uri).single()
        assertEquals(Proxy.Type.HTTP, http.type())
        assertEquals(InetSocketAddress.createUnresolved("127.0.0.1", 8080), http.address())
    }

    @Test
    fun `fails with an IO error if the setting does not load`() {
        proxySetting.hasSetting = false
        unlock(socks5(PORT))
        assertFailsWith<IOException> {
            networkProxy.proxySelector.select(uri)
        }
    }

    @Test
    fun `answers the SOCKS5 credentials request of the proxy only`() {
        unlock(socks5(PORT, username = "user", password = "secret"))
        val answer = requestCredentials()
        assertEquals("user", answer?.userName)
        assertContentEquals("secret".toCharArray(), answer?.password)

        assertNull(requestCredentials(host = "other.example.com"))
        assertNull(requestCredentials(port = PORT + 1))
        // A server's request for credentials.
        assertNull(requestCredentials(protocol = "https"))
    }

    @Test
    fun `answers with empty SOCKS5 credentials if none are set`() {
        unlock(socks5(PORT))
        val answer = requestCredentials()
        assertEquals("", answer?.userName)
    }

    @Test
    fun `does not answer a SOCKS5 request with an HTTP proxy set`() {
        unlock(http(PORT, username = "user", password = "secret"))
        assertNull(requestCredentials())
    }

    private fun unlock(config: NetworkProxyConfig) = proxySetting.unlock(config)

    private fun requestCredentials(
        host: String = "127.0.0.1",
        port: Int = PORT,
        protocol: String = "SOCKS5",
    ) = networkProxy.socksAuthenticator.requestPasswordAuthenticationInstance(
        host,
        null,
        port,
        protocol,
        "SOCKS authentication",
        null,
        null,
        Authenticator.RequestorType.SERVER,
    )
}

private const val PORT = 1080
