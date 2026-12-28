package com.artemchep.keyguard.util.fido2

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails

class Fido2AssertionTest {
    private val request = Fido2AssertionRequest(
        "vault.example.com", "https://vault.example.com", byteArrayOf(1, 2, 3),
        listOf(
            Fido2AllowedCredential(byteArrayOf(7, 8), listOf("usb", "internal", "hybrid")),
            Fido2AllowedCredential(byteArrayOf(9), listOf("nfc", "ble")),
        ),
        userVerification = Fido2UserVerification.DISCOURAGED,
        appId = "https://vault.example.com/app-id.json",
        timeoutMillis = 30_000,
    )

    @Test
    fun assertionRequestPreservesMultipleCredentialsAndDoesNotRequirePrf() {
        val parsed = parseFido2AssertionRequest(request.webAuthnJson(), request.origin)
        assertEquals(listOf("0708", "09"), parsed.credentials.map { it.id.toHexString() })
        assertContentEquals(request.challenge, parsed.challenge)
        assertEquals(Fido2UserVerification.DISCOURAGED, parsed.userVerification)
        // Rust reads the fields by position.
        val clientData =
            """{"type":"webauthn.get","challenge":"AQID","origin":"https://vault.example.com","crossOrigin":false}"""
        val expected = "03" + // assertion
            "00000000" + // user verification: discouraged
            "00007530" + // timeout: 30 000 ms
            "00000011" + textHex("vault.example.com") +
            "00000019" + textHex("https://vault.example.com") +
            "00000063" + textHex(clientData) +
            "00000025" + textHex("https://vault.example.com/app-id.json") +
            "00000002" + // credentials
            "00000002" + "0708" + "00000031" + // USB 1, internal 16, hybrid 32
            "00000001" + "09" + "00000006" + // NFC 2, BLE 4
            "00000004" + textHex("1234")
        assertEquals(expected, encodeFido2Request(Fido2Operation.Assert(request), "1234").toHexString())
    }

    private fun textHex(text: String): String = text.encodeToByteArray().toHexString()

    @Test
    fun assertionResponseRejectsTruncationAndTrailingBytes() {
        val response = Fido2AssertionResult(
            byteArrayOf(7), ByteArray(37), byteArrayOf(9), null, false, request.clientDataJson,
        )
        val wire = response.encode()
        val decoded = decodeFido2AssertionResult(wire)
        assertContentEquals(response.clientDataJson, decoded.clientDataJson)
        for (length in wire.indices) assertFails { decodeFido2AssertionResult(wire.copyOf(length)) }
        assertFails { decodeFido2AssertionResult(wire + byteArrayOf(0)) }
        assertFails { decodeFido2AssertionResult(byteArrayOf(0, 0, 0, 2) + wire.drop(4)) }
    }
}
