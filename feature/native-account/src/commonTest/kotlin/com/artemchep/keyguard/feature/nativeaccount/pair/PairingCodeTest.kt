package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.publicBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The code, its refusals, the digits' commitment and the messages of a pairing. */
class PairingCodeTest {
    private val secret = bytes(1, 32)
    private val key = publicBytes(2, 32)

    private fun code(
        purpose: PairingPurpose = PairingPurpose.AddDevice,
        relay: String? = null,
        ice: String? = null,
    ) = NativePairingCode(secret.copyOf(), key, expiresAt = 1_794_816_000L, relay = relay, ice = ice, purpose = purpose)

    /** A code's bytes with the flags, the version and the extensions as given. */
    private fun raw(
        flags: Int = 0x04,
        version: Int = 1,
        extensions: ByteArray = byteArrayOf(0x81.toByte(), 0, 1, 1),
        relay: ByteArray = ByteArray(0),
    ): ByteArray = byteArrayOf(0x4B, version.toByte(), flags.toByte()) + secret + key.toByteArray() +
        byteArrayOf(0x6A, 0xFA.toByte(), 0xB8.toByte(), 0) +
        byteArrayOf((relay.size shr 8).toByte(), relay.size.toByte()) + relay +
        byteArrayOf(0, 0) + extensions

    private fun refusal(bytes: ByteArray): CodeRefusal =
        assertIs<CodeRead.Refused>(NativePairingCode.read(bytes)).reason

