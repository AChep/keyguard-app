package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryResponseType
import com.artemchep.keyguard.common.service.agent.AgentApprovalCacheConfig
import com.artemchep.keyguard.common.service.agent.AgentApprovalCachePolicy
import com.artemchep.keyguard.common.service.agent.AgentDuplexChannel
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The run token of README section 8: the static key of a pairing alone
 * reaches nothing of the vault; the token of the browser's run does.
 */
class BrowserRunTokenTest {
    @Test
    fun `the static key alone reaches nothing of the vault and shows no prompt`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val original = paired(fixture)
        val handle = original.handle(10)

        // A new run of the browser: the same key, without the token.
        val client = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        assertEquals(true, client.hello().bool("paired"))
        for (request in listOf(
            """{"id":2,"type":"unlock"}""",
            suggest(2),
            """{"id":2,"type":"search","query":"login","url":"$PAGE"}""",
            fill(2, handle),
            """{"id":2,"type":"totp","handle":"$handle","url":"$PAGE"}""",
            """{"id":2,"type":"generate"}""",
            """{"id":2,"type":"save","url":"$PAGE","username":"bob","password":"secret"}""",
            """{"id":2,"type":"never_save","url":"$PAGE"}""",
            """{"id":2,"type":"passkey_get","origin":"https://example.com",""" +
                """"options":{"challenge":"AAAA","rpId":"example.com"},""" +
                """"mediation":"optional","same_origin_with_ancestors":true}""",
        )) {
            assertEquals("unauthorized", client.call(request).string("error"), request)
        }
        assertTrue(fixture.service.approvals.value.isEmpty())
        assertTrue(fixture.service.saves.value.isEmpty())
        assertTrue(fixture.generated.isEmpty())

