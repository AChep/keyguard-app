package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.common.exception.GoogleDrivePickerException
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.test.TestCryptoGenerator
import io.ktor.http.Url
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class GoogleDrivePickerImplTest {
    private val drive = InMemoryGoogleDriveClient()
    private val account = OAuthAccount(
        providerAccountId = "p1",
        email = "user@example.com",
        grant = OAuthGrant.GooglePlayServices,
    )
    private val texts = GoogleDrivePickerTexts(title = "Pick", loading = "Loading", done = "Done", failed = "Failed")

    private fun picker(
        config: GoogleDrivePickerConfig? = GoogleDrivePickerConfig(apiKey = "key1", appId = "123"),
    ) = GoogleDrivePickerImpl(
        authService = FakeAuthService(),
        clientFactory = GoogleDriveClientFactory { drive },
        cryptoGenerator = object : TestCryptoGenerator() {
            override fun seed(length: Int): ByteArray = ByteArray(length) { it.toByte() }
        },
        config = config,
    )

    /** Starts a pick; returns it, the page address and its cancel function. */
    private suspend fun CoroutineScope.startPick(
        picker: GoogleDrivePicker,
        onOutcome: () -> Unit = {},
    ): Triple<Deferred<GoogleDriveLocation.File?>, Url, () -> Unit> {
        val launched = CompletableDeferred<Pair<String, () -> Unit>>()
        val pick = async {
            picker.pick(account, texts, onOutcome) { url, cancel -> launched.complete(url to cancel) }
        }
        val (url, cancel) = launched.await()
        return Triple(pick, Url(url), cancel)
    }

    @Test
    fun `a picked file is marked as a database of Keyguard`() = runBlocking<Unit> {
        withTimeout(10.seconds) {
            val file = drive.putFile(name = "old.kdbx", parentId = "folder1")
            val (pick, url) = startPick(picker())
            assertEquals("127.0.0.1", url.host)

            val page = send(url, url.encodedPath)
            assertTrue(page.startsWith("HTTP/1.1 200"))
            assertFalse("token1" in page)
            assertTrue(""""apiKey":"key1"""" in page)
            val token = send(url, "${url.encodedPath}/token")
            assertTrue(token.startsWith("HTTP/1.1 200"))
            assertTrue("Content-Type: application/json\r\n" in token)
            assertTrue("Cache-Control: no-store\r\n" in token)
            assertTrue(""""token":"token1"""" in token)
            val again = send(url, "${url.encodedPath}/token")
            assertTrue(again.startsWith("HTTP/1.1 410"))
            assertFalse("token1" in again)
            val done = send(url, "${url.encodedPath}/done?id=${file.id}&name=old.kdbx")
            assertTrue(done.startsWith("HTTP/1.1 200"))

            val location = pick.await()!!
            assertEquals(file.id, location.fileId)
            assertEquals("old.kdbx", location.fileName)
            assertEquals("old.kdbx", location.pathHint)
            assertNull(location.parentId)
            val marked = drive.files.single { it.id == file.id }
            assertEquals(
                GoogleDriveKeyguardFiles.APP_PROPERTY_KEEPASS,
                marked.appProperties[GoogleDriveKeyguardFiles.APP_PROPERTY],
            )
        }
    }

    @Test
    fun `the outcome is reported before the picked file is marked`() = runBlocking<Unit> {
        withTimeout(10.seconds) {
            val file = drive.putFile(name = "old.kdbx", parentId = "folder1")
            val markedAtOutcome = mutableListOf<Boolean>()
            val (pick, url) = startPick(picker()) {
                val marked = drive.files.single { it.id == file.id }.appProperties
                markedAtOutcome += GoogleDriveKeyguardFiles.APP_PROPERTY in marked
            }

            send(url, "${url.encodedPath}/done?id=${file.id}")
            assertEquals(file.id, pick.await()?.fileId)
            assertEquals(listOf(false), markedAtOutcome)
        }
    }

    @Test
    fun `the page is only served at its secret address`() = runBlocking<Unit> {
        withTimeout(10.seconds) {
            val (pick, url, cancel) = startPick(picker())

            assertTrue(send(url, "/").startsWith("HTTP/1.1 404"))
            assertTrue(send(url, "/other/done?cancel=1").startsWith("HTTP/1.1 404"))
            cancel()
            assertNull(pick.await())
        }
    }

    @Test
    fun `a cancel in the page is no pick`() = runBlocking<Unit> {
        withTimeout(10.seconds) {
            val (pick, url) = startPick(picker())

            send(url, "${url.encodedPath}/done?cancel=1")
            assertNull(pick.await())
        }
    }

    @Test
    fun `a failed picker is an error`() = runBlocking<Unit> {
        withTimeout(10.seconds) {
            // The failed pick must not cancel the test before it is awaited.
            supervisorScope {
                val (pick, url) = startPick(picker())

                send(url, "${url.encodedPath}/done?error=1")
                assertFailsWith<GoogleDrivePickerException> { pick.await() }
            }
        }
    }

    @Test
    fun `a build without a picker key has no picker`() {
        assertEquals(false, picker(config = GoogleDrivePickerConfig.of(apiKey = "", appId = "123")).isAvailable)
        assertEquals(true, picker().isAvailable)
    }

    private suspend fun send(url: Url, target: String): String = withContext(Dispatchers.IO) {
        Socket("127.0.0.1", url.port).use { socket ->
            val request = listOf("GET $target HTTP/1.1", "Host: 127.0.0.1:${url.port}")
                .joinToString("\r\n", postfix = "\r\n\r\n")
            socket.getOutputStream().write(request.toByteArray())
            socket.getInputStream().readBytes().decodeToString()
        }
    }

    private class FakeAuthService : GoogleDriveAuthService {
        override val isAvailable: Boolean = true

        override fun newPrompt(loginHint: String?, selectAccount: Boolean): GoogleAuthorizationPrompt =
            error("Unused")

        override suspend fun signIn(authorization: GoogleAuthorization): OAuthAccount = error("Unused")

        override suspend fun accessToken(account: OAuthAccount, forceRefresh: Boolean): String = "token1"
    }
}
