package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.provider.keyguard.transport.KtorRelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Optional cross-runtime test. The loopback control socket stands in for the camera and keyboard. */
class PhoneShareInteropTest {
    @Test
    fun phoneToBrowser() = runInterop(timed = false)

    @Test
    fun subsetAndLock() = runInterop(timed = true)

    private fun runInterop(timed: Boolean) {
        val relayPort = System.getenv("KEYGUARD_TEST_RELAY_PORT")
        assumeTrue(relayPort != null)
        val port = checkNotNull(relayPort).toInt()
        browserTest { scope ->
            val fixture = BrowserFixture(scope)
            fixture.login("work", reprompt = timed)
            fixture.login("payroll", "https://payroll.example", reprompt = true)
            fixture.login("other", "https://other.example")
            val foreground = TestShareForeground()
            val manager = VaultShareSessionManager(scope, foreground)
            val endpoint = RelayEndpoint("ws://127.0.0.1:$port")
            val client = HttpClient(OkHttp) { install(WebSockets) }
            val session = withContext(Dispatchers.Main) {
                manager.open { child, promote ->
                    val channel = PhoneShareChannel(KtorRelayDialer(client, endpoint), fixture.crypto)
                    val vault = fixture.shareVault()
                    VaultShareClient.Fill(
                        PhoneShare(child, fixture.shareSession(), channel, vault, promote),
                    )
                }
            }
            val owner = (session.client as VaultShareClient.Fill).share
            try {
                withTimeout(60_000) {
                    exercise(owner, port, timed, fixture) {
                        assertTrue(session.background.value)
                        session.detach()
                        assertEquals(session, manager.resume(session.id))
                        val status = foreground.status.first() as VaultShareStatus.Connected
                        assertTrue(status.review)
                        if (timed) {
                            val prompt = owner.state.value
                            foreground.status.first {
                                it is VaultShareStatus.Connected && it.review && it.seconds in 1 until status.seconds
                            }
                            assertSame(prompt, owner.state.value)
                        }
                    }
                    assertEquals(session.id, foreground.finished.await())
                }
            } finally {
                withContext(Dispatchers.Main) { owner.end() }
                client.close()
            }
        }
    }

    private suspend fun exercise(
        owner: PhoneShare,
        port: Int,
        timed: Boolean,
        fixture: BrowserFixture,
        onReview: suspend () -> Unit,
    ) {
        withTestDriver(port, ShareDriver.PHONE, timed) { socket ->
            val code = socket.getInputStream().bufferedReader().readLine()
            withContext(Dispatchers.Main) { owner.scan(code) }
            val digits = owner.await(PhoneStage.CODE).digits
            socket.getOutputStream().write("$digits\n".encodeToByteArray())
            val confirm = owner.await(PhoneStage.CONFIRM)
            withContext(Dispatchers.Main) { checkNotNull(confirm.confirm).invoke() }
            val review = checkNotNull(owner.await(PhoneStage.REVIEW).review)
            withContext(Dispatchers.Main) { onReview() }
            assertEquals("https://login.example.com", review.origin)
            assertEquals("https://login.example.com/sign-in?account=work#login", review.url)
            suspend fun approve(prompt: PhoneReview) {
                val login = prompt.logins.single { it.matches }
                val scope = if (timed) prompt.logins.filter { it.ref.id != "other" } else emptyList()
                assertEquals(timed, login.reprompt)
                withContext(Dispatchers.Main) { prompt.decide(login, scope) }
            }
            approve(review)
            if (timed) {
                val first = checkNotNull(owner.await(PhoneStage.CHECKING).unlock).accessDialog()
                first(ElevatedAccessResult.Deny)
                val retry = checkNotNull(owner.await(PhoneStage.REVIEW).review)
                assertTrue(retry !== review)
                approve(retry)
                val second = checkNotNull(owner.await(PhoneStage.CHECKING).unlock).accessDialog()
                first(ElevatedAccessResult.Allow)
                second(ElevatedAccessResult.Allow)
                val next = checkNotNull(owner.await(PhoneStage.REVIEW).review)
                assertEquals("https://payroll.example", next.origin)
                // The first verification does not authorize a later protected fill.
                withContext(Dispatchers.Main) { next.decide(next.logins.single { it.matches }, emptyList()) }
                val pending = checkNotNull(owner.await(PhoneStage.CHECKING).unlock).accessDialog()
                fixture.lock()
                pending(ElevatedAccessResult.Allow)
            } else {
                owner.await(PhoneStage.ENDED)
            }
        }
    }

    private suspend fun PhoneShare.await(stage: PhoneStage) = state.first {
        check(it.stage != PhoneStage.FAILED) { "Connection ended waiting for $stage" }
        it.stage == stage
    }
}

internal enum class ShareDriver(
    val directory: String,
    val command: List<String>,
) {
    PHONE("browserShared", listOf("pnpm", "exec", "vitest", "run", "tests/phoneInterop.test.ts")),
    WEB("browserShared", listOf("pnpm", "exec", "vitest", "run", "tests/webInterop.test.ts")),
    WEBSITE("server/web", listOf("node", "test/webInterop.ts")),
}

internal suspend fun withTestDriver(
    port: Int,
    driver: ShareDriver,
    timed: Boolean = false,
    run: suspend (java.net.Socket) -> Unit,
) {
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        server.soTimeout = 30_000
        val process = ProcessBuilder(driver.command)
            .directory(File("..", driver.directory))
            .apply {
                environment()["KEYGUARD_TEST_TIMED"] = timed.toString()
                environment()["KEYGUARD_TEST_DRIVER_PORT"] = server.localPort.toString()
                environment()["KEYGUARD_TEST_RELAY_PORT"] = port.toString()
            }
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.INHERIT)
            .start()
        try {
            server.accept().use { socket ->
                socket.soTimeout = 15_000
                run(socket)
            }
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
        } finally {
            process.destroy()
        }
    }
}
