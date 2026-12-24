package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.session.NetworkProxySessionAccess
import com.artemchep.keyguard.common.service.vault.VaultSession
import com.artemchep.keyguard.common.usecase.GetNetworkProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Instant

/** A host name that only the test proxies resolve. */
internal const val PROXY_ONLY_HOST = "proxy-only.invalid"

/**
 * A host name that [java.net.URI] does not parse, so OkHttp skips the proxy
 * selector for it. Only the test resolver of the app resolves it.
 */
internal const val UNPARSED_HOST = "vault_store.localhost"

/** The host name of a test proxy. Only the test resolver of the app resolves it. */
internal const val PROXY_HOST_NAME = "keyguard-proxy.test"

/**
 * The address of the test servers. Android's loopback address is `::1`,
 * the desktop JDK's is `127.0.0.1`; the tests connect to `127.0.0.1`.
 */
internal val TEST_LOOPBACK_ADDRESS: InetAddress = InetAddress.getByName("127.0.0.1")

/** The test proxies resolve [PROXY_ONLY_HOST] and `localhost` to the loopback address. */
internal fun resolveForProxy(host: String): InetAddress? = when (host) {
    PROXY_ONLY_HOST, "localhost" -> TEST_LOOPBACK_ADDRESS
    else -> runCatching { InetAddress.getByName(host) }.getOrNull()
        ?.takeIf { it.isLoopbackAddress }
}

internal fun unlockedSession(id: String = "vault") = MasterSession.Key(
    masterKey = MasterKey(MasterKdfVersion.V0, ByteArray(32)),
    session = object : VaultSession {
        override val id = id
        override val active = MutableStateFlow(true)
        override fun retire() = Unit
        override fun close() = Unit
    },
    origin = MasterSession.Key.Authenticated,
    createdAt = Instant.fromEpochSeconds(0),
)

/** The network proxy setting of a vault that the tests unlock and lock. */
internal class TestNetworkProxySetting : AutoCloseable {
    val sessions = MutableStateFlow<MasterSession?>(null)

    val setting = MutableStateFlow(NetworkProxyConfig())

    /** `false` if the vault returns no setting, as a retired session does. */
    @Volatile
    var hasSetting = true

    // Unconfined, so a change of the setting applies before the next request.
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    val state = NetworkProxyState(
        sessions = sessions,
        sessionAccess = NetworkProxySessionAccess {
            object : GetNetworkProxy {
                override fun invoke() = setting
            }.takeIf { hasSetting }
        },
        scope = scope,
    )

    fun unlock(config: NetworkProxyConfig) {
        setting.value = config
        sessions.value = unlockedSession()
    }

    fun lock() {
        sessions.value = null
    }

    override fun close() = scope.cancel()
}

internal fun socks5(
    port: Int,
    username: String = "",
    password: String = "",
) = NetworkProxyConfig(
    mode = NetworkProxyConfig.Mode.SOCKS5,
    host = "127.0.0.1",
    port = port,
    username = username,
    password = Password(password),
)

internal fun http(
    port: Int,
    username: String = "",
    password: String = "",
) = socks5(port, username, password).copy(mode = NetworkProxyConfig.Mode.HTTP)

/**
 * Accepts connections on the loopback address and handles each on its own
 * thread. Plain sockets, so the fixtures also run on Android.
 */
internal abstract class TestSocketServer : AutoCloseable {
    private val server = ServerSocket(0, 50, TEST_LOOPBACK_ADDRESS)

    /** The number of connections the server accepted. */
    val connections = AtomicInteger()

    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true, name = "test-server-accept") {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull()
                    ?: break
                connections.incrementAndGet()
                thread(isDaemon = true, name = "test-server-client") {
                    client.use { runCatching { handle(it) } }
                }
            }
        }
    }

    protected abstract fun handle(client: Socket)

    override fun close() = server.close()
}

/** An HTTP server that answers `ok` to every request, and keeps the connections open. */
internal class TestHttpTarget : TestSocketServer() {
    val requests = AtomicInteger()

    override fun handle(client: Socket) {
        val input = client.getInputStream()
        val output = client.getOutputStream()
        while (readHead(input) != null) {
            requests.incrementAndGet()
            output.write(
                listOf(
                    "HTTP/1.1 200 OK",
                    "Content-Type: text/plain",
                    "Content-Length: 2",
                    "",
                    "ok",
                ).joinToString("\r\n").toByteArray(),
            )
            output.flush()
        }
    }
}

