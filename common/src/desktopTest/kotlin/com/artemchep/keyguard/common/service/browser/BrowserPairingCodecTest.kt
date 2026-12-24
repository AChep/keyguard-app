package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.Json

/** Persisted fixtures are independent of the in-memory identity model. */
class BrowserPairingCodecTest {
    private val json = createApplicationJson()
    private val key = Base64.encode(ByteArray(32))
    private val digest = Base64.encode(ByteArray(32) { 1 })

    private fun signed(pin: String, outside: Boolean): String {
        val fields = if (outside) ""","name":"Browser","createdAt":123,"lastUsedAt":456""" else ""
        return """
            {"schemaVersion":3,"pairings":[{
              "id":"abc","origin":"origin","publicKey":"$key","minimumSecurityGeneration":3,
              "identityPin":"$pin"$fields
            }]}
        """.trimIndent()
    }

    @Test
    fun `the two signed records retain their original fields`() {
        val outside = signed(digest, outside = true)
        val inside = signed(digest, outside = false)
        val records = assertNotNull(BrowserPairingCodec.readOutside(json, outside))
        val vault = assertNotNull(BrowserPairingCodec.readVault(inside))
        assertEquals(BrowserSigningPin.Verified(digest), vault.single().signing)
        assertEquals(vault.single(), records.single().identity)
        assertJson(outside, BrowserPairingCodec.writeOutside(json, records))
        assertJson(inside, BrowserPairingCodec.writeVault(vault))
    }

    @Test
    fun `pending enrollment is readable only outside the vault`() {
        val pending = "pending:$digest"
        val outside = signed(pending, outside = true)
        val records = assertNotNull(BrowserPairingCodec.readOutside(json, outside))
        assertEquals(BrowserSigningPin.Pending(digest), records.single().identity.signing)
        assertJson(outside, BrowserPairingCodec.writeOutside(json, records))
        assertNull(BrowserPairingCodec.readVault(signed(pending, outside = false)))
    }

    private fun assertJson(expected: String, actual: String) {
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(actual))
    }
}
