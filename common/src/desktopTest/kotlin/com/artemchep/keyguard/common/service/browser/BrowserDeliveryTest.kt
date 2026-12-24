package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserDeliveryTest {
    @Test
    fun `a replacement vault invalidates the old unlock even when the writer missed the lock`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = paired(fixture)
        val sent = CompletableDeferred<Unit>()
        client.pipe.sentGate = sent
        try {
            client.call("""{"id":10,"type":"unlock"}""")
            fixture.lock()
            fixture.unlock()
        } finally {
            sent.complete(Unit)
        }
        assertEquals(vaultEvent("locked"), client.receive())
        assertEquals(vaultEvent("unlocked"), client.receive())
    }

    @Test
    fun `a queued public key cannot outlive the vault`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val key = DSecret.SshKey(publicKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAa user@a")
        fixture.ciphers.value = listOf(fixture.login("a").copy(type = DSecret.Type.SshKey, login = null, sshKey = key))
        val client = paired(fixture)
        val page = """"url":"https://example.com/keys""""
        val query = """{"id":10,"type":"suggest_keys","kind":"ssh",$page}"""
        val handle = client.call(query).getValue("items").jsonArray.single().jsonObject.string("handle")
        val request = """{"id":11,"type":"fill_key","handle":"$handle",$page}"""
        val reply = fixture.queuedRelease(client, request)
        assertEquals("vault_locked", reply.string("error"))
    }

    private fun vaultEvent(state: String) =
        JsonObject(mapOf("event" to JsonPrimitive("vault"), "state" to JsonPrimitive(state)))
}
