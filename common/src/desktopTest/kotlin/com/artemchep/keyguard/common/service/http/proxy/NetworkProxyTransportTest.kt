package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.provider.bitwarden.transport.TestIdentity
import com.artemchep.keyguard.provider.bitwarden.transport.TestServer
import com.artemchep.keyguard.provider.bitwarden.transport.trust
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import okhttp3.Credentials
import okhttp3.Request
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shared contract on the desktop JDK, plus HTTPS through an HTTP proxy. */
class NetworkProxyTransportTest : NetworkProxyTransportContract() {
    @Test
    fun httpProxyTunnelsHttpsWithTheCredentialsUpFront() {
        val identity = TestIdentity("localhost")
        val server = TestServer(identity, client = null).closeAfter()
        val proxy = TestHttpProxy(username = "user", password = "secret").closeAfter()
        unlock(http(proxy.port, username = "user", password = "secret"))

        val trustManager = trust(identity.certificate)
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
        val client = client {
            sslSocketFactory(ssl.socketFactory, trustManager)
        }
        assertEquals("ok", client.get(server.url))
        val (requestLine, authorization) = proxy.requests.single()
        assertTrue(requestLine.startsWith("CONNECT localhost:"), requestLine)
        assertEquals(Credentials.basic("user", "secret"), authorization)
    }

    @Test
    fun httpProxyKeepsTheCredentialsFromA407OfAnHttpsServer() {
        val identity = TestIdentity("localhost")
        val ssl = SSLContext.getInstance("TLS").apply {
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(identity.store(""), charArrayOf())
            }
            init(keys.keyManagers, null, null)
        }
        // The Proxy-Authorization header of each request the server got.
        val authorizations = CopyOnWriteArrayList<List<String>>()
        val server = HttpsServer.create(InetSocketAddress("localhost", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(ssl)
            createContext("/") { exchange ->
                authorizations += exchange.requestHeaders["Proxy-Authorization"].orEmpty()
                exchange.responseHeaders.add("Proxy-Authenticate", "Basic realm=\"server\"")
                exchange.sendResponseHeaders(407, -1)
                exchange.close()
            }
            start()
        }
        AutoCloseable { server.stop(0) }.closeAfter()
        val proxy = TestHttpProxy(username = "user", password = "secret").closeAfter()
        unlock(http(proxy.port, username = "user", password = "secret"))

        val trustManager = trust(identity.certificate)
        val clientSsl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
        val client = client {
            sslSocketFactory(clientSsl.socketFactory, trustManager)
        }
        val request = Request.Builder().url("https://localhost:${server.address.port}/").build()
        val code = client.newCall(request).execute().use { it.code }
        assertEquals(407, code)
        assertEquals(listOf(emptyList()), authorizations.toList())
    }
}