        // Nor does it learn the vault's state as it changes.
        fixture.lock()
        fixture.unlock()
        assertEquals("unauthorized", client.call("""{"id":3,"type":"unlock"}""").string("error"))
    }

    @Test
    fun `the token of the run resumes a new session without a prompt`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val original = paired(fixture)
        val token = checkNotNull(original.runToken)
        fixture.service.setEnabled(true)
        original.noise.close()

        val client = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        client.hello()
        assertEquals("unlocked", client.authorize(token).string("vault"))
        assertEquals("Login a", client.call(suggest(3)).items().single().string("name"))
        // A session holds one token: it neither confirms nor presents another.
        assertEquals("invalid_request", client.authorize(token, id = 4).string("error"))
        assertEquals("invalid_request", client.call(authorizeCommit(5, ByteArray(32))).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())

        // The locked vault keeps the token.
        fixture.lock()
        assertEquals(vaultEvent("locked"), client.receive())
        val again = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        again.hello()
        assertEquals("locked", again.authorize(token).string("vault"))
    }

    @Test
    fun `a token of another key, origin or pairing authorizes nothing`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val first = paired(fixture)
        val token = checkNotNull(first.runToken)

        // Another extension, paired too, can't use the first one's token.
        val second = paired(fixture)
        val stolen = fixture.connect(second.keyPair, pinned = second.noise.remoteStatic)
        stolen.hello()
        assertEquals("unauthorized", stolen.authorize(token).string("error"))

        // Neither at another origin, nor unpaired.
        val elsewhere = fixture.connect(first.keyPair, origin = FIREFOX_ORIGIN)
        assertEquals(false, elsewhere.hello().bool("paired"))
        assertEquals("unpaired", elsewhere.authorize(token).string("error"))

        // Malformed tokens.
        val client = fixture.connect(first.keyPair, pinned = first.noise.remoteStatic)
        client.hello()
        assertEquals("invalid_request", client.authorize("not base64!").string("error"))
        assertEquals("unauthorized", client.authorize(Base64.encode(ByteArray(16)), id = 3).string("error"))
        assertEquals("unauthorized", client.authorize(Base64.encode(ByteArray(32)), id = 4).string("error"))
        assertEquals("unlocked", client.authorize(token, id = 5).string("vault"))
    }

    @Test
    fun `a confirmed run gets a new token, which ends the earlier one`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val original = paired(fixture)
        val earlier = checkNotNull(original.runToken)
        original.send(fill(11, original.handle(10)))
        val pending = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertIs<BrowserOperation.Fill>(pending.operation)

        val client = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        client.hello()
        val (prompt, response) = confirmRun(fixture, client) { fixture.service.respondToApproval(it.id, true) }
        assertIs<BrowserOperation.Authorize>(prompt.operation)
        // The prompt names the paired browser.
        assertEquals("Google Chrome", prompt.pairingName)
        assertEquals(setOf("id", "ok", "vault", "token"), response.keys)
        val token = checkNotNull(response.string("token"))
        assertNotEquals(earlier, token)
        assertEquals(1, client.call(suggest(10)).items().size)
        // The request log records the confirmation.
        withTimeout(TIMEOUT) {
            val type = CliAgentUsageHistoryRequestType.BROWSER_AUTHORIZE
            while (fixture.recorded().none { it.request == type }) delay(10)
        }

        // The earlier session closes without releasing the pending credential.
        assertEquals(null, original.receive())
        withTimeout(TIMEOUT) { fixture.service.approvals.first { it.none { prompt -> prompt.id == pending.id } } }
        val stale = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        stale.hello()
        assertEquals("unauthorized", stale.authorize(earlier).string("error"))
        assertEquals("unlocked", stale.authorize(token, id = 3).string("vault"))
    }

    @Test
    fun `a denied or mismatched confirmation gives no token`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val client = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        client.hello()

        val (_, denied) = confirmRun(fixture, client) { fixture.service.respondToApproval(it.id, false) }
        assertEquals("user_denied", denied.string("error"))
        val type = CliAgentUsageHistoryRequestType.BROWSER_AUTHORIZE
        withTimeout(TIMEOUT) { while (fixture.recorded().none { it.request == type }) delay(10) }
        val log = fixture.recorded().single { it.request == type }
        val pairing = fixture.store.pairings().single()
        assertEquals(pairing.id, log.clientId)
        assertEquals(pairing.name, log.clientName)
        assertEquals("unauthorized", client.call("""{"id":4,"type":"generate"}""").string("error"))

        // A nonce that doesn't match the commitment shows no prompt.
        client.call(authorizeCommit(5, ByteArray(32) { 1 }))
        assertEquals("security", client.call(authorizeReveal(6, ByteArray(32) { 2 })).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())
        // A pairing commitment doesn't confirm a run.
        val nonce = ByteArray(32) { 3 }
        client.call(commit(7, nonce).replace("pair_commit", "authorize_commit"))
        assertEquals("security", client.call(authorizeReveal(8, nonce)).string("error"))

        // Unpaired sessions can't confirm a run.
        val unpaired = fixture.connect()
        unpaired.hello()
        assertEquals("unpaired", unpaired.call(authorizeCommit(2, ByteArray(32))).string("error"))
    }

    @Test
    fun `a new run keeps none of the approvals of the earlier one`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val original = paired(fixture)
        val handle = original.handle(10)
        approveFill(fixture, original, fill(11, handle))
        // The approval window covers the item on the site.
        assertEquals("secret-a", original.call(fill(12, handle)).string("password"))

        val client = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        client.hello()
        confirmRun(fixture, client) { fixture.service.respondToApproval(it.id, true) }
        approveFill(fixture, client, fill(13, client.handle(12)))
    }

    @Test
    fun `a pending confirmation excludes a silent resume on that connection`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val client = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        client.hello()
        val nonce = ByteArray(32) { 42 }
        client.call(authorizeCommit(2, nonce))
        client.send(authorizeReveal(3, nonce))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertEquals("busy", client.authorize(checkNotNull(original.runToken), id = 4).string("error"))
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals(true, client.receive()?.bool("ok"))
        assertEquals("unlocked", client.call("""{"id":5,"type":"unlock"}""").string("vault"))
    }

    @Test
    fun `rotation closes a connection that paired again with the current vault`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = paired(fixture)
        val sibling = fixture.connect(client.keyPair)
        sibling.hello()
        sibling.authorize(checkNotNull(client.runToken))
        fixture.vaultPairings.update { emptyList() }
        pair(fixture, client) { fixture.service.respondToApproval(it.id, true) }
        assertEquals("revoked", sibling.receive()?.string("event"))
        sibling.awaitEnd()
        val fresh = fixture.connect(client.keyPair, pinned = client.noise.remoteStatic)
        fresh.hello()
        confirmRun(fixture, fresh) { fixture.service.respondToApproval(it.id, true) }
        client.awaitEnd()
    }

    @Test
    fun `removing the pairing ends its token`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val token = checkNotNull(original.runToken)
        val pairing = fixture.store.pairings().single()
        fixture.service.removePairing(pairing.id)
        original.awaitEnd()

        // Paired again with the same key: a new pairing, and a new token.
        val client = fixture.connect(original.keyPair)
        assertEquals(false, client.hello().bool("paired"))
        pair(fixture, client) { fixture.service.respondToApproval(it.id, true) }
        val again = fixture.connect(original.keyPair, pinned = client.noise.remoteStatic)
        again.hello()
        assertEquals("unauthorized", again.authorize(token).string("error"))
        assertEquals("unlocked", again.authorize(checkNotNull(client.runToken), id = 3).string("vault"))
    }

    @Test
    fun `an extension of version 1 is told to update`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val legacy = fixture.connect(original.keyPair, pinned = original.noise.remoteStatic)
        assertEquals("not_supported", legacy.hello(protocol = 1).string("error"))
        assertEquals("invalid_request", legacy.call("""{"id":2,"type":"unlock"}""").string("error"))
    }

    private suspend fun approveFill(fixture: BrowserFixture, client: BrowserClient, request: String) {
        client.send(request)
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("secret-a", client.receive()?.string("password"))
    }
}

