package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.util.hexToByteArray
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserMessages
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserReassembler
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuites
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserVaultState
import com.artemchep.keyguard.feature.browserextension.protocol.HelloRequest
import com.artemchep.keyguard.feature.browserextension.protocol.HelloResponse
import com.artemchep.keyguard.feature.browserextension.protocol.PairCommitRequest
import com.artemchep.keyguard.feature.browserextension.protocol.PairCommitResponse
import com.artemchep.keyguard.feature.browserextension.protocol.browserOk
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuite
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The app against `browserExtension/protocol/vectors/noise_xx.json`, which the extension reads too. */
class BrowserProtocolVectorsTest {
    private val file = readVectors("noise_xx.json")
    private val vectors = file.getValue("keyguard").jsonObject
    private val websocketVectors = file.getValue("keyguard_websocket").jsonArray.map { it.jsonObject }
    private val pairing = vectors.getValue("pairing").jsonObject
    private val crypto = NativeCryptoGenerator()

    @Test
    fun `enabled suites agree with the shared registry and upgrade frame`() {
        val registry = readVectors("suites.json")
        val entries = registry.getValue("suites").jsonArray.map { it.jsonObject }
        val suites = BrowserSuite.enabled
        assertEquals(suites.ids, entries.map { it.int("id") })
        for (entry in entries) {
            val id = checkNotNull(entry.int("id"))
            val suite = checkNotNull(suites.parse(byteArrayOf(id.toByte()))).suite
            assertEquals(entry.int("generation"), suite.generation)
            assertEquals(entry.string("prefix"), suite.prefix)
            assertEquals(entry.int("pattern"), suite.pattern)
            assertEquals(entry.string("identity"), suite.identity.wireName)
        }
        assertEquals(BrowserSuite.SIGNED, suites.parse(registry.hex("upgrade"))?.suite)
    }

    @Test
    fun `replacement suites bind both offers in their original order`() {
        for (entry in readVectors("suites.json").getValue("replacements").jsonArray) {
            val vector = entry.jsonObject
            val replacement = BrowserSuite.SIGNED.copy(
                id = 9,
                generation = checkNotNull(vector.int("generation")),
                prefix = "test-replacement\n",
            )
            val suites = BrowserSuites(listOf(BrowserSuite.SIGNED, replacement, BrowserSuite.XX))
            assertEquals(vector.getValue("app").jsonArray.map { it.jsonPrimitive.int }, suites.ids)
            val selected = checkNotNull(suites.parse(vector.hex("upgrade")))
            assertEquals(vector.getValue("extension").jsonArray.map { it.jsonPrimitive.int }, selected.offer)
            assertEquals(vector.int("selected"), selected.suite.id)
        }
    }

    @Test
    fun `browser proofs bind the signer to the role in the shared vector`() {
        val vector = readVectors("identity.json")
        val seed = vector.hex("app_seed")
        val algorithm = NativeCryptoPrimitives.mlDsa87
        val key = algorithm.publicKeyFromSeed(seed)
        val hash = vector.hex("transcript")
        val domain = "keyguard-browser-proof/v1\n".encodeToByteArray()
        val appMessage = domain + byteArrayOf(0) + hash
        val signature = Base64.decode(vector.getValue("app_signature").jsonPrimitive.content)
        assertTrue(algorithm.verify(key, appMessage, signature))
        assertFalse(BrowserIdentityExchange.verifyExtensionProof(key, hash, signature))

        val app = BrowserIdentityExchange.signAppProof(seed, hash)
        assertTrue(algorithm.verify(key, appMessage, app))
        assertFalse(BrowserIdentityExchange.verifyExtensionProof(key, hash, app))
        val extension = algorithm.sign(seed, domain + byteArrayOf(1) + hash)
        assertTrue(BrowserIdentityExchange.verifyExtensionProof(key, hash, extension))
    }

    @Test
    fun `browser proofs require a SHA-256 transcript digest`() {
        val seed = ByteArray(32)
        val key = NativeCryptoPrimitives.mlDsa87.publicKeyFromSeed(seed)
        for (size in listOf(31, 33)) {
            assertFailsWith<IllegalArgumentException> { BrowserIdentityExchange.signAppProof(seed, ByteArray(size)) }
            assertFailsWith<IllegalArgumentException> {
                BrowserIdentityExchange.verifyExtensionProof(key, ByteArray(size), byteArrayOf())
            }
        }
    }

    @Test
    fun `the commitment and the code match the vectors`() {
        val extensionNonce = pairing.hex("extension_nonce")
        assertContentEquals(pairing.hex("commit"), BrowserPairingCode.commit(extensionNonce, crypto))
        assertTrue(BrowserPairingCode.matches(pairing.hex("commit"), extensionNonce, crypto))

        val code = BrowserPairingCode.code(
            handshakeHash = vectors.hex("handshake_hash"),
            appStatic = vectors.hex("resp_static_public"),
            extensionStatic = vectors.hex("init_static_public"),
            appNonce = pairing.hex("app_nonce"),
            extensionNonce = extensionNonce,
            crypto = crypto,
        )
        assertEquals(pairing.getValue("code").jsonPrimitive.content, code)
        // Either order of the statics gives the same code: they are sorted.
        assertEquals(
            code,
            BrowserPairingCode.code(
                handshakeHash = vectors.hex("handshake_hash"),
                appStatic = vectors.hex("init_static_public"),
                extensionStatic = vectors.hex("resp_static_public"),
                appNonce = pairing.hex("app_nonce"),
                extensionNonce = extensionNonce,
                crypto = crypto,
            ),
        )
    }

