package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.common.model.NetworkProxyConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Collections
import java.util.WeakHashMap
import javax.net.SocketFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Routes the OkHttp clients through the proxy of [state]. While the vault is
 * locked, or the setting is [NetworkProxyConfig.Mode.SYSTEM], the clients use
 * the [systemProxySelector], as they do without this class.
 *
 * With a manual proxy no connection goes direct: the selector returns only the
 * proxy, and fails instead of guessing while the setting is loading.
 *
 * Creating it installs the SOCKS5 [socksAuthenticator] process-wide.
 */
class KeyguardNetworkProxyJvm(
    private val state: NetworkProxyState,
    scope: CoroutineScope,
    /** The platform's proxy settings; on desktop, these follow `java.net.useSystemProxies`. */
    private val systemProxySelector: ProxySelector? = ProxySelector.getDefault(),
    /** Resolves the host names of direct connections and the host of an HTTP proxy. */
    private val systemDns: Dns = Dns.SYSTEM,
    private val loadTimeout: Duration = LOAD_TIMEOUT,
) {
    companion object {
        private val LOAD_TIMEOUT = 10.seconds

        private const val HEADER_PROXY_AUTHORIZATION = "Proxy-Authorization"

        private const val SOCKS5_PROTOCOL = "SOCKS5"
    }

    /** The sockets of the connections, closed when the proxy changes. */
    private val sockets = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<Socket, Boolean>()),
    )

    val proxySelector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            val config = currentOverride()
                ?: return selectSystem(uri)
            return listOf(config.toProxy())
        }

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) {
            if (currentOverride() == null) {
                systemProxySelector?.connectFailed(uri, sa, ioe)
            }
        }
    }

    /**
     * Sends the credentials of the HTTP proxy, before OkHttp opens a tunnel and
     * on a `407` of the proxy. A `407` from inside a tunnel is the server's.
     */
    val proxyAuthenticator: okhttp3.Authenticator = okhttp3.Authenticator(::authenticateHttpProxy)

    /**
     * Creates the sockets of direct connections and of connections to an HTTP
     * proxy. OkHttp opens the sockets of a SOCKS proxy itself.
     */
    val socketFactory: SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket {
            // A plain socket asks the default proxy selector, so it could
            // go through the system's SOCKS proxy instead of the one set.
            val socket = if (currentOverride() != null) Socket(Proxy.NO_PROXY) else Socket()
            // Recorded before it connects, so a change of the
            // proxy also stops the connections that are opening.
            sockets.add(socket)
            return socket
        }

        override fun createSocket(host: String, port: Int): Socket =
            createSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localHost, localPort))
                connect(InetSocketAddress(host, port))
            }

        override fun createSocket(host: InetAddress, port: Int): Socket =
            createSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localAddress, localPort))
                connect(InetSocketAddress(address, port))
            }
    }

    /**
     * Records the sockets of the connections, including the ones of a SOCKS
     * proxy. A closed connection fails its health check, so the pool drops it.
     * OkHttp gives WebSockets no event listener, so a WebSocket over a SOCKS
     * proxy keeps it until the WebSocket reconnects.
     */
    private val eventListener = object : EventListener() {
        override fun connectionAcquired(call: Call, connection: Connection) {
            sockets.add(connection.socket())
        }
    }

    /**
     * Resolves no target with a manual proxy. OkHttp skips the proxy selector
     * for a host that [URI] does not parse, such as `vault_store.lan`, and
     * connects direct; without an address, that connection fails.
     */
    val dns: Dns = Dns { hostname ->
        val config = currentOverride()
        if (config != null && config.mode.isManual && !hostname.equals(config.host, ignoreCase = true)) {
            throw UnknownHostException("$hostname is resolved by the network proxy, not the app.")
        }
        systemDns.lookup(hostname)
    }

    /**
     * Answers the SOCKS5 username and password request of the JDK. It asks the
     * default [Authenticator], so it is installed process-wide.
     */
    val socksAuthenticator: Authenticator = object : Authenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? {
            val config = requestingProtocol
                .takeIf { it == SOCKS5_PROTOCOL }
                ?.let { runCatching { currentOverride() }.getOrNull() }
                ?.takeIf { config ->
                    config.mode == NetworkProxyConfig.Mode.SOCKS5 &&
                        config.host == requestingHost &&
                        config.port == requestingPort
                }
                ?: return null
            // Without an answer, the JDK sends the name of the OS user.
            return PasswordAuthentication(config.username, config.password.value.toCharArray())
        }
    }

    init {
        Authenticator.setDefault(socksAuthenticator)
        state.changes
            // The first value is the route the existing connections use.
            .drop(1)
            .onEach { closeConnections() }
            .launchIn(scope)
    }

    /** Routes the [builder]'s connections through the proxy. */
    fun install(builder: OkHttpClient.Builder) {
        builder
            .proxySelector(proxySelector)
            .proxyAuthenticator(proxyAuthenticator)
            .socketFactory(socketFactory)
            .eventListener(eventListener)
            .dns(dns)
    }

    /**
     * Moves the connections to the new route: closes their sockets, so
     * WebSockets reconnect, requests in flight fail, and the idle
     * connections are not reused.
     */
    private fun closeConnections() {
        val sockets = synchronized(sockets) { sockets.toList() }
        sockets.forEach { socket ->
            runCatching { socket.close() }
        }
    }

    /**
     * The proxy that overrides the platform's proxy settings, or `null` to
     * use them.
     *
     * @throws IOException if the setting of the unlocked vault does not load
     *   in time; OkHttp fails the call instead of crashing its thread.
     */
    private fun currentOverride(): NetworkProxyConfig? = try {
        runBlocking {
            withTimeout(loadTimeout) {
                state.current()
            }
        }
    } catch (e: TimeoutCancellationException) {
        throw IOException("The network proxy setting did not load.", e)
    }

    private fun selectSystem(uri: URI): List<Proxy> = systemProxySelector
        ?.select(uri)
        ?.takeIf { it.isNotEmpty() }
        ?: listOf(Proxy.NO_PROXY)

    private fun authenticateHttpProxy(route: Route?, response: Response): Request? {
        val config = currentOverride()
            ?.takeIf { it.mode == NetworkProxyConfig.Mode.HTTP && it.hasCredentials }
            ?.takeIf { route?.proxy?.isHttpProxyOf(it) == true }
        val request = response.request
        // The proxy answers a tunnel's CONNECT and a plain HTTP request. Any
        // other 407 comes from a server, which must not get the credentials.
        val fromProxy = request.method == "CONNECT" || !request.isHttps
        // A request with the credentials was rejected with them.
        if (config == null || !fromProxy || request.header(HEADER_PROXY_AUTHORIZATION) != null) return null
        val credentials = Credentials.basic(config.username, config.password.value, Charsets.UTF_8)
        return request.newBuilder()
            .header(HEADER_PROXY_AUTHORIZATION, credentials)
            .build()
    }
}

private fun Proxy.isHttpProxyOf(config: NetworkProxyConfig): Boolean {
    val address = address() as? InetSocketAddress
    return type() == Proxy.Type.HTTP &&
        address?.hostString == config.host &&
        address.port == config.port
}

// The address of the proxy is resolved when a connection opens. OkHttp passes the
// host names of the targets to a SOCKS proxy unresolved, so the proxy resolves them.
private fun NetworkProxyConfig.toProxy(): Proxy {
    val type = when (mode) {
        NetworkProxyConfig.Mode.HTTP -> Proxy.Type.HTTP
        NetworkProxyConfig.Mode.SOCKS5 -> Proxy.Type.SOCKS
        NetworkProxyConfig.Mode.NONE,
        NetworkProxyConfig.Mode.SYSTEM,
        -> return Proxy.NO_PROXY
    }
    return Proxy(type, InetSocketAddress.createUnresolved(host, port))
}
