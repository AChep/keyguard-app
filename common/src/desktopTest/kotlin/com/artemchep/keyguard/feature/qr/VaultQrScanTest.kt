package com.artemchep.keyguard.feature.qr

import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.p2psync.model.PairingCode
import com.artemchep.keyguard.feature.p2psync.model.SyncScope
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultQrScanTest {
    private val now = 1_800_000_000_000L
    private val key = Base64.encode(ByteArray(32) { 1 })
    private val pair = PairingCode(ByteArray(32), ByteArray(32), false, now / 1000 + 60, SyncScope.APP).encode()
    private val fido = "FIDO:/6767604935059062948727942671537211028307910354016841417559286341" +
        "33814168227179318566500564050807297738025421010491811870057950297627316200281471117231106"

    private fun read(text: String) = VaultQrScan.read(text, live = true, VaultQrCapabilities(passkeys = true), now)

    private fun invite(
        profile: String,
        expiry: Long = now + 60_000,
    ) = "KGS1:$profile:$expiry:$key:$key"

    @Test
    fun guideListsExactlyTheEnabledScansAndRespectsImageRestrictions() {
        val codes = mapOf(
            VaultQrAction.PASSKEY to fido,
            VaultQrAction.PAIR to pair,
            VaultQrAction.BROWSER to invite("B1"),
            VaultQrAction.WEB to invite("W1"),
            VaultQrAction.AUTHENTICATOR to "otpauth://totp/Example?secret=JBSWY3DP",
            VaultQrAction.MIGRATION to "otpauth-migration://offline?data=CAESAg==",
        )
        for (passkeys in listOf(false, true)) {
            val guide = VaultQrCapabilities(passkeys = passkeys)
            val enabled = if (passkeys) codes.keys else codes.keys - VaultQrAction.PASSKEY
            assertEquals(enabled, guide.actions.toSet())
            for ((action, code) in codes) {
                val live = VaultQrScan.read(code, true, guide, now)
                assertEquals(action.takeIf { it in enabled } ?: VaultQrAction.UNSUPPORTED, live.action)
                val file = VaultQrScan.read(code, false, guide, now)
                assertEquals(
                    action in listOf(VaultQrAction.PAIR, VaultQrAction.AUTHENTICATOR, VaultQrAction.MIGRATION),
                    file.pending,
                )
            }
        }
    }

    @Test
    fun routesWithoutRevealingOrReplayingCodes() {
        val inputs = mapOf(
            fido to VaultQrAction.PASSKEY,
            pair to VaultQrAction.PAIR,
            invite("B1") to VaultQrAction.BROWSER,
            invite("W1") to VaultQrAction.WEB,
            "otpauth://totp/GitHub:alice?secret=JBSWY3DP" to VaultQrAction.AUTHENTICATOR,
            "OTPAUTH://hotp/Example?secret=JBSWY3DP&counter=2" to VaultQrAction.AUTHENTICATOR,
            "otpauth-migration://offline?data=CAESAg==" to VaultQrAction.MIGRATION,
            "steam://JBSWY3DP" to VaultQrAction.AUTHENTICATOR,
            "motp://Example:alice?secret=0123456789abcdef&pin=1234" to VaultQrAction.AUTHENTICATOR,
        )
        inputs.forEach { (text, expected) ->
            val scan = read(text)
            assertEquals(expected, scan.action)
            assertFalse(scan.toString().contains(text))
            assertEquals(text, scan.take())
            assertFalse(scan.pending)
            assertNull(scan.take())
        }
    }

    @Test
    fun rejectsUnsupportedAndMalformedCodesWithoutFallingBackToBareSecrets() {
        listOf(
            "https://example.org", "intent://", "JBSWY3DP", "FIDO:/12", "KGP:AA",
            invite("B1", now), invite("W1", now + 120_001), invite("X1"), invite("B1") + ":gAAA",
            "otpauth-migration://offline?data=", "otpauth://x/a?secret=JBSWY3DP",
            "otpauth://totp/a?secret=9", "otpauth://totp/a?secret=JBSWY3DP&secret=JBSWY3DP",
            "otpauth://totp/a?secret=JBSWY3DP&algorithm=unknown", "otpauth://hotp/a?secret=JBSWY3DP",
            "otpauth://hotp/a?secret=JBSWY3DP&counter=-1", "steam://", "motp://a?pin=1234",
        ).forEach {
            val scan = read(it)
            assertEquals(VaultQrAction.UNSUPPORTED, scan.action)
            assertNull(scan.take())
        }
    }

    @Test
    fun refusesTheCodesOfVaultsForEveryPurpose() {
        // These are read on the screen that asks for them: a scan elsewhere must not start a pairing.
        for (purpose in PairingPurpose.entries) {
            val text = NativePairingCode(
                secret = ByteArray(32) { 1 },
                showerKey = PublicBytes(ByteArray(32) { 2 }),
                expiresAt = now / 1000 + 60,
                relay = null,
                ice = null,
                purpose = purpose,
            ).toText()
            assertIs<CodeRead.Ok>(NativePairingCode.readText(text))
            for (live in listOf(true, false)) {
                val scan = VaultQrScan.read(text, live, VaultQrCapabilities(passkeys = true), now)
                assertEquals(VaultQrAction.UNSUPPORTED, scan.action, "$purpose")
                assertFalse(scan.pending)
                assertNull(scan.take())
            }
        }
    }

    @Test
    fun decodesLabelsAndUsesBothIssuerAndUsername() {
        val input = "otpauth://hotp/Test%3Aalice%40example.com?secret=JBSWY3DP&issuer=GitHub&counter=3"
        val result = scannedKey(input)
        assertEquals("GitHub", result.issuer)
        assertEquals("alice@example.com", result.username)
        assertTrue(result.suggests("github - work", "ALICE@example.com"))
        assertFalse(result.suggests("GitHub", "bob@example.com"))
        assertFalse(result.suggests("Other", "alice@example.com"))
        assertEquals(input, result.uri)
    }
}
