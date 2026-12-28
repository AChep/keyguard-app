package com.artemchep.keyguard.util.fidohybrid

import com.artemchep.keyguard.util.webauthn.PasskeyCredentialId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class HybridProtocolTest {
    @Test
    fun qrAcceptsBooleanAndUnknownFieldsAndClearsMaterial() {
        val qr = HybridQr.parse(HYBRID_QR_VECTOR)
        assertContentEquals(hex("026ff03b949241ce1dadd43519e6960e0a85b41a69a05c328103aa2bce1594ca16"), qr.peerIdentity)
        assertContentEquals(ByteArray(16) { it.toByte() }, qr.secret)
        assertTrue(qr.supportsDomain(1))
        assertFalse(qr.supportsDomain(2))
        assertFalse(qr.toString().contains("FIDO"))
        qr.clear()
        assertTrue(qr.secret.all { it == 0.toByte() })
    }

    @Test
    fun qrLimitsOnlyAssignedDomainsWhenCountIsPresent() {
        val legacy = HybridQr.parse(hybridQrText())
        assertTrue(legacy.supportsDomain(0))
        assertTrue(legacy.supportsDomain(1))

        val one = HybridQr.parse(hybridQrText(2 to 1))
        assertTrue(one.supportsDomain(0))
        assertFalse(one.supportsDomain(1))
        assertFalse(one.supportsDomain(255))
        assertTrue(one.supportsDomain(256))

        val all = HybridQr.parse(hybridQrText(2 to 256))
        assertTrue(all.supportsDomain(255))
    }

    @Test
    fun qrRejectsInvalidDomainCounts() {
        for (count in listOf(null, false, "1", -1, 257, Long.MAX_VALUE)) {
            assertFailsWith<IllegalArgumentException> { HybridQr.parse(hybridQrText(2 to count)) }
        }
    }

    @Test
    fun qrRejectsOverflowNonAsciiDigitsAndOversizedInputs() {
        // Each input but the last decodes to a valid QR without the check that refuses it.
        val overflow = HYBRID_QR_VECTOR.replace("02830791035401684", "74888385073329620") // + 2^56
        assertNotEquals(HYBRID_QR_VECTOR, overflow)
        val fullWidthDigits =
            HYBRID_QR_VECTOR.map { if (it in '0'..'9') '０' + (it - '0') else it }.joinToString("")
        val oversized = hybridQrText(5 to ByteArray(900))
        assertTrue(oversized.length > 2048)
        for (value in listOf(overflow, fullWidthDigits, oversized, "FIDO:/1")) {
            assertFails(value) { HybridQr.parse(value) }
        }
        // A long unknown field is fine below the limit.
        HybridQr.parse(hybridQrText(5 to ByteArray(700)))
    }

    @Test
    fun cborRejectsDuplicateKeysTrailingDataBadUtf8AndExcessiveDepth() {
        assertFailsWith<IllegalArgumentException> { HybridCbor.decode(hex("61ff")) }
        for (bytes in listOf(
            hex("a201000101"),
            hex("0000"),
            hex("61ff"),
            hex("9f00ff"),
            hex("5affffffff"),
            ByteArray(10) { 0x81.toByte() } + byteArrayOf(0),
        )) {
            assertFails { HybridCbor.decode(bytes) }
        }
        assertContentEquals(hex("a261610162626202"), HybridCbor.encode(mapOf("bb" to 2, "a" to 1)))
    }

    @Test
    fun assertionPreservesAllowListTypesAndRequiresVerification() {
        val request =
            parseAssertion(
                assertion(
                    mapOf(
                        3 to listOf(mapOf("type" to "unknown", "id" to byteArrayOf(5))),
                    ),
                ),
            )
        assertEquals("example.com", request.rpId)
        assertEquals("required", request.userVerification)
        assertTrue(request.allowedCredentials.isAllowCredentialsSupplied)
        assertEquals(
            "unknown",
            request.allowedCredentials.descriptors
                .single()
                .type,
        )
        assertEquals(
            PasskeyCredentialId.decode(byteArrayOf(5)),
            request.allowedCredentials.descriptors
                .single()
                .credentialId,
        )
        val discoverable = parseAssertion(assertion(mapOf(3 to emptyList<Any>())))
        assertFalse(discoverable.allowedCredentials.isAllowCredentialsSupplied)
    }

    @Test
    fun malformedHashesAndUnsupportedExtensionsCannotReachSigner() {
        for (extra in listOf(
            mapOf(2 to ByteArray(31)),
            mapOf(1 to "other.example/"),
            mapOf(4 to mapOf("hmac-secret" to true)),
            mapOf(5 to mapOf("rk" to false)),
            mapOf(3 to listOf(mapOf("type" to "public-key", "id" to "not bytes"))),
        )) {
            assertFails { parseAssertion(assertion(extra)) }
        }
    }

    @Test
    fun authenticatorOnlyAdvertisesImplementedCapabilities() {
        val info = HybridCbor.decode(HybridCtap.getInfo(ByteArray(16))) as Map<*, *>
        assertEquals(listOf("FIDO_2_0"), info[1L])
        assertEquals(listOf("hmac-secret", "hmac-secret-mc"), info[2L])
        assertEquals(listOf(1L, 2L), info[6L])
        assertEquals(mapOf("rk" to true, "up" to true, "uv" to true), info[4L])
        val post = HybridCbor.decode(HybridCtap.postHandshake(ByteArray(16))) as Map<*, *>
        assertContentEquals(HybridCtap.getInfo(ByteArray(16)), post[1L] as ByteArray)
    }

    private fun parseAssertion(command: ByteArray) = HybridCtap.assertionOptions(HybridCtap.parameters(command), null)

    private fun assertion(extra: Map<Int, Any>): ByteArray =
        byteArrayOf(2) +
            HybridCbor.encode(mapOf(1 to "example.com", 2 to ByteArray(32)) + extra)

    private fun hex(value: String): ByteArray = value.hexToByteArray()
}

// Independently packed decimal encoding, including boolean field 4 and GREASE key 65535.
internal const val HYBRID_QR_VECTOR =
    "FIDO:/6767604935059062948727942671537211028307910354016841417559286341" +
        "33814168227179318566500564050807297738025421010491811870057950297627316200281471117231106"

/** Encode a synthetic QR with the given optional CBOR fields. */
internal fun hybridQrText(vararg fields: Pair<Int, Any?>): String {
    val identity = byteArrayOf(2) + ByteArray(32) { 1 }
    val secret = ByteArray(16) { 2 }
    val bytes = HybridCbor.encode(mapOf(0 to identity, 1 to secret) + fields)
    val widths = intArrayOf(0, 3, 5, 8, 10, 13, 15, 17)
    return bytes.asList().chunked(7).joinToString("", prefix = "FIDO:/") { chunk ->
        val value = chunk.foldRight(0L) { byte, acc -> (acc shl 8) or (byte.toLong() and 255) }
        value.toString().padStart(widths[chunk.size], '0')
    }
}
