package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.dragout.PreparedContent
import com.artemchep.keyguard.common.service.dragout.PreparedContentReader
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.qr.scanBarcodeFromXzingBitmap
import com.artemchep.keyguard.provider.keyguard.transport.KtorRelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.client.j2se.BufferedImageLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import javax.imageio.ImageIO
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebShareInteropTest {
    @Test
    fun editBeforeScanningRetainsOnlyTheCurrentDraft() = beforeScanning(allow = true)

    @Test
    fun dismissingItemUnlockStopsBeforeSelectionOrScanning() = beforeScanning(allow = false)

    private fun beforeScanning(allow: Boolean) = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val item = fixture.loginWithAttachments(reprompt = true)
        val vault = with(checkNotNull(fixture.vaultAccess.dependencies())) {
            WebShareVault(
                getProfiles,
                getCiphers,
                getCollections,
                PrepareAttachmentContent { _, _ -> error("No files") },
            )
        }
        val channel = PhoneShareChannel(RelayDialer { error("No network before scanning") }, fixture.crypto)
        val owner = WebShare(scope, item.id, fixture.shareSession(), channel, vault)
        try {
            withTimeout(10_000) {
                val unlock = owner.await(WebStage.UNLOCK)
                assertNull(unlock.back)
                unlock.submit("test-only")
                assertEquals(unlock, owner.state.value)
                val reply = assertNotNull(unlock.unlock).accessDialog()
                if (!allow) {
                    reply(ElevatedAccessResult.Deny)
                    owner.await(WebStage.CANCELED)
                    reply(ElevatedAccessResult.Allow)
                    assertEquals(WebStage.CANCELED, owner.state.value.stage)
                    return@withTimeout
                }
                reply(ElevatedAccessResult.Allow)
                val first = owner.await(WebStage.SELECT)
                assertEquals(1, first.step)
                assertEquals(2, first.steps)
                assertFalse(first.connected)
                assertNull(first.back)
                first.submit(indices = listOf(0))
                val scan = owner.await(WebStage.SCAN)
                assertEquals(item.name, scan.title)
                assertNotNull(scan.item?.avatar)
                assertNotNull(scan.back).invoke()
                val edit = owner.await(WebStage.SELECT)
                assertEquals(setOf(0), edit.selected)
                assertEquals(0, owner.seconds.value)
                scan.submit("stale")
                first.submit(indices = listOf(0))
                edit.submit(indices = listOf(1))
                val again = owner.await(WebStage.SCAN)
                assertNotNull(again.back).invoke()
                assertEquals(setOf(1), owner.await(WebStage.SELECT).selected)
                fixture.ciphers.value = emptyList()
                owner.await(WebStage.FAILED)
            }
        } finally {
            withContext(Dispatchers.Main) { owner.cancel() }
        }
    }

    @Test
    fun sendSelectedFieldsAndFiles() = send(itemFirst = false)

    @Test
    fun unlockAndChooseBeforeScanning() = send(itemFirst = true)

    private fun send(itemFirst: Boolean) {
        val port = System.getenv("KEYGUARD_TEST_RELAY_PORT")?.toInt()
        assumeTrue(port != null)
        checkNotNull(port)
        browserTest { scope ->
            val fixture = BrowserFixture(scope)
            val item = fixture.loginWithAttachments(reprompt = itemFirst)
            if (!itemFirst) {
                fixture.login("abandoned")
                fixture.login("protected", reprompt = true)
            }
            val foreground = TestShareForeground()
            val manager = VaultShareSessionManager(scope, foreground)
            lateinit var session: VaultShareSession
            val prepare = PrepareAttachmentContent { request, _ ->
                assertEquals(VaultShareStatus.Preparing, foreground.status.first())
                session.detachAndResume(manager)
                assertEquals("file", request.attachment.attachmentId)
                preparedFile()
            }
            val vault = with(checkNotNull(fixture.vaultAccess.dependencies())) {
                WebShareVault(getProfiles, getCiphers, getCollections, prepare)
            }
            val client = HttpClient(OkHttp) { install(WebSockets) }
            val endpoint = RelayEndpoint("ws://127.0.0.1:$port")
            val channel = PhoneShareChannel(KtorRelayDialer(client, endpoint), fixture.crypto)
            session = withContext(Dispatchers.Main) {
                manager.open { child, promote ->
                    VaultShareClient.Web(
                        WebShare(
                            child,
                            item.id.takeIf { itemFirst },
                            fixture.shareSession(),
                            channel,
                            vault,
                            promote,
                        ),
                    )
                }
            }
            val owner = (session.client as VaultShareClient.Web).share
            try {
                withTimeout(60_000) {
                    fixture.exercise(port, owner, foreground, itemFirst) { session.detachAndResume(manager) }
                    assertEquals(session.id, foreground.finished.await())
                }
            } finally {
                withContext(Dispatchers.Main) { owner.cancel() }
                client.close()
            }
        }
    }

    private suspend fun BrowserFixture.exercise(
        port: Int,
        owner: WebShare,
        foreground: TestShareForeground,
        itemFirst: Boolean,
        detach: suspend () -> Unit,
    ) {
        if (itemFirst) {
            val unlock = owner.await(WebStage.UNLOCK)
            assertNotNull(unlock.unlock).accessDialog()(ElevatedAccessResult.Allow)
            select(owner)
            unlock.submit("stale")
        }
        val driver = when (val ui = System.getenv("KEYGUARD_TEST_RECEIVER_UI")) {
            null, "", "0" -> ShareDriver.WEB
            "1", "chromium", "firefox", "webkit" -> ShareDriver.WEBSITE
            else -> error("Unknown receiver browser: $ui")
        }
        withTestDriver(port, driver) { socket ->
            val input = checkNotNull(socket.getInputStream().bufferedReader().readLine())
            val invitation = if (input.startsWith("png:")) {
                val image = ImageIO.read(Base64.decode(input.removePrefix("png:")).inputStream())
                val bitmap = BinaryBitmap(HybridBinarizer(BufferedImageLuminanceSource(image)))
                try {
                    scanBarcodeFromXzingBitmap(bitmap)
                } catch (_: NotFoundException) {
                    // A screenshot contains exactly one axis-aligned symbol. Decode the same pixels
                    // directly when the general camera detector misses a finder pattern.
                    QRCodeReader().decode(bitmap, mapOf(DecodeHintType.PURE_BARCODE to true)).text
                }
            } else {
                input
            }
            owner.await(WebStage.SCAN).submit(invitation)
            val code = owner.await(WebStage.CODE).title
            socket.getOutputStream().write("$code\n".encodeToByteArray())
            val confirm = owner.await(WebStage.CONFIRM)
            assertEquals(code, confirm.title)
            assertFalse(foreground.started)
            confirm.submit()
            owner.checkConnected(if (itemFirst) WebStage.REVIEW else WebStage.PICK, foreground, detach)
            if (!itemFirst) {
                pickAgain(owner)
                owner.await(WebStage.SELECT).submit(indices = listOf(0))
            }
            val review = owner.await(WebStage.REVIEW)
            assertEquals(review.steps, review.step)
            assertEquals(if (itemFirst) 2 else 3, review.steps)
            assertEquals(if (itemFirst) 2 else 1, review.rows.size)
            val seconds = owner.seconds.value
            assertTrue(seconds in 1..180)
            assertNotNull(review.back).invoke()
            val edit = owner.await(WebStage.SELECT)
            assertTrue(edit.connected)
            assertTrue(owner.seconds.value in 1..seconds)
            assertEquals(review.rows.size, edit.selected.size)
            review.submit()
            select(owner)
            val finalReview = owner.await(WebStage.REVIEW)
            assertEquals(2, finalReview.rows.size)
            assertTrue(foreground.status.first() is VaultShareStatus.Connected)
            review.back.invoke()
            finalReview.submit()
            checkReceipt(owner.await(WebStage.RECEIVED))
        }
    }

    private suspend fun WebShare.checkConnected(
        stage: WebStage,
        foreground: TestShareForeground,
        detach: suspend () -> Unit,
    ) {
        val prompt = await(stage)
        assertTrue(foreground.started)
        val connected = foreground.status.first() as VaultShareStatus.Connected
        assertTrue(connected.seconds in 1..180)
        assertFalse(connected.review)
        detach()
        assertEquals(prompt, state.value)
    }

    private suspend fun BrowserFixture.pickAgain(owner: WebShare) {
        suspend fun pick(id: String) {
            val picker = owner.await(WebStage.PICK)
            assertEquals(1, picker.step)
            assertNull(picker.back)
            picker.submit(indices = listOf(picker.rows.indexOfFirst { it.label == "Login $id" }))
        }
        pick("protected")
        val unlock = owner.await(WebStage.UNLOCK)
        val stale = assertNotNull(unlock.unlock).accessDialog()
        assertNotNull(unlock.back).invoke()
        pick("protected")
        val retry = owner.await(WebStage.UNLOCK)
        stale(ElevatedAccessResult.Allow)
        assertNotNull(retry.unlock).accessDialog()(ElevatedAccessResult.Deny)
        pick("abandoned")
        val abandoned = owner.await(WebStage.SELECT)
        assertNotNull(abandoned.back).invoke()
        pick("work")
        val active = owner.await(WebStage.SELECT)
        assertTrue(active.selected.isEmpty())
        assertEquals("Login work", active.title)
        ciphers.value = ciphers.value.filter { it.id == "work" }
        abandoned.submit(indices = listOf(0))
        unlock.submit("stale")
    }

    private suspend fun select(owner: WebShare) {
        val view = owner.await(WebStage.SELECT)
        assertTrue(view.rows.any { it.detail == "••••••" })
        val indices = view.rows.indices.filter { view.rows[it].detail == "alice" || view.rows[it].label == "file.bin" }
        assertEquals(2, indices.size)
        view.submit(indices = indices)
    }

    private fun preparedFile() = PreparedContent(
        name = "file.bin",
        size = 72_023,
        onOpenReader = {
            object : PreparedContentReader {
                override fun readAt(
                    position: Long,
                    data: ByteArray,
                    startIndex: Int,
                    endIndex: Int,
                ): Int {
                    for (i in startIndex until endIndex) data[i] = (position + i - startIndex).toByte()
                    return endIndex - startIndex
                }
                override fun close() = Unit
            }
        },
        isOffered = { true },
        onHandoff = {},
        onClose = {},
    )
}

private fun BrowserFixture.loginWithAttachments(reprompt: Boolean): DSecret {
    val file = DSecret.Attachment.Remote("file", null, "remote", "file.bin", null, 72_023)
    val item = login("work", reprompt = reprompt).copy(
        attachments = listOf(file, file.copy(id = "omit", fileName = "omit.txt")),
        notes = "private notes",
    )
    ciphers.value = listOf(item)
    return item
}

private suspend fun WebShare.await(stage: WebStage) = state.first {
    assertTrue(!it.finished || it.stage == stage, "Ended at ${it.stage}, waiting for $stage")
    it.stage == stage
}

private suspend fun VaultShareSession.detachAndResume(manager: VaultShareSessionManager) {
    withContext(Dispatchers.Main) {
        assertTrue(background.value)
        detach()
        assertEquals(this@detachAndResume, manager.resume(id))
    }
}

private fun checkReceipt(result: WebView) {
    val receipt = assertNotNull(result.receipt)
    assertEquals(1, receipt.fields)
    assertEquals(1, receipt.files)
    // The verified file and the small manifest, never the catalog's size estimate.
    assertTrue(receipt.bytes in 72_024L..73_047L)
    assertTrue(result.rows.isEmpty())
    assertNull(result.item)
}