class BrowserRunLifecycleTest {
    @Test
    fun `a superseded confirmation awaiting the writer does not return a stale token`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val first = fixture.connect(original.keyPair)
        first.hello()
        val gate = CompletableDeferred<Unit>()
        first.pipe.sentGate = gate
        try {
            // The client can read the commitment, but its write still holds the writer.
            val nonce = ByteArray(32)
            first.call(authorizeCommit(2, nonce))
            first.send(authorizeReveal(3, nonce))
            val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            fixture.service.respondToApproval(prompt.id, true)
            original.awaitEnd()
            val second = fixture.connect(original.keyPair)
            second.hello()
            val (_, latest) = confirmRun(fixture, second) { fixture.service.respondToApproval(it.id, true) }
            assertTrue(latest.string("token") != null)
        } finally {
            gate.complete(Unit)
        }
        val answer = checkNotNull(first.receive())
        assertEquals("unauthorized", answer.string("error"))
        assertEquals(null, answer.string("token"))
    }

    @Test
    fun `an accepted stream cannot start a handshake after the integration was disabled`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.service.state.first { it.needsAgent }
        val duplex = checkNotNull(fixture.service.open(fixture.openRequest()).upgrade)
        try {
            fixture.service.setEnabled(false)
            fixture.service.setEnabled(true)
            var reads = 0
            duplex.serve(object : AgentDuplexChannel by BrowserPipe().server {
                override suspend fun readPacket(): ByteArray? {
                    reads++
                    return null
                }
            })
            assertEquals(0, reads)
        } finally {
            duplex.close()
        }
    }

    @Test
    fun `cancelling disable during approval cleanup still ends the run token`() = browserTest { scope ->
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fixture = BrowserFixture(scope, approvalCacheConfig = {
            reading.complete(Unit)
            withContext(NonCancellable) { release.await() }
            AgentApprovalCacheConfig(1.minutes, AgentApprovalCachePolicy.Default, 0L)
        })
        fixture.login("a")
        val original = paired(fixture)
        original.send(fill(11, original.handle(10)))
        try {
            withTimeout(TIMEOUT) { reading.await() }
            val disabling = scope.launch { fixture.service.setEnabled(false) }
            fixture.service.state.first { !it.enabled }
            disabling.cancelAndJoin()
            fixture.service.setEnabled(true)
            val fresh = fixture.connect(original.keyPair)
            fresh.hello()
            assertEquals("unauthorized", fresh.authorize(checkNotNull(original.runToken)).string("error"))
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun `disabling during a pairing write records the committed pairing without authorizing a session`() =
        browserTest { scope ->
            val fixture = BrowserFixture(scope)
            val client = fixture.connect()
            client.hello()
            val nonce = ByteArray(32)
            client.call(commit(2, nonce))
            client.send(reveal(3, nonce))
            val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            val writing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.storage.beforeWrite = {
                writing.complete(Unit)
                release.await()
            }
            try {
                fixture.service.respondToApproval(prompt.id, true)
                withTimeout(TIMEOUT) { writing.await() }
                fixture.service.setEnabled(false)
            } finally {
                release.complete(Unit)
            }
            client.awaitEnd()
            val record = fixture.store.pairings().single()
            val type = CliAgentUsageHistoryRequestType.BROWSER_PAIR
            withTimeout(TIMEOUT) { while (fixture.recorded().none { it.request == type }) delay(10) }
            val log = fixture.recorded().single { it.request == type }
            assertEquals(record.id, log.clientId)
            assertEquals(CliAgentUsageHistoryResponseType.SUCCESS, log.response)
        }

    @Test
    fun `a change after hello is reported in the confirmation reply before vault events`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        fixture.lock()
        val client = fixture.connect(original.keyPair)
        assertEquals("locked", client.hello().string("vault"))
        fixture.unlock()
        val (_, reply) = confirmRun(fixture, client) { fixture.service.respondToApproval(it.id, true) }
        assertEquals("unlocked", reply.string("vault"))
        assertTrue(reply.string("token") != null)
        fixture.lock()
        assertEquals(vaultEvent("locked"), client.receive())
    }

    @Test
    fun `pairing returns its initial token even if a subsequent read would fail`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = fixture.connect()
        client.hello()
        val (_, reply) = pair(fixture, client) { prompt ->
            // Both records are committed when the outside write finishes.
            fixture.storage.beforeWrite = { fixture.beforeVaultSettingRead = { error("Vault read failed") } }
            fixture.service.respondToApproval(prompt.id, true)
        }
        fixture.beforeVaultSettingRead = {}
        fixture.storage.beforeWrite = {}
        val token = checkNotNull(reply.string("token"))
        val next = fixture.connect(client.keyPair, pinned = client.noise.remoteStatic)
        next.hello()
        assertEquals("unlocked", next.authorize(token).string("vault"))
    }

    @Test
    fun `cancelling after approval and before issue preserves the previous token`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val client = fixture.connect(original.keyPair)
        client.hello()
        val nonce = ByteArray(32) { 1 }
        client.call(authorizeCommit(2, nonce))
        client.send(authorizeReveal(3, nonce))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.beforeVaultSettingRead = {
            reading.complete(Unit)
            // Let a storage read that already started finish after cancel.
            withContext(NonCancellable) { release.await() }
        }
        try {
            fixture.service.respondToApproval(prompt.id, true)
            withTimeout(TIMEOUT) { reading.await() }
            assertEquals(true, client.call("""{"id":4,"type":"cancel","target":3}""").bool("ok"))
        } finally {
            fixture.beforeVaultSettingRead = {}
            release.complete(Unit)
        }
        assertEquals("cancelled", client.receive()?.string("error"))
        assertEquals("unlocked", client.authorize(checkNotNull(original.runToken), id = 5).string("vault"))
    }

    @Test
    fun `disabling the integration ends both existing tokens and the right to issue one`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = paired(fixture)
        val token = checkNotNull(client.runToken)
        fixture.service.setEnabled(false)
        fixture.service.setEnabled(true)
        client.awaitEnd()
        val fresh = fixture.connect(client.keyPair)
        fresh.hello()
        assertEquals("unauthorized", fresh.authorize(token).string("error"))

        val grants = BrowserRunGrants(fixture.crypto)
        val earlier = grants.generation
        grants.clear()
        assertTrue(earlier.isCompleted)
        assertEquals(null, grants.mint("pairing", client.keyPair.publicKey, "origin", earlier))
    }

    @Test
    fun `a locked vault confirms a run without granting access to items`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        fixture.lock()
        val client = fixture.connect(original.keyPair)
        client.hello()
        val (_, reply) = confirmRun(fixture, client) { fixture.service.respondToApproval(it.id, true) }
        assertEquals("locked", reply.string("vault"))
        assertEquals("vault_locked", client.call(suggest(10)).string("error"))
    }
}

private const val PAGE = "https://example.com/"

private fun suggest(id: Int) = """{"id":$id,"type":"suggest","url":"$PAGE"}"""

private fun fill(id: Int, handle: String) = """{"id":$id,"type":"fill","handle":"$handle","url":"$PAGE"}"""

private suspend fun BrowserClient.handle(id: Int): String =
    checkNotNull(call(suggest(id)).items().single().string("handle"))

private fun JsonObject.items(): List<JsonObject> = (getValue("items") as JsonArray).map { it.jsonObject }

private fun vaultEvent(state: String) =
    JsonObject(mapOf("event" to JsonPrimitive("vault"), "state" to JsonPrimitive(state)))