/** A SOCKS5 proxy (RFC 1928) with an optional username and password (RFC 1929). */
internal class TestSocksProxy(
    private val username: String? = null,
    private val password: String? = null,
) : TestSocketServer() {
    /** The host names of the targets that the clients asked to connect to. */
    val domains = CopyOnWriteArrayList<String>()

    @Suppress("ReturnCount") // Each step of the protocol can end the connection.
    override fun handle(client: Socket) {
        val input = DataInputStream(client.getInputStream())
        val output = client.getOutputStream()
        check(input.readUnsignedByte() == 5)
        val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
        if (username != null) {
            if (2.toByte() !in methods) {
                output.write(byteArrayOf(5, 0xFF.toByte()))
                return
            }
            output.write(byteArrayOf(5, 2))
            check(input.readUnsignedByte() == 1)
            val name = ByteArray(input.readUnsignedByte()).also(input::readFully).decodeToString()
            val secret = ByteArray(input.readUnsignedByte()).also(input::readFully).decodeToString()
            val accepted = name == username && secret == password
            output.write(byteArrayOf(1, if (accepted) 0 else 1))
            if (!accepted) return
        } else {
            output.write(byteArrayOf(5, 0))
        }

        check(input.readUnsignedByte() == 5)
        check(input.readUnsignedByte() == 1) // CONNECT
        input.readUnsignedByte()
        val address = when (input.readUnsignedByte()) {
            1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully))
            3 -> {
                val domain = ByteArray(input.readUnsignedByte()).also(input::readFully).decodeToString()
                domains += domain
                resolveForProxy(domain)
            }
            4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully))
            else -> null
        }
        val port = input.readUnsignedShort()
        if (address == null) {
            // Host unreachable.
            output.write(byteArrayOf(5, 4, 0, 1, 0, 0, 0, 0, 0, 0))
            return
        }
        Socket(address, port).use { target ->
            output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            pipe(client, target)
        }
    }
}

/** An HTTP proxy that tunnels with `CONNECT` and forwards requests in the absolute form. */
internal class TestHttpProxy(
    private val username: String? = null,
    private val password: String? = null,
) : TestSocketServer() {
    /** The request lines the proxy received, with the `Proxy-Authorization` header of each. */
    val requests = CopyOnWriteArrayList<Pair<String, String?>>()

    private val expectedAuthorization = username?.let {
        "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray())
    }

    @Suppress("ReturnCount") // Each step of the protocol can end the connection.
    override fun handle(client: Socket) {
        val input = client.getInputStream()
        val output = client.getOutputStream()
        while (true) {
            val head = readHead(input)
                ?: return
            val requestLine = head.first()
            val headers = head.drop(1)
            val authorization = headers
                .firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
            requests += requestLine to authorization
            if (expectedAuthorization != null && authorization != expectedAuthorization) {
                output.write(
                    listOf(
                        "HTTP/1.1 407 Proxy Authentication Required",
                        """Proxy-Authenticate: Basic realm="test"""",
                        "Content-Length: 0",
                    ).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray(),
                )
                output.flush()
                continue
            }

            val (method, target) = requestLine.split(' ')
            if (method == "CONNECT") {
                val address = resolveForProxy(target.substringBeforeLast(':'))
                    ?: return
                Socket(address, target.substringAfterLast(':').toInt()).use { upstream ->
                    output.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
                    output.flush()
                    pipe(client, upstream)
                }
                return
            }

            // GET http://host:port/path HTTP/1.1
            val authority = target.substringAfter("://").substringBefore('/')
            val path = "/" + target.substringAfter("://").substringAfter('/', "")
            val address = resolveForProxy(authority.substringBeforeLast(':'))
                ?: return
            Socket(address, authority.substringAfterLast(':').toInt()).use { upstream ->
                val forwarded = buildString {
                    append(requestLine.replace(target, path)).append("\r\n")
                    headers
                        .filterNot {
                            it.startsWith("Proxy-", ignoreCase = true) ||
                                it.startsWith("Connection:", ignoreCase = true)
                        }
                        .forEach { append(it).append("\r\n") }
                    append("Connection: close\r\n\r\n")
                }
                upstream.getOutputStream().write(forwarded.toByteArray())
                upstream.getInputStream().copyTo(output)
            }
            return
        }
    }
}

/** Reads the lines of a request head, without the body; `null` at the end of the stream. */
@Suppress("ReturnCount")
private fun readHead(input: InputStream): List<String>? {
    val lines = mutableListOf<String>()
    val line = StringBuilder()
    while (true) {
        val byte = input.read()
        if (byte == -1) return null
        if (byte == '\n'.code) {
            val text = line.toString().trimEnd('\r')
            line.clear()
            if (text.isEmpty()) return lines
            lines += text
        } else {
            line.append(byte.toChar())
        }
    }
}

/** Copies the bytes both ways until either side closes. */
private fun pipe(a: Socket, b: Socket) {
    val upstream = thread(isDaemon = true) {
        runCatching { a.getInputStream().copyTo(b.getOutputStream()) }
        runCatching { b.shutdownOutput() }
    }
    runCatching { b.getInputStream().copyTo(a.getOutputStream()) }
    runCatching { a.shutdownOutput() }
    upstream.join()
}
