package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserProtocol
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first

class BrowserIdentityTest {
    private val crypto = NativeCryptoGenerator()
    private val seed = ByteArray(32) { it.toByte() }

    @Test
    fun `migration preserves the pairing and only the newly signed run resumes`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val previous = fixture.store.pairings().single()
        val client = fixture.connect(
            original.keyPair,
            pinned = original.noise.remoteStatic,
            suite = BrowserSuite.SIGNED,
            binding = byteArrayOf(0, 6, 2, 6, 3, 2, 6, 3),
        )
        val hash = client.prove(1)
        val setting = fixture.vaultSettings.getString("browser_extension.pairings", "")
        val saved = setting.first()
        setting.setAndCommit("""{"schemaVersion":4,"pairings":[]}""").bind()
        assertEquals("update_required", client.call(HELLO).string("error"))
        setting.setAndCommit(saved).bind()
        val hello = client.call(HELLO.replace(""""id":1""", """"id":2"""))
        assertEquals(false, hello.bool("paired"))
        assertEquals("locked", hello.string("vault"))
        assertEquals("unpaired", client.authorize(checkNotNull(original.runToken)).string("error"))
        // The outside store can change between hello and the prompt. A local failure consumes no attempts.
        val outside = fixture.pairingSettings.getString("pairings", "")
        val snapshot = outside.first()
        outside.setAndCommit("""{"schemaVersion":4,"pairings":[]}""").bind()
        repeat(BrowserProtocol.MAX_UNPROMPTED_COMMITS) {
            val nonce = crypto.seed(32)
            val commit = Base64.encode(BrowserPairingCode.commit(nonce, crypto, BrowserPairingCode.Purpose.MIGRATE))
            val start = client.call("""{"id":30,"type":"pair_commit","commit":"$commit","name":"Browser"}""")
            assertNotNull(start.string("nonce"))
            assertEquals("update_required", client.call(reveal(31, nonce)).string("error"))
        }
        outside.setAndCommit(snapshot).bind()
        val token = enroll(fixture, client, hash, BrowserPairingCode.Purpose.MIGRATE)
        original.awaitEnd()
        assertEquals(previous.id, fixture.store.pairings().single().id)
        assertEquals(previous.name, fixture.store.pairings().single().name)
        val identity = assertNotNull(fixture.vaultPairings.records()).single()
        assertTrue(identity.signing is BrowserSigningPin.Verified)
        assertEquals(identity, fixture.store.readRecords()?.single()?.identity)
        val next = fixture.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        next.prove(2)
        assertEquals(true, next.call(HELLO).bool("paired"))
        assertEquals("unauthorized", next.authorize(checkNotNull(original.runToken)).string("error"))
        assertEquals("unlocked", next.authorize(token).string("vault"))
        assertEquals("not_supported", fixture.connect(original.keyPair).hello().string("error"))
        val changed = fixture.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        changed.prove(2, signingSeed = crypto.seed(32))
        assertEquals("security", changed.call(HELLO).string("error"))
        setting.setAndCommit(saved).bind()
        val conflicting = fixture.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        conflicting.prove(2)
        assertEquals("security", conflicting.call(HELLO).string("error"))
        val conflict = fixture.service.state.first { state ->
            state.pairings.singleOrNull()?.recovery == BrowserPairing.Recovery.CONFLICT
        }.pairings.single()
        fixture.service.removePairing(conflict.id)
        assertTrue(fixture.store.pairings().isEmpty())
    }

    @Test
    fun `websocket enrollment verifies both signatures before hello`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.openWebSocketPairing()
        val client = fixture.connect(request = fixture.webSocketRequest(), suite = BrowserSuite.SIGNED)
        val hash = client.prove(0, webSocket = true)
        assertEquals(false, client.call(HELLO).bool("paired"))
        val token = enroll(fixture, client, hash, BrowserPairingCode.Purpose.ENROLL)
        fixture.lock()
        val request = fixture.webSocketRequest()
        assertEquals("not_supported", fixture.connect(client.keyPair, request = request).hello().string("error"))
        val locked = fixture.connect(client.keyPair, request = request, suite = BrowserSuite.SIGNED)
        locked.prove(2, webSocket = true)
        assertEquals(true, locked.call(HELLO).bool("paired"))
        assertEquals("locked", locked.authorize(token).string("vault"))
    }

    @Test
    fun `a failed vault write keeps the pending floor but grants no access`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        // An existing development pairing can migrate directly, even after a partial write.
        fixture.restoreRetiredPairing()
        assertEquals("not_supported", fixture.connect(original.keyPair).hello().string("error"))
        val client = fixture.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        val hash = client.prove(1)
        client.call(HELLO)
        fixture.vaultStorage.failWrites = true
        enroll(fixture, client, hash, BrowserPairingCode.Purpose.MIGRATE, failure = true)
        original.awaitEnd()
        fixture.lock()
        assertEquals("not_supported", fixture.connect(original.keyPair).hello().string("error"))
        fixture.vaultStorage.failWrites = false
        fixture.unlock()
        val changed = fixture.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        changed.prove(0, signingSeed = crypto.seed(32))
        assertEquals("security", changed.call(HELLO).string("error"))
        val retry = fixture.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        val fresh = retry.prove(1)
        assertEquals(false, retry.call(HELLO).bool("paired"))
        enroll(fixture, retry, fresh, BrowserPairingCode.Purpose.MIGRATE)
    }

    @Test
    fun `a wrong role proof closes before any rpc`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = fixture.connect(suite = BrowserSuite.SIGNED)
        client.prove(0, signProof = BrowserIdentityExchange.Companion::signAppProof)
        client.awaitEnd()
        assertTrue(fixture.store.pairings().isEmpty())
    }

    @Test
    fun `removing a pairing between approvals cancels migration`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val previous = fixture.store.pairings().single()
        val client = fixture.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        val hash = client.prove(1)
        client.call(HELLO)
        enroll(fixture, client, hash, BrowserPairingCode.Purpose.MIGRATE, failure = true) {
            fixture.service.removePairing(previous.id)
        }
        assertTrue(fixture.store.pairings().isEmpty())
        assertTrue(assertNotNull(fixture.vaultPairings.records()).isEmpty())
    }

    @Test
    fun `a failed final write leaves a removable pending record after restart`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = fixture.connect(suite = BrowserSuite.SIGNED)
        val hash = client.prove(0)
        client.call(HELLO)
        var writes = 0
        fixture.storage.beforeWrite = { if (++writes == 2) fixture.storage.failWrites = true }
        enroll(fixture, client, hash, BrowserPairingCode.Purpose.ENROLL, failure = true)
        fixture.storage.beforeWrite = {}
        fixture.storage.failWrites = false
        val next = BrowserFixture(scope, fixture.storage, fixture.vaultStorage)
        val record = next.service.state.first { state ->
            state.pairings.singleOrNull()?.recovery == BrowserPairing.Recovery.PENDING
        }.pairings.single()
        next.service.removePairing(record.id)
        assertTrue(next.store.pairings().isEmpty())
        assertTrue(assertNotNull(next.vaultPairings.records()).isEmpty())
    }

    @Test
    fun `lost acknowledgement lets the same keys confirm again over WebSocket`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.openWebSocketPairing()
        val request = fixture.webSocketRequest()
        val original = fixture.connect(request = request)
        original.hello()
        pair(fixture, original) { fixture.service.respondToApproval(it.id, true) }
        val previous = fixture.store.pairings().single()
        repeat(2) {
            fixture.openWebSocketPairing()
            val client = fixture.connect(original.keyPair, request = request, suite = BrowserSuite.SIGNED)
            val hash = client.prove(1, webSocket = true)
            assertEquals(false, client.call(HELLO).bool("paired"))
            enroll(fixture, client, hash, BrowserPairingCode.Purpose.MIGRATE)
            assertEquals(previous.id, fixture.store.pairings().single().id)
            assertEquals(previous.name, fixture.store.pairings().single().name)
        }
    }

    @Test
    fun `a missing signing seed requires removal before creating a replacement`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = fixture.connect(suite = BrowserSuite.SIGNED)
        val hash = client.prove(0)
        client.call(HELLO)
        enroll(fixture, client, hash, BrowserPairingCode.Purpose.ENROLL)
        fixture.pairingSettings.getString("browser_identity_seed", "").deleteAndCommit().bind()
        val affected = fixture.service.state.first { state ->
            state.pairings.singleOrNull()?.recovery == BrowserPairing.Recovery.MISSING_KEY
        }.pairings.single()
        repeat(2) {
            kotlin.test.assertFails { fixture.store.signingKeys.seed(crypto) }
        }
        assertEquals(1, fixture.log.messages.count { it.contains("Browser signing key unavailable") })
        fixture.service.removePairing(affected.id)
        assertEquals(32, fixture.store.signingKeys.seed(crypto).size)
    }

    @Test
    fun `re-enrollment after losing the outside store replaces the orphan vault record`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = fixture.connect(suite = BrowserSuite.SIGNED)
        val old = original.prove(0)
        original.call(HELLO)
        enroll(fixture, original, old, BrowserPairingCode.Purpose.ENROLL)
        val next = BrowserFixture(scope, vaultStorage = fixture.vaultStorage)
        val client = next.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        val hash = client.prove(0)
        client.call(HELLO)
        next.vaultStorage.failWrites = true
        enroll(next, client, hash, BrowserPairingCode.Purpose.ENROLL, failure = true)
        next.vaultStorage.failWrites = false
        val retry = next.connect(original.keyPair, suite = BrowserSuite.SIGNED)
        val fresh = retry.prove(0)
        assertEquals(false, retry.call(HELLO).bool("paired"))
        enroll(next, retry, fresh, BrowserPairingCode.Purpose.ENROLL)
        assertEquals(next.store.readRecords()?.single()?.identity, next.vaultPairings.records()?.single())
    }

    private suspend fun BrowserClient.prove(
        mode: Byte,
        signingSeed: ByteArray = seed,
        webSocket: Boolean = false,
        signProof: (ByteArray, ByteArray) -> ByteArray = { seed, hash ->
            val proof = "keyguard-browser-proof/v1\n".encodeToByteArray() + byteArrayOf(1) + hash
            NativeCryptoPrimitives.mlDsa87.sign(seed, proof)
        },
    ): ByteArray {
        val publicKey = NativeCryptoPrimitives.mlDsa87.publicKeyFromSeed(signingSeed)
        val request = byteArrayOf(mode) + publicKey + byteArrayOf(6, 3)
        noise.write(request)
        val answer = assertNotNull(noise.read())
        assertEquals(2592 + 2 + 4627, answer.size)
        val response = answer.copyOfRange(0, 2594)
        val hash = crypto.hashSha256(
            "keyguard-browser-identity/v1\n".encodeToByteArray() +
                byteArrayOf(6, 2, if (webSocket) 1 else 0, 0, origin.length.toByte()) +
                origin.encodeToByteArray() + noise.handshakeHash + keyPair.publicKey + noise.remoteStatic +
                byteArrayOf(2) + request + byteArrayOf(2) + response,
        )
        val domain = "keyguard-browser-proof/v1\n".encodeToByteArray()
        val signature = answer.copyOfRange(2594, answer.size)
        val message = domain + byteArrayOf(0) + hash
        assertTrue(NativeCryptoPrimitives.mlDsa87.verify(response.copyOf(2592), message, signature))
        noise.write(signProof(signingSeed, hash))
        return hash
    }

    private suspend fun enroll(
        fixture: BrowserFixture,
        client: BrowserClient,
        hash: ByteArray,
        purpose: BrowserPairingCode.Purpose,
        failure: Boolean = false,
        afterApproval: (suspend () -> Unit)? = null,
    ): String {
        val nonce = crypto.seed(32)
        val commit = Base64.encode(BrowserPairingCode.commit(nonce, crypto, purpose))
        val response = client.call("""{"id":3,"type":"pair_commit","commit":"$commit","name":"new name"}""")
        val appNonce = assertNotNull(response.string("nonce"), response.toString())
        client.send(reveal(4, nonce))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val code = BrowserPairingCode.code(
            hash, client.noise.remoteStatic, client.keyPair.publicKey, Base64.decode(appNonce), nonce, crypto, purpose,
        )
        val operation = prompt.operation as BrowserOperation.Pair
        assertEquals(code, operation.code)
        val existing = fixture.store.pairings().singleOrNull()
        assertEquals(existing != null, operation.verifying)
        assertEquals(existing?.name, prompt.pairingName)
        if (afterApproval != null) {
            fixture.service.respondToApproval(prompt.id, true)
            afterApproval()
        }
        assertTrue(client.call("""{"id":5,"type":"pair_confirm","nonce":"$appNonce"}""").bool("ok") == true)
        if (afterApproval == null) fixture.service.respondToApproval(prompt.id, true)
        val reply = assertNotNull(client.receive())
        if (failure) {
            assertEquals("not_allowed", reply.string("error"))
            assertEquals(null, reply.string("token"))
            return ""
        }
        return assertNotNull(reply.string("token"), reply.toString())
    }

    private companion object {
        const val HELLO = """{"id":1,"type":"hello","protocol":2,"capabilities":[],"supported_suites":[6,3]}"""
    }
}