    @Test
    fun `the confirmation of a new run has a code of its own`() {
        val authorization = vectors.getValue("authorization").jsonObject
        val purpose = BrowserPairingCode.Purpose.AUTHORIZE
        val extensionNonce = authorization.hex("extension_nonce")
        assertContentEquals(authorization.hex("commit"), BrowserPairingCode.commit(extensionNonce, crypto, purpose))
        // A pairing commitment doesn't open a confirmation.
        assertFalse(BrowserPairingCode.matches(pairing.hex("commit"), extensionNonce, crypto, purpose))
        val code = BrowserPairingCode.code(
            handshakeHash = vectors.hex("handshake_hash"),
            appStatic = vectors.hex("resp_static_public"),
            extensionStatic = vectors.hex("init_static_public"),
            appNonce = authorization.hex("app_nonce"),
            extensionNonce = extensionNonce,
            crypto = crypto,
            purpose = purpose,
        )
        assertEquals(authorization.getValue("code").jsonPrimitive.content, code)
    }

    @Test
    fun `the framed messages read and write as in the vectors`() {
        val framed = vectors.getValue("messages").jsonArray
            .map { it.jsonObject }
            .filter { "text" in it }
        // `hello`, its response, `pair_commit`, its response.
        assertEquals(4, framed.size)
        val hello = framed[0]
        val helloResponse = framed[1]
        val commit = framed[2]
        val commitResponse = framed[3]
        // Each message is one fragment: the flags byte, then the JSON.
        for (message in framed) {
            val payload = message.hex("payload")
            assertEquals(0, payload[0].toInt())
            assertEquals(message.text(), BrowserReassembler().add(payload)?.decodeToString())
        }

        val helloRequest = BrowserMessages.parseRequest(hello.text().encodeToByteArray())
        assertEquals(1, helloRequest.decode<HelloRequest>().protocol)
        val pairCommit = BrowserMessages.parseRequest(commit.text().encodeToByteArray()).decode<PairCommitRequest>()
        assertContentEquals(pairing.hex("commit"), Base64.decode(pairCommit.commit))

        // The app pairs only while its vault is unlocked.
        val helloReply = HelloResponse(
            protocol = 1,
            capabilities = listOf("passkeys", "save"),
            paired = false,
            vault = BrowserVaultState.UNLOCKED,
        )
        assertEquals(helloResponse.text(), BrowserMessages.response(1, browserOk(helloReply)).decodeToString())
        val nonce = Base64.encode(pairing.hex("app_nonce"))
        assertEquals(
            commitResponse.text(),
            BrowserMessages.response(2, browserOk(PairCommitResponse(nonce))).decodeToString(),
        )
    }

    @Test
    fun `the browser hybrid responder accepts the shared first message`() {
        val vector = readVectors("noise_xx_hfs.json")
        val suite = vector.getValue("suite").jsonPrimitive.content.toByte()
        assertEquals(BrowserSuite.SIGNED.id.toByte(), suite)
        assertEquals(NoiseSuite.XX_HFS.id.toInt(), BrowserSuite.SIGNED.pattern)
        val prologue = BrowserSuite.SIGNED.prologue(vector.origin())
        assertContentEquals(vector.hex("prologue"), prologue)
        val keys = NativeCryptoNoise.generateKeyPair()
        NativeCryptoNoise.xxHfs(false, keys.privateKey, prologue).use { responder ->
            assertTrue(responder.readMessage(vector.hex("message1")).isEmpty())
            val expectedSize = vector.getValue("message2_length").jsonPrimitive.content.toInt()
            assertEquals(expectedSize, responder.writeMessage().size)
        }
    }

    @Test
    fun `the prologues match the vectors`() {
        assertContentEquals(vectors.hex("init_prologue"), BrowserSuite.XX.prologue(vectors.origin()))
        // The WebSocket origins: a Chromium one without its trailing slash, and Firefox's.
        assertEquals(2, websocketVectors.size)
        for (vector in websocketVectors) {
            val prologue = BrowserSuite.XX.prologue(vector.origin())
            assertContentEquals(vector.hex("init_prologue"), prologue, vector.origin())
            assertContentEquals(vector.hex("resp_prologue"), prologue, vector.origin())
            // The handshake alone, with empty payloads: messages of 32, 96 and 64 bytes.
            val messages = vector.getValue("messages").jsonArray.map { it.jsonObject }
            assertEquals(listOf(32, 96, 64), messages.map { it.hex("ciphertext").size })
            assertTrue(messages.all { it.hex("payload").isEmpty() && "text" !in it })
        }
        // Each origin binds its own handshake, so a pairing belongs to its origin.
        val hashes = (websocketVectors + vectors).map { it.getValue("handshake_hash").jsonPrimitive.content }
        assertEquals(hashes.size, hashes.toSet().size)
    }

    private fun readVectors(name: String): JsonObject {
        val text = requireNotNull(javaClass.getResource("/$name")) { "Missing $name" }.readText()
        return Json.parseToJsonElement(text).jsonObject
    }
}

private fun JsonObject.origin(): String = getValue("origin").jsonPrimitive.content

private fun JsonObject.hex(key: String): ByteArray = getValue(key).jsonPrimitive.content.hexToByteArray()

private fun JsonObject.text(): String = getValue("text").jsonPrimitive.content
