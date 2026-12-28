package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The vector of flow 2's signature (`vectors.json`, `session.pairing.join`), made by the
 * reference script by another hand: `Sign(new signing key, "sig/join", acct ‖ hh ‖ signKey ‖
 * sealKey ‖ kit)` and message 2 around it, byte for byte.
 */
class JoinVectorTest {
    private val vectors: JsonObject = run {
        val directory = System.getProperty("keyguard.nativeAccount.vectors")
            ?: fail("The system property keyguard.nativeAccount.vectors, the vectors' directory, is not set.")
        val file = File(directory, "vectors.json")
        if (!file.isFile) fail("The format's vectors are missing: ${file.absolutePath}")
        Json.parseToJsonElement(file.readText()).jsonObject
    }
    private val join = vectors.getValue("session").jsonObject.getValue("pairing").jsonObject.getValue("join").jsonObject
    private val crypto = NativeCryptoAdapter
    private val primitives = Primitives(crypto)
    private val joins = JoinSignatures(primitives)

    private fun bytes(name: String) = join.getValue(name).jsonPrimitive.content.hexToByteArray()

    @Test
    fun `the join signature and message 2 are the script's, byte for byte`() {
        val seed = bytes("signingSeed")
        val signKey = PublicBytes(crypto.ed25519PublicKey(seed))
        assertEquals(PublicBytes(bytes("signKey")), signKey)
        val pqSignKey = pqSignKeyOf(primitives, seed)
        assertEquals(PublicBytes(bytes("pqSignKey")), pqSignKey)
        val invitee = Invitee(signKey, PublicBytes(bytes("sealKey")), PublicBytes(bytes("kit")), pqSignKey)
        val acct = Id.of(bytes("acct"))
        val hh = PublicBytes(bytes("hh"))
        assertEquals(bytes("signed").toHexString(), joins.signed(acct, hh, invitee).toHexString())
        // The script's ML-DSA-65 half is OpenSSL's, deterministic; this build's is hedged, so the
        // two differ, and both check. The Ed25519 halves are the same.
        val signature = joins.sign(crypto.personKey(primitives, seed), acct, hh, invitee)
        assertEquals(bytes("sig").copyOf(64).toHexString(), signature.toByteArray().copyOf(64).toHexString())
        assertTrue(joins.check(acct, hh, invitee, signature))
        assertTrue(joins.check(acct, hh, invitee, PublicBytes(bytes("sig"))))
        assertFalse(joins.check(acct, PublicBytes(bytes("otherHh")), invitee, PublicBytes(bytes("sig"))))

        val expected = PairingMessage.Flow(
            InviteMessages.JOIN,
            listOf(invitee.signKey, invitee.sealKey, invitee.kit, invitee.pqSignKey, PublicBytes(bytes("sig")))
                .map { CborBytes(it.toByteArray()) },
        )
        assertEquals(bytes("message").toHexString(), PairingMessages.write(expected).bytes.toHexString())
    }
}
