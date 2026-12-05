package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.common.model.NetworkProxyConfig
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Authenticator
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Sends requests through the production proxy setup to in-process proxies, on
 * each platform's own socket implementation: the desktop JDK and Android. The
 * target host names resolve only on the proxies, so a request that succeeds
 * went through the proxy and let it resolve the name.
 */
@Suppress("TooManyFunctions") // One test per routing rule, shared by both platforms.
abstract class NetworkProxyTransportContract {
    private val proxySetting = TestNetworkProxySetting()

    /** The host names that the app resolved. */
    private val lookups = CopyOnWriteArrayList<String>()

    private val networkProxy = KeyguardNetworkProxyJvm(
        state = proxySetting.state,
        scope = proxySetting.scope,
        // The tests have no system proxy.
        systemProxySelector = null,
        systemDns = Dns { host ->
            lookups += host
            when (host) {
                UNPARSED_HOST, PROXY_HOST_NAME -> listOf(TEST_LOOPBACK_ADDRESS)
                else -> Dns.SYSTEM.lookup(host)
            }
        },
    )

    internal val target = TestHttpTarget()

    private val closeables = mutableListOf<AutoCloseable>(target, proxySetting)

    @AfterTest
    fun tearDown() {
        Authenticator.setDefault(null)
        closeables.forEach(AutoCloseable::close)
    }

    @Test
    fun socks5ProxyResolvesTheHostNameWithTheCredentials() {
        val proxy = TestSocksProxy(username = "user", password = "secret").closeAfter()
        unlock(socks5(proxy.port, username = "user", password = "secret"))

        assertEquals("ok", client().get("http://$PROXY_ONLY_HOST:${target.port}/"))
        assertEquals(listOf(PROXY_ONLY_HOST), proxy.domains)
        assertEquals(1, target.requests.get())
    }

    @Test
    fun socks5ProxyRejectsWrongCredentials() {
        val proxy = TestSocksProxy(username = "user", password = "secret").closeAfter()
        unlock(socks5(proxy.port, username = "user", password = "wrong"))

        assertFailsWith<IOException> {
            client().get("http://$PROXY_ONLY_HOST:${target.port}/")
        }
        assertEquals(0, target.requests.get())
    }

    @Test
    fun httpProxyGetsTheCredentialsAfterA407() {
        val proxy = TestHttpProxy(username = "user", password = "secret").closeAfter()
        unlock(http(proxy.port, username = "user", password = "secret"))

        assertEquals("ok", client().get("http://$PROXY_ONLY_HOST:${target.port}/"))
        val (requestLine, authorization) = proxy.requests.last()
        assertEquals("GET http://$PROXY_ONLY_HOST:${target.port}/ HTTP/1.1", requestLine)
        assertEquals(Credentials.basic("user", "secret"), authorization)
    }

    @Test
    fun httpProxyByHostNameResolvesOnlyTheProxy() {
        val proxy = TestHttpProxy().closeAfter()
        unlock(http(proxy.port).copy(host = PROXY_HOST_NAME))

        assertEquals("ok", client().get("http://$PROXY_ONLY_HOST:${target.port}/"))
        val (requestLine, _) = proxy.requests.last()
        assertEquals("GET http://$PROXY_ONLY_HOST:${target.port}/ HTTP/1.1", requestLine)
        assertEquals(listOf(PROXY_HOST_NAME), lookups)
    }

    @Test
    fun failsInsteadOfGoingDirectWhenTheProxyIsDown() {
        val closedPort = ServerSocket(0).use { it.localPort }
        unlock(socks5(closedPort))

        assertFailsWith<IOException> {
            client().get("http://127.0.0.1:${target.port}/")
        }
        assertEquals(0, target.requests.get())
    }

    @Test
    fun aChangeOfTheProxyDoesNotReuseTheDirectConnections() {
        val proxy = TestSocksProxy().closeAfter()
        unlock(NetworkProxyConfig(mode = NetworkProxyConfig.Mode.NONE))
        val client = client()
        assertEquals("ok", client.get("http://localhost:${target.port}/"))
        assertEquals(0, proxy.connections.get())

        proxySetting.setting.value = socks5(proxy.port)
        assertEquals("ok", client.get("http://localhost:${target.port}/"))
        assertEquals(1, proxy.connections.get())
        assertEquals(listOf("localhost"), proxy.domains)
    }

    @Test
    fun aHostThatUriDoesNotParseDoesNotGoDirect() {
        val proxy = TestSocksProxy().closeAfter()
        proxySetting.setting.value = socks5(proxy.port)
        // Locked, the host goes direct.
        assertEquals("ok", client().get("http://$UNPARSED_HOST:${target.port}/"))
        assertEquals(1, target.requests.get())

        unlock(socks5(proxy.port))
        assertFailsWith<IOException> {
            client().get("http://$UNPARSED_HOST:${target.port}/")
        }
        assertEquals(1, target.requests.get())
    }

    @Test
    fun goesDirectWhileTheVaultIsLocked() {
        val proxy = TestSocksProxy().closeAfter()
        proxySetting.setting.value = socks5(proxy.port)

        assertEquals("ok", client().get("http://127.0.0.1:${target.port}/"))
        assertEquals(0, proxy.connections.get())
    }

    internal fun <T : AutoCloseable> T.closeAfter(): T = also(closeables::add)

    internal fun unlock(config: NetworkProxyConfig) = proxySetting.unlock(config)

    internal fun client(
        configure: OkHttpClient.Builder.() -> Unit = {},
    ) = OkHttpClient.Builder()
        .apply(networkProxy::install)
        .apply(configure)
        .build()

    internal fun OkHttpClient.get(url: String): String {
        val request = Request.Builder().url(url).build()
        return newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            response.body.string()
        }
    }
}
