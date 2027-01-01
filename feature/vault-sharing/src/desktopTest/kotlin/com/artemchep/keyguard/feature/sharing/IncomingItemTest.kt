package com.artemchep.keyguard.feature.sharing

import kotlinx.serialization.json.Json
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IncomingItemTest {
    private val limits = WebLimits.local

    @Test
    fun singleUseInvitationAndAgreementMatchTheExistingPhone() {
        val now = 1_900_000_000_000L
        val invitation = ShareInvite.web(now, ByteArray(32) { 1 }, ByteArray(32) { 2 })
        val qr = invitation.encode()
        assertEquals(qr, ShareInvite.parse(qr, now, ShareProfile.Web).encode())
        assertFails { ShareInvite.parse(qr, now, ShareProfile.Fill) }
        assertFails { ShareInvite.parse(qr, now + ShareInvite.SETUP_MS, ShareProfile.Web) }
        val reply = ShareProtocol.negotiate(ShareProtocol.webOffer(), ShareProfile.Web)
        assertEquals(limits, ShareProtocol.acceptWebAgreement(reply))
        val reduced = limits.copy(fields = 2, fileBytes = 12)
        assertEquals(reduced, ShareProtocol.acceptWebAgreement(reply.copy(limits = reduced)))
        for (invalid in listOf(
            reply.copy(profile = "B1"),
            reply.copy(version = 2),
            reply.copy(capabilities = listOf("fill")),
            reply.copy(capabilities = listOf("typed_fields", "typed_fields")),
            reply.copy(limits = null),
            reply.copy(limits = limits.copy(fileBytes = limits.fileBytes + 1)),
        )) {
            assertFails { ShareProtocol.acceptWebAgreement(invalid) }
        }
    }

    @Test
    fun fieldKindsRequireAgreementAndNeverApplyToBrowserFill() {
        val offer = ShareProtocol.webOffer()
        val native = ShareProtocol.negotiate(offer, ShareProfile.Web)
        assertTrue(native.typedFields)
        assertEquals(listOf("typed_fields"), native.capabilities)
        val browser = ShareProtocol.negotiate(offer.copy(capabilities = emptyList()), ShareProfile.Web)
        val oldPhone = ShareProtocol.negotiate(offer, ShareProfile.Web, supported = emptySet())
        assertEquals(browser, oldPhone)
        assertEquals(limits, ShareProtocol.acceptWebAgreement(oldPhone))
        assertTrue(!oldPhone.typedFields)
        val fill = offer.copy(profile = ShareProfile.Fill.prefix, limits = null)
        assertTrue(ShareProtocol.negotiate(fill, ShareProfile.Fill).capabilities.isEmpty())

        val raw = """{"fields":[{"label":"Nom","value":"a","kind":"login.username"}],"files":[]}"""
        assertFails { begin(raw) }
        begin(raw, typedFields = true).use { transfer ->
            val manifest = transfer.finish().manifest
            assertEquals("login.username", manifest.fields.single().kind)
            assertEquals(raw, manifest.encode().decodeToString())
        }
        val badStrings = listOf("", "name\n", "a".repeat(65)).map { Json.encodeToString(it) }
        for (tag in listOf("null", "42", "{}") + badStrings) {
            assertFails { begin(raw.replace("\"login.username\"", tag), typedFields = true) }
        }
    }

    @Test
    fun preservesDuplicateLabelsAndLiteralTextAndDiscardsOnlyObjectMetadata() {
        val meta = """"meta":{"unused":true}"""
        val raw = """{"fields":[{"label":"A","value":"<b>",$meta},{"label":"A","value":"🔑\n"}],"files":[],$meta}"""
        begin(raw).use { transfer ->
            assertEquals(100, transfer.progress)
            val item = transfer.finish()
            assertEquals(listOf("A", "A"), item.manifest.fields.map { it.label })
            assertEquals(listOf("<b>", "🔑\n"), item.manifest.fields.map { it.value })
            assertTrue(item.files.isEmpty())
            assertFails { transfer.finish() }
            assertFails { transfer.accept(packet(1, byteArrayOf(1))) }
        }
    }

    @Test
    fun verifiesEmptyFilesAndAcknowledgesEveryFourChunksAndEachPartBoundary() {
        val empty = byteArrayOf()
        val chunk = 15 * 1024
        val bytes = ByteArray(chunk * 4 + 3) { it.toByte() }
        val raw = manifest(empty, bytes, empty)
        val transfer = begin(raw)
        val size = raw.encodeToByteArray().size
        assertFails { transfer.finish() }
        repeat(4) { i ->
            val packet = packet(2, bytes.copyOfRange(i * chunk, (i + 1) * chunk), i * chunk)
            val ack = transfer.accept(packet)
            if (i == 3) assertEquals(ShareMessage.Ack(size + 4 * chunk), ack) else assertNull(ack)
        }
        assertEquals(
            ShareMessage.Ack(size + bytes.size),
            transfer.accept(packet(2, bytes.copyOfRange(4 * chunk, bytes.size), 4 * chunk)),
        )
        assertEquals(100, transfer.progress)
        val item = transfer.finish()
        transfer.close()
        assertEquals(3, item.files.size)
        assertContentEquals(bytes, item.files[1])
        item.close()
        assertTrue(item.files[1].all { it == 0.toByte() })
    }

    @Test
    fun acceptsExactLimitsIncludingTheLargestThreeByteOffset() {
        val payload = ByteArray(limits.fileBytes) { it.toByte() }
        val parts = List(limits.files - 1) { byteArrayOf() } + listOf(payload)
        val fields = List(limits.fields) { WebManifest.Field("field", it.toString()) }
        val files = parts.map { WebManifest.FileInfo("file", it.size, digest(it).toHexString()) }
        val raw = WebManifest(fields, files).encode().decodeToString().padEnd(limits.manifestBytes).encodeToByteArray()
        IncomingItem(raw.size, limits, ::digest).use { transfer ->
            var sent = 0
            (listOf(raw) + parts).forEachIndexed { ordinal, bytes ->
                for (start in bytes.indices step WebTransfer.CHUNK) {
                    val end = minOf(start + WebTransfer.CHUNK, bytes.size)
                    val ack = transfer.accept(packet(ordinal, bytes.copyOfRange(start, end), start))
                    sent += end - start
                    if (end == bytes.size || end % (WebTransfer.WINDOW * WebTransfer.CHUNK) == 0) {
                        assertEquals(ShareMessage.Ack(sent), ack)
                    } else {
                        assertNull(ack)
                    }
                }
            }
            assertEquals(100, transfer.progress)
            transfer.finish().use { item ->
                assertEquals(limits.fields, item.manifest.fields.size)
                assertEquals(limits.files, item.files.size)
                assertContentEquals(payload, item.files.last())
            }
        }
    }

    @Test
    fun validatesManifestAndNegotiatedBudgetsBeforeAllocatingFiles() {
        val field = """{"label":"key","value":"v"}"""
        val file = """{"name":"test","size":1,"sha256":"${"a".repeat(64)}"}"""
        for (invalid in listOf(
            """{"fields":[],"files":[]}""",
            """{"fields":[$field],"files":[],"extra":true}""",
            """{"fields":[{"label":"x","value":1}],"files":[]}""",
            """{"fields":[{"label":"x","value":"y","meta":false}],"files":[]}""",
            """{"fields":[],"files":[${file.replace(":1", ":\"1\"")}]}""",
            """{"fields":[],"files":[${file.replace(":1", ":-1")}]}""",
            """{"fields":[],"files":[${file.replace("aaaa", "000G")}]}""",
        )) {
            assertFails { begin(invalid) }
        }
        assertFails { IncomingItem(0, limits, ::digest) }
        assertFailsWith<ShareViolation> { IncomingItem(limits.manifestBytes + 1, limits, ::digest) }
        val raw = """{"fields":[$field,$field],"files":[$file,$file]}"""
        for (budget in listOf(limits.copy(fields = 1), limits.copy(files = 1), limits.copy(fileBytes = 1))) {
            assertEquals(ShareError.LIMIT_EXCEEDED, assertFailsWith<ShareViolation> { begin(raw, budget) }.reason)
        }
    }

    @Test
    fun rejectsOutOfOrderCorruptTruncatedAndExcessData() {
        val bytes = byteArrayOf(1, 2)
        val raw = manifest(bytes)
        for (invalid in listOf(
            packet(2, bytes),
            packet(1, bytes, 1),
            packet(1, byteArrayOf(1)),
            packet(1, byteArrayOf(1, 3)),
        )) {
            begin(raw).use { transfer ->
                assertFails { transfer.accept(invalid) }
                assertFails { transfer.finish() }
            }
        }
        assertFails { begin(manifest(byteArrayOf()).replace(digest(byteArrayOf()).toHexString(), "0".repeat(64))) }
        begin(raw).use { transfer ->
            transfer.accept(packet(1, bytes))
            assertFails { transfer.accept(packet(2, bytes)) }
            transfer.close()
            assertFails { transfer.finish() }
        }
    }

    private fun manifest(vararg data: ByteArray) = WebManifest(
        emptyList(),
        data.map { WebManifest.FileInfo("file", it.size, digest(it).toHexString()) },
    ).encode().decodeToString()

    private fun begin(
        text: String,
        budget: WebLimits = limits,
        typedFields: Boolean = false,
    ): IncomingItem {
        val bytes = text.encodeToByteArray()
        val incoming = IncomingItem(bytes.size, budget, ::digest, typedFields)
        assertNull(incoming.progress)
        assertEquals(ShareMessage.Ack(bytes.size), incoming.accept(packet(0, bytes)))
        return incoming
    }

    private fun packet(
        ordinal: Int,
        data: ByteArray,
        offset: Int = 0,
    ) = byteArrayOf(ordinal.toByte(), (offset shr 16).toByte(), (offset shr 8).toByte(), offset.toByte()) + data

    private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
}