    private fun extensions(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

    @Test
    fun `a required profile is checked before connecting and cannot be repeated`() {
        for (purpose in PairingPurpose.entries) {
            for (storage in listOf(true, false)) {
                val future = NativePairingCode(secret, key, 1, null, null, purpose, storage, profile = 126)
                val bytes = future.toByteArray()
                assertEquals(CodeRefusal.NeededExtension, refusal(bytes))
                val read = assertIs<CodeRead.Ok>(NativePairingCode.read(bytes, setOf(126))).code
                assertEquals(126, read.profile)
                assertEquals(storage, read.relayStorage)
                assertEquals(purpose, read.purpose)
                assertEquals(CodeRefusal.Malformed, refusal(bytes + extensions(0x83, 0, 1, 126)))
            }
        }
        val profiles = SessionProfiles(listOf(126, SESSION_SUITE), history = listOf(SESSION_SUITE, 126))
        assertEquals(SESSION_SUITE, profiles.select(null, null))
        assertEquals(126, profiles.select(listOf(SESSION_SUITE, 126), null))
        assertEquals(null, profiles.select(listOf(SESSION_SUITE), 126))
        assertEquals(null, profiles.select(listOf(127), null))
        assertEquals(null, profiles.select(null, 127))
        assertEquals(126, profiles.select(null, 126))
        val retired = SessionProfiles(listOf(126), history = listOf(SESSION_SUITE, 126))
        assertEquals(null, retired.select(null, null))
    }

    @Test
    fun `a retired floor still rejects older profiles and permits a stronger successor`() {
        val current = SessionProfiles(listOf(SESSION_SUITE, 127), history = listOf(SESSION_SUITE, 126, 127))
        assertEquals(127, current.select(listOf(SESSION_SUITE, 127), 126))
        assertFalse(current.accepts(SESSION_SUITE, 126))
        assertFalse(current.accepts(126, null))
        assertTrue(current.accepts(127, 126))
        assertFalse(current.accepts(127, 125))
    }

    @Test
    fun `a code is read back from its bytes and from its text with each purpose and URL`() {
        PairingPurpose.entries.forEach { purpose ->
            val withUrls = code(purpose, relay = "wss://relay.example.com", ice = "stun:ä.example.com")
            listOf(code(purpose), withUrls).forEach { code ->
                val read = assertIs<CodeRead.Ok>(NativePairingCode.read(code.toByteArray())).code
                assertContentEquals(code.secret, read.secret)
                assertEquals(code.showerKey, read.showerKey)
                assertEquals(code.expiresAt, read.expiresAt)
                assertEquals(code.relay, read.relay)
                assertEquals(code.ice, read.ice)
                assertEquals(purpose, read.purpose)
                val text = code.toText()
                assertTrue(text.startsWith("KGP:"))
                val fromText = assertIs<CodeRead.Ok>(NativePairingCode.readText("  ${text.lowercase()}\n")).code
                assertContentEquals(code.toByteArray(), fromText.toByteArray())
            }
        }
        assertContentEquals(raw(), code().toByteArray())
    }

    @Test
    fun `a code carries relay storage off in an extension a build that does not know it skips`() {
        // Relay storage is on by default, with no extension.
        assertTrue(code().relayStorage)
        assertContentEquals(raw(), code().toByteArray())
        // Off: the extension 0x02 with the value 0, after the purpose.
        val off = NativePairingCode(
            secret = secret.copyOf(),
            showerKey = key,
            expiresAt = 1_794_816_000L,
            relay = null,
            ice = null,
            purpose = PairingPurpose.Invite,
            relayStorage = false,
        )
        assertContentEquals(raw(extensions = extensions(0x81, 0, 1, 2, 0x02, 0, 1, 0)), off.toByteArray())
        val read = assertIs<CodeRead.Ok>(NativePairingCode.read(off.toByteArray())).code
        assertFalse(read.relayStorage)
        assertEquals(PairingPurpose.Invite, read.purpose)
        assertFalse(assertIs<CodeRead.Ok>(NativePairingCode.readText(off.toText())).code.relayStorage)
        // Any other value, or another length, leaves it on; the extension may come first.
        listOf(
            extensions(0x81, 0, 1, 1, 0x02, 0, 1, 1),
            extensions(0x81, 0, 1, 1, 0x02, 0, 2, 0, 0),
        ).forEach { bytes ->
            assertTrue(assertIs<CodeRead.Ok>(NativePairingCode.read(raw(extensions = bytes))).code.relayStorage)
        }
        val first = raw(extensions = extensions(0x02, 0, 1, 0, 0x81, 0, 1, 1))
        assertFalse(assertIs<CodeRead.Ok>(NativePairingCode.read(first)).code.relayStorage)
    }

    @Test
    fun `a code is refused as the format says`() {
        assertEquals(CodeRefusal.OtherScope, refusal(raw(flags = 0x00)))
        assertEquals(CodeRefusal.OtherScope, refusal(raw(flags = 0x02)))
        assertEquals(CodeRefusal.TwoPurposes, refusal(raw(extensions = extensions(0x81, 0, 1, 1, 0x81, 0, 1, 2))))
        assertEquals(CodeRefusal.NoPurpose, refusal(raw(extensions = ByteArray(0))))
        assertEquals(CodeRefusal.NoPurpose, refusal(raw(extensions = byteArrayOf(0x02, 0, 0))))
        assertEquals(CodeRefusal.UnknownPurpose, refusal(raw(extensions = byteArrayOf(0x81.toByte(), 0, 1, 4))))
        assertEquals(CodeRefusal.UnknownPurpose, refusal(raw(extensions = byteArrayOf(0x81.toByte(), 0, 1, 0))))
        assertEquals(CodeRefusal.UnknownPurpose, refusal(raw(extensions = byteArrayOf(0x81.toByte(), 0, 2, 1, 0))))
        assertEquals(CodeRefusal.NeededExtension, refusal(raw(extensions = extensions(0x81, 0, 1, 1, 0x90, 0, 0))))
        assertEquals(CodeRefusal.Malformed, refusal(raw(flags = 0x05)))
        assertEquals(CodeRefusal.Malformed, refusal(raw(flags = 0x14)))
        assertEquals(CodeRefusal.NewerVersion, refusal(raw(version = 2)))
        assertEquals(CodeRefusal.OlderVersion, refusal(raw(version = 0)))
        assertEquals(CodeRefusal.Malformed, refusal(raw().also { it[0] = 0x4C }))
        assertEquals(CodeRefusal.Malformed, refusal(raw().copyOf(raw().size - 1)))
        assertEquals(CodeRefusal.Malformed, refusal(raw().copyOf(40)))
        assertEquals(CodeRefusal.Malformed, refusal(ByteArray(0)))
        assertEquals(CodeRefusal.Malformed, refusal(raw(relay = byteArrayOf(0xC3.toByte(), 0x28))))
        assertEquals(CodeRefusal.Malformed, refusal(raw(relay = ByteArray(1_025) { 'a'.code.toByte() })))
        assertEquals(CodeRefusal.Malformed, refusal(raw(extensions = extensions(0x81, 0, 1, 1) + ByteArray(256))))
        // An extension a reader may skip is skipped.
        assertIs<CodeRead.Ok>(NativePairingCode.read(raw(extensions = extensions(0x02, 0, 2, 9, 9, 0x81, 0, 1, 1))))
        val text = code().toText()
        listOf("", "KGP", "KGP:1", "KGQ:" + text.drop(4), text + "A", "x".repeat(10_000)).forEach {
            assertEquals(CodeRead.Refused(CodeRefusal.Malformed), NativePairingCode.readText(it), it)
        }
    }

    @Test
    fun `a code accepts each final byte width and rejects nonzero padding bits`() {
        repeat(5) { length ->
            val original = code(relay = "r".repeat(length))
            val text = original.toText()
            val read = assertIs<CodeRead.Ok>(NativePairingCode.readText(text)).code
            assertContentEquals(original.toByteArray(), read.toByteArray())
            if (original.toByteArray().size % 5 != 0) {
                val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
                val altered = text.dropLast(1) + alphabet[alphabet.indexOf(text.last()) + 1]
                assertEquals(CodeRead.Refused(CodeRefusal.Malformed), NativePairingCode.readText(altered))
            }
        }
    }

    @Test
    fun `a code tells when it expired and prints no secret`() {
        val code = code()
        assertFalse(code.isExpired(1_794_815_999_999L))
        assertTrue(code.isExpired(1_794_816_000_000L))
        assertFalse(secret.toHexString() in code.toString())
        assertFalse(code.toText() in code.toString())
    }

    @Test
    fun `a nonce fits its commitment and no other`() {
        val handshakes = Handshakes(CodecFixture().primitives)
        val nonce = bytes(3, 32)
        val commitment = handshakes.commitment(nonce)
        assertTrue(handshakes.fits(commitment, PublicBytes(nonce)))
        assertFalse(handshakes.fits(commitment, publicBytes(4, 32)))
        assertFalse(handshakes.fits(commitment, publicBytes(3, 31)))
    }

    @Test
    fun `the digits are six the same on both sides and differ with each input`() {
        val handshakes = Handshakes(CodecFixture().primitives)
        val reader = publicBytes(5, 32)
        val shower = publicBytes(6, 32)
        fun digits(
            secret: ByteArray = this.secret,
            hh: PublicBytes = publicBytes(7, 32),
            purpose: PairingPurpose = PairingPurpose.AddDevice,
            readerNonce: PublicBytes = publicBytes(8, 32),
        ) = handshakes.digits(secret, hh, purpose, reader, shower, readerNonce, publicBytes(9, 32))
        val base = digits()
        assertEquals(6, base.length)
        assertTrue(base.all { it.isDigit() })
        assertEquals(base, digits())
        listOf(
            digits(secret = bytes(2, 32)),
            digits(hh = publicBytes(1, 32)),
            digits(purpose = PairingPurpose.Recover),
            digits(readerNonce = publicBytes(1, 32)),
        ).forEach { assertTrue(it != base) }
    }

    @Test
    fun `the messages of a pairing are read back and refused where they break their layout`() {
        val messages = listOf(
            PairingMessage.Commit(publicBytes(1, 32)),
            PairingMessage.Nonce(publicBytes(2, 32)),
            PairingMessage.Reveal(publicBytes(3, 32)),
            PairingMessage.Confirm,
            PairingMessage.Statements(listOf(publicBytes(4, 1_790), publicBytes(5, 1_890))),
            PairingMessage.Boxes(listOf(publicBytes(6, 327))),
        )
        messages.forEach { assertEquals(PairingRead.Ok(it), PairingMessages.read(PairingMessages.write(it))) }
        val refused = listOf(
            MessageBytes(PairingTypes.COMMIT, ByteArray(31)),
            MessageBytes(PairingTypes.NONCE, ByteArray(33)),
            MessageBytes(PairingTypes.CONFIRM, ByteArray(1)),
            MessageBytes(PairingTypes.STATEMENTS, byteArrayOf(0x80.toByte())),
            MessageBytes(PairingTypes.STATEMENTS, byteArrayOf(0x81.toByte(), 0x01)),
            MessageBytes(PairingTypes.FLOW, byteArrayOf(0x80.toByte())),
            MessageBytes(PairingTypes.FLOW, byteArrayOf(0x81.toByte(), 0x40)),
        )
        refused.forEach { assertIs<PairingRead.Refused>(PairingMessages.read(it), "$it") }
        assertEquals(PairingRead.Unknown(0x01), PairingMessages.read(MessageBytes(0x01, ByteArray(0))))
        val many = (1..1_000).map { publicBytes(it, 1_890) }
        val split = PairingMessages.statements(many)
        assertTrue(split.all { PairingMessages.write(it).bytes.size + Int.SIZE_BYTES <= 128 * 1024 })
        assertTrue(split.all { it.statements.size in 1..128 })
        assertEquals(many, split.flatMap { it.statements })
    }

    @Test
    fun `both streams keep large objects whole and cap groups of tiny objects`() {
        val objects = List(129) { publicBytes(it, 1) } + publicBytes(1, 256 * 1024) + publicBytes(2, 10)
        val expected = listOf(128, 1, 1, 1)
        val statements = PairingMessages.statements(objects)
        val boxes = PairingMessages.boxes(objects)
        assertEquals(expected, statements.map { it.statements.size })
        assertEquals(expected, boxes.map { it.boxes.size })
        assertEquals(objects, statements.flatMap { it.statements })
        assertEquals(objects, boxes.flatMap { it.boxes })
    }

    @Test
    fun `the writer reads only the next requested page`() {
        val reads = mutableListOf<Int>()
        val snapshot = object : PairingSnapshot() {
            override val size: Int = 3
            override fun length(index: Int): Int = 100_000
            override fun get(index: Int): ByteArray = ByteArray(length(index)).also { reads += index }
        }
        val pages = PairingMessages.boxes(snapshot.view())
        val send = PairingMessages.sending(pages, PairingMessage.Flow(1uL, emptyList()))
        assertTrue(reads.isEmpty())
        assertEquals(4, send.size)
        assertEquals(PairingTypes.BOXES, send.first().type)
        assertEquals(listOf(0), reads)
        assertEquals(PairingTypes.FLOW, send.last().type)
        assertEquals(listOf(0), reads)
    }
}
