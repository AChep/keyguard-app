package com.artemchep.keyguard.nativecrypto

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Runs the keys and documents of a captured Bitwarden v2 test account, and keys built here,
 * through the real native library. The Rust core holds the exhaustive tests; these cover the
 * Kotlin facade and its protocol models on every platform.
 */
class NativeCryptoBitwardenTest {
    private val bitwarden = NativeCrypto.bitwarden

    @Test
    fun inspectsEveryKeyAlgorithm() {
        val legacy = bitwarden.inspectKey(legacyKey())
        assertEquals(NativeBitwardenKeyAlgorithm.AES_256_CBC_HMAC_SHA256, legacy.algorithm)
        assertFalse(legacy.canSealEncString)

        val xaes = bitwarden.inspectKey(base64(ACCOUNT_USER_KEY))
        assertEquals(NativeBitwardenKeyAlgorithm.XAES_256_GCM, xaes.algorithm)
        assertTrue(xaes.canSealEncString)

        val xchacha = bitwarden.inspectKey(xchachaKey())
        assertEquals(NativeBitwardenKeyAlgorithm.XCHACHA20_POLY1305, xchacha.algorithm)
        assertFalse(xchacha.canSealEncString)

        val contentEncryptionKey = bitwarden.inspectKey(base64(SECURE_NOTE_CEK))
        assertEquals(NativeBitwardenKeyAlgorithm.AES_256_GCM, contentEncryptionKey.algorithm)
    }

    @Test
    fun rejectsKeysOfAnotherShape() {
        listOf(
            ByteArray(0),
            ByteArray(32),
            ByteArray(63),
            // Longer than 64 bytes, so a padded COSE key, but not one.
            ByteArray(70) { 1 },
        ).forEach { key ->
            assertFailsWith(NativeCryptoErrorCode.INVALID_ARGUMENT) { bitwarden.inspectKey(key) }
        }
    }

    @Test
    fun sealsAndOpensEveryContentFormat() {
        val key = base64(ACCOUNT_USER_KEY)
        listOf(
            NativeBitwardenContentFormat.UTF8 to "héllo".encodeToByteArray(),
            NativeBitwardenContentFormat.UTF8 to ByteArray(0),
            NativeBitwardenContentFormat.PKCS8_PRIVATE_KEY to ByteArray(40) { 0x30 },
            NativeBitwardenContentFormat.SPKI_PUBLIC_KEY to ByteArray(40) { 0x30 },
            NativeBitwardenContentFormat.OCTET_STREAM to ByteArray(16) { -1 },
            NativeBitwardenContentFormat.CBOR to byteArrayOf(0xa0.toByte()),
            NativeBitwardenContentFormat.SYMMETRIC_KEY to legacyKey(),
            NativeBitwardenContentFormat.SYMMETRIC_KEY to xchachaKey(),
        ).forEach { (contentFormat, plaintext) ->
            val sealed = bitwarden.sealEncString(key, plaintext, contentFormat)
            val opened = bitwarden.openEncString(key, sealed)
            assertEquals(contentFormat, opened.contentFormat)
            assertContentEquals(plaintext, opened.plaintext)
        }
    }

    @Test
    fun onlyAnXaesKeySeals() {
        listOf(legacyKey(), xchachaKey()).forEach { key ->
            assertFailsWith(NativeCryptoErrorCode.NO_USABLE_KEY) {
                bitwarden.sealEncString(key, byteArrayOf(1), NativeBitwardenContentFormat.OCTET_STREAM)
            }
        }
    }

    @Test
    fun rejectsATamperedMessageAndAnotherKey() {
        val key = base64(ACCOUNT_USER_KEY)
        val sealed = bitwarden.sealEncString(
            key = key,
            plaintext = "secret".encodeToByteArray(),
            contentFormat = NativeBitwardenContentFormat.UTF8,
        )
        val tampered = sealed.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertFailsWith(NativeCryptoErrorCode.AUTHENTICATION_FAILED) {
            bitwarden.openEncString(key, tampered)
        }
        // Another XAES-256-GCM key.
        assertFailsWith(NativeCryptoErrorCode.AUTHENTICATION_FAILED) {
            bitwarden.openEncString(otherXaesKey(), sealed)
        }
        assertFailsWith(NativeCryptoErrorCode.INVALID_ARGUMENT) {
            bitwarden.openEncString(legacyKey(), sealed)
        }
        assertFailsWith(NativeCryptoErrorCode.INVALID_ARGUMENT) {
            bitwarden.openEncString(key, "7.text".encodeToByteArray())
        }
    }

    @Test
    fun opensTheVaultItemEnvelopeOfTheCapturedAccount() {
        val cbor = bitwarden.openDataEnvelope(
            contentEncryptionKey = base64(SECURE_NOTE_CEK),
            envelope = base64(SECURE_NOTE_ENVELOPE),
            namespace = NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM,
        )
        // {"version": "1", "content": {..}}
        assertEquals(0xa2.toByte(), cbor.first())
        assertTrue("secureNote" in cbor.decodeToString())
    }

    @Test
    fun sealsAndOpensADataEnvelopeUnderAFreshKey() {
        val document = byteArrayOf(0xa1.toByte(), 0x61, 0x61, 0x01)
        val first = bitwarden.sealDataEnvelope(document, NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM)
        val second = bitwarden.sealDataEnvelope(document, NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM)
        assertFalse(first.contentEncryptionKey.contentEquals(second.contentEncryptionKey))
        // The key is a 61-byte AES-256-GCM COSE key, padded to 65 bytes.
        assertEquals(65, first.contentEncryptionKey.size)
        assertEquals(
            NativeBitwardenKeyAlgorithm.AES_256_GCM,
            bitwarden.inspectKey(first.contentEncryptionKey).algorithm,
        )

        assertContentEquals(
            expected = document,
            actual = bitwarden.openDataEnvelope(
                contentEncryptionKey = first.contentEncryptionKey,
                envelope = first.envelope,
                namespace = NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM,
            ),
        )
        assertFailsWith(NativeCryptoErrorCode.AUTHENTICATION_FAILED) {
            bitwarden.openDataEnvelope(
                contentEncryptionKey = second.contentEncryptionKey,
                envelope = first.envelope,
                namespace = NativeBitwardenDataEnvelopeNamespace.VAULT_ITEM,
            )
        }
        // A content-encryption key is wrapped as any other symmetric key.
        val wrapped = bitwarden.sealEncString(
            key = base64(ACCOUNT_USER_KEY),
            plaintext = first.contentEncryptionKey,
            contentFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY,
        )
        assertContentEquals(
            expected = first.contentEncryptionKey,
            actual = bitwarden.openEncString(base64(ACCOUNT_USER_KEY), wrapped).plaintext,
        )
    }

    @Test
    fun verifiesTheSignedStateOfTheCapturedAccount() {
        val state = bitwarden.verifyAccountState(
            userKey = base64(ACCOUNT_USER_KEY),
            wrappedSigningKey = base64(ACCOUNT_SIGNING_KEY),
            signedPublicKey = base64(ACCOUNT_SIGNED_PUBLIC_KEY),
            signedSecurityState = base64(ACCOUNT_SECURITY_STATE),
        )
        assertEquals(2L, state.securityVersion)

        // The signed public key is the public half of the private key the user key wraps.
        val privateKey = bitwarden.openEncString(
            key = base64(ACCOUNT_USER_KEY),
            coseEncrypt0 = base64(ACCOUNT_PRIVATE_KEY),
        )
        assertEquals(NativeBitwardenContentFormat.PKCS8_PRIVATE_KEY, privateKey.contentFormat)
        assertContentEquals(
            expected = NativeCrypto.primitives.rsaPublicKeySpkiFromPkcs8(privateKey.plaintext),
            actual = state.publicKeySpki,
        )
    }

    @Test
    fun rejectsAnAccountStateThatDoesNotVerify() {
        fun verify(
            userKey: ByteArray = base64(ACCOUNT_USER_KEY),
            wrappedSigningKey: ByteArray = base64(ACCOUNT_SIGNING_KEY),
            signedPublicKey: ByteArray = base64(ACCOUNT_SIGNED_PUBLIC_KEY),
            signedSecurityState: ByteArray = base64(ACCOUNT_SECURITY_STATE),
        ) = bitwarden.verifyAccountState(
            userKey = userKey,
            wrappedSigningKey = wrappedSigningKey,
            signedPublicKey = signedPublicKey,
            signedSecurityState = signedSecurityState,
        )

        // A tampered signature.
        assertFailsWith(NativeCryptoErrorCode.AUTHENTICATION_FAILED) {
            val tampered = base64(ACCOUNT_SECURITY_STATE)
            tampered[tampered.lastIndex] = (tampered.last().toInt() xor 1).toByte()
            verify(signedSecurityState = tampered)
        }
        // Each object in the place of the other.
        assertFailsWith(NativeCryptoErrorCode.AUTHENTICATION_FAILED) {
            verify(
                signedPublicKey = base64(ACCOUNT_SECURITY_STATE),
                signedSecurityState = base64(ACCOUNT_SIGNED_PUBLIC_KEY),
            )
        }
        // Another user key did not wrap the signing key.
        assertFailsWith(NativeCryptoErrorCode.AUTHENTICATION_FAILED) {
            verify(userKey = otherXaesKey())
        }
        // The user key of a v2 account is an XAES-256-GCM key.
        assertFailsWith(NativeCryptoErrorCode.INVALID_ARGUMENT) {
            verify(userKey = legacyKey())
        }
    }

    private fun assertFailsWith(
        code: NativeCryptoErrorCode,
        block: () -> Unit,
    ) {
        val exception = assertFailsWith<NativeCryptoException> { block() }
        assertEquals(code, exception.code)
    }

    /** A 64-byte AES-256-CBC-HMAC key. */
    private fun legacyKey(): ByteArray = ByteArray(64) { (it * 3 + 1).toByte() }

    /** An XAES-256-GCM key of an account that is not the captured one. */
    private fun otherXaesKey(): ByteArray = coseKey(seed = 2, algorithm = 0x79)

    /** An XChaCha20-Poly1305 key, which is no key of an account. */
    private fun xchachaKey(): ByteArray = coseKey(seed = 3, algorithm = 0x6f)

    /** A padded COSE symmetric key built here, with a private-use algorithm id. */
    private fun coseKey(seed: Int, algorithm: Int): ByteArray {
        val keyId = ByteArray(16) { (seed * 31 + it * 7 + 1).toByte() }
        val key = ByteArray(32) { (seed * 17 + it * 5 + 3).toByte() }
        return byteArrayOf(0xa5.toByte(), 0x01, 0x04, 0x02, 0x50) + keyId +
            byteArrayOf(
                0x03, 0x3a, 0x00, 0x01, 0x11, algorithm.toByte(),
                0x04, 0x84.toByte(), 0x03, 0x04, 0x05, 0x06,
                0x20, 0x58, 0x20,
            ) + key + byteArrayOf(0x01)
    }

    private fun base64(value: String): ByteArray = Base64.decode(value)

    private companion object {
        /** Captured from a Bitwarden v2 test account, see BitwardenV2TestVectors in `:common`. */
        const val ACCOUNT_USER_KEY =
            "pQEEAlAowxjK3Qgs3FXg/iXIHyyiAzoAARF5BIQDBAUGIFggLaNRz23ziXhDjgS0NFRmT4sGog3iQMtv8dqZr6DtS98B"

        const val ACCOUNT_SIGNING_KEY =
            "g1gcowE6AAEReQMYZQRQKMMYyt0ILNxV4P4lyB8soqEFWBgzc5gn6iU2Ss70IqX216tz1oWv8zdLN45ZBXJcUG8zLxuWcVMfaZFkVNwI" +
            "8ySpi7w9Z3LmTcX/xg7i3aIok4+auEtmyY0OS/2P/1H76/PkdCdquuYOZuF68sTia/iezOKY8ssqb5jcQHkV1EMe/2udWsKhOwgBtvjp" +
            "6lrw8iRLbL98ynvUeBo6aZIYpUlimKJNqqVkWnA15Bo+jrLExEYtBa+91mn9XD/wRKD7Hy66PLnhL7yUsOgcRPm2QeSjV3W0C/qA5Rsa" +
            "LuExUNklQc32lxzWWW0Gy0OYxd/3Z8S6doYfZHP+NcuZeFqh2jMerpip7erJewA9EazhEAqirB89Z+hrG0EyueSNEKt2GHhhqsJqXOWE" +
            "FyZBGpIR978hIPH36hk5v4kq8J/1DEdAzyJr1d9UnpDzxBSBZxYEOmmLhfpECUt8aQ1mfU1SKwlXD/TIGG/etFqnZXepyEtkn3Tfs9HT" +
            "GTblrK4bU81pBfA85jkPoM5VJcaKpCB4sutGrl01uHGFnDqP4VcNhkVd6lO96L7irbb8Wkkt1MUW44saKCix15AlNw1BsoNxd5s74WHu" +
            "ivqzur59PT9Jg+BJnkRvd4Nl7DZWRCeAFSo6EJxJ7Ptg0LvBHp5nFwHAUX7+Cx8jP+WlhS7jnYatH2CEHWZ/WPW+BamyFLhlbLuMhPCg" +
            "uoClFw+Rawsd8eBxHZLXadGTeiVccP84eAGbx0H9C3k4QKOK2bHdVrvzt/fd4MVkQOQS7exLTb9pAhfo0jpGcxyeGOAqCXSADtc9Wq8C" +
            "ORLHPYyvUPZSIlJ8HqgBL+qKTIJoYragACL2AD2taXH8/7+FcZIBopE2fxmyHXD5JADY+YA2eAHEElgq8opv5zoXyFyCpXFvB88YpCps" +
            "h+u87kbQ99CmjPmRa3Ho9MgH6nvT3jhxiuRH4lZ30kvbNf5zOZlKySv3OIvLUjgs4zHafJSfLCCT+hFEQ8+x5kKTKwZFjFrY52xLDA49" +
            "IW9KhRUCF5FWCcH7mYLfMLRqrBsAzBmnslB4VDxihBF/PZKf/gfbNjBnAbekgwAer3tBegotdwhLPGgM5tIcScfgA20SDHmGhHYaLysq" +
            "N2kHu9ZkjFGQZS0KPcdWWy7Ymm+sFwjZDnQlVQJ7DBqIeu+JPVbEq3dWoG8nuB/H+Vsl1HJCdqJyNYQD+H9gpCd2Hj7Vry/LFYuB2QiN" +
            "aeS8lXejrCHtMEEFd4VfKlhOZ1ZbwAnkD5jsdKLlggG+A3RgZl2SCc93mddKqU4jdIV7ZUTtf4ljXfPyDgNwvl/GzveOyD6cA0EljTHW" +
            "qWrkx3enqj9hQyH6CcBUYABF639xCcv/esHXzxb35LZe1SRtn6HL3xp2NW5j8AXamOOyqIkK+H6rZPBd/PuGjJKHIpaSj9KEgrapkHHd" +
            "j4PI02zzkkjYhK+vGH510cduWd0dyVNVDjg21Y+qWpKvniMjiJfcrthTAX1dbofHIukUgoR5RQoDqWqEe0G4JIh40Y+EwA3wvwzNxegd" +
            "O6jv4CQRfiPJ2ZmPQHkufJLLOxaMZiaMoCGod+wzSYF6W83dnnvSeM2wxRVN5On24gb5uNYV06kB6YY38Oj7Lm62WUrZBkQZQg2JULn/" +
            "h9ozWvcHqM/ZtBjXGlbrX9q684tLhMn4RAZ5S3gdUpM3QZKOGS7vZiecU8WsIwE/w1HKN9pIftDw67clhgfFnK+uU91zUhZlsL/p+sdd" +
            "KY/VGfg6d3sWacLJrHW5LqUxFDUsflGLt6p0EC+3ZsHQgWK1ZgFju75A1GAvED59d6W1+HNAcDVI4oUm4n1DfdHaJCMfREKaHA+HpW2J" +
            "G1QCKJmSApU1swtDH/NyH4ZS0yNsl1egjy/0sE+nE3aL7gvHAvshRWwRxeTWCI9WIITkew=="

        const val ACCOUNT_SECURITY_STATE =
            "hFgfpAE4LwMYPARQneGhl2dx8UQ66EP0rlQ8kzoAATh/AqBKoWd2ZXJzaW9uAlkJdGxMGkVEMzuNIEvWjnIO65LLfda5kcxV0LGhRZPM" +
            "GuSo4YgZa0fxGVEciPCU/XyrixW6TeV+UmHvvzmWzQV1uE4puibbSah2cjHgFIVYFsf3SpdEj+shmSOnNOxrFtBqCmuXZ2Rf1xiddEIU" +
            "2OXWhN2oh/bG05MFRUyU5TewOFpTJHm67/oQWP4NiqqVG4pxZPfdCwp7tJbcgoJHM5A1lneJpA6VcGGDJsgEKoqDdEN0inx00qn7Ywur" +
            "K1DJelFcV9o3VCd1/NWVRu69ejVoHJ7dX+OPKEZNA3mM+EzI2hJC91TekEkxQLqtBqqvTtU7y0CKHQ1FCuGE5D0znWNX/Fv639A3kjpF" +
            "IUn9uKEUIK2RFx7ilwdXqfRo5s2J7JjlE9AT8dbTUvkM/TXc8asECLJu6BzFYGDt4UORHLWjp/sByuHLWJC7CUCjIJ6y9icSUutXRh1x" +
            "qSRRKZvHfrib7KkkVoJGc3gDIc5vWZBBrMImIG6+bR+uQ8qryH/Ak57j4W37kWVLtB0rjRaaMP/fMtrjork05KWACpXoiWXcqQhXNuyi" +
            "yyjKrPZNmL2JCVMmwPMtSvaetgVz3pMCE5281B23mrN8d1ZxbVfpJ1dVwWJSqljE60FmJhdTtbC/PtjnJLmjDJNVbe8viXCNrXoppruJ" +
            "hADgKNNHz4UaISvxVOXJ7gJh2UtH4somSnPLQcgQrjFYIaydFmlUIOIuQYelUOoia2uDKm+yx6kMNn6qL1TJX8WwwR44dyiuBKJIvafA" +
            "koN/HlVIoK9uTdooIMMwQUJ7Ap9m7yiH39JC8ISWGfBGn+6HfGeeWozFiBgZmYjzhzqVL7GkjWaxwoveAvUZcGri0kn1ckRYHALma1Kb" +
            "igzz77MD2IznpCnRccP+F7XWH+cV/fglWJYT6Iet0qaV6EQaOUbbsyy8/UNxlmggthnoIJ0+nTD1GNcLHIZuHOoyMyn4jCHNAwYwZGbY" +
            "FmeExvFtE7kOP+g0/Pojy3RCklFht+TO/3i5ZbhzMdGnr7fceXY68YkXZDmOQCwHtZ9CVz54mHdO3l900K3G23FLttP54BbsUkDAZUq/" +
            "RIWoagaUajI7sWtiOyb+Ta9WfdwX7NEKuuEDzl/L4mZvTISEERug0MQfcil0v9PLiuJFkTd4we8bWYVKyfMafKDQLpQwRcMyRE2nlL21" +
            "aL1EpEfapZ+CO5g4MSU7FlRwmFyknqAo6lK/8sRxT/uWBY9PB9nsSsmAguQRIn/38+7Nd9FGuyv1K40JiVbY6h1Gp9G4ZLX/of9KxfVc" +
            "ezTD0Mt9uqcpnYqhavcbdf6XkIV9RJt6FYzTyohoXI5E5q1KpNFiihpe0As80vQ2E5I2+tUl0Ah+ydn34we8of+Zp4+69qF3AsedRGZS" +
            "XVTTlUpDiTAllYoLXw5TfnPPKMS5ZpsLepWbEp4klOr26LEP9mUXB/v7ULApnpwRYs3K8Ouv8N4PsFa3fnlw+XbO/9rtVg3ltWE20lR8" +
            "rWgmeSMCSCdPvG0Rctg9s0SCG9HdRhgyI43xoWjOn5YMttBY9yNFR39lUQoETewYLV7Z+u17oS+05oXbfVoMvtJUh0VEPeqxKF1sZMc1" +
            "6USxmSgzujWinqnkcXUrNBLkp73iHjpyYDURTI/w50i+7rdTNN2vNeSc41vjnWHldikSMIicHjNAeDabhK2xu7kzq5le691soIMXxXOE" +
            "uIfc0OPjPS1l2G26dKrcpVii2i4VjYURqPzTDfeGixEYSxX2TlwGpw8DIy/yw/i+z1ayWFROKtgLT7o7JXoOUX+/hnmBJM+EBFJKOOiF" +
            "YLjLJPgWvBATYf2Yr1q0hfTw0chpFdBURsS5CE+SXpxjFYuWJATT9A1qUeuyJuveKaDnsDQfEfkvFtmhXzk/MTvlzH1YhZ9iuF+KwWl7" +
            "0kB+MRJEO8MttyofCxa8qj8h2P6eXy25bVgZ0SLIhLM6SswT4S0eCSekwDbyecZ2sOSKLC5w3MDdoSu8me1Me9pviy4QERSOWKaaKsup" +
            "JL3hdv1sImNOQGzS0yQe5xpQGsqaJ8SaSxFoeolU+7J5aNQIA0K5uH+v+cXmamF6u85ILHz6Y+X+Ctu0jHfoPnCFHugWynSihoCi5rAd" +
            "0jHlOlsb+1FR8ogo/l7YEnJR4AIyKRM6Zez/tMKXt28H3+xkdz+nFyakO8TvXmJjC/FnOEPJTyOMsnc21vC8bumz5mbX/Vr6EID4NFe1" +
            "RAkqbqZAQh3tBsZPz7kngjocW8wxqrBwKFyewzyWUZx5RObKMyEJYfdlcoIn2fQw5GEFj29fmrUeVK2467X8/rLubR2cJfQ53VmTcMSn" +
            "sXdfUAk1I47FGSYYsKOMJIMEPPFxlmHRkCNQerKkNL//FF+8mDYKkUBcqxxAEysNRfh8b4cfmI5kTkQR2TnBY3fEbVPDMsoiOjX7QFO0" +
            "KDXdWfh8VmGXCWE9/FHpItZgx0sfgh6Sst4iabUv8uD0mi5IlGs/qO/DW9T1X6WxFAaalvDi4hUlZfal11NCPuDyDPB3rKMtxArmudc6" +
            "rcyuQj8jlK5qnAPEX3OYDinNuzVRGWGKOV5nsl2LdvXlYz0Z5kBCvDeTEPPIfIiVoJBVyHQQ+vYhSC9J+oigQ963SYRqftaRKiTf2Lla" +
            "qpKDIR5S5SY7uruhAnadak0qBGWUz3//3daTFsYAsnfLp+0ZqrzhZFbBsdX5GRxJz1Ff4Z9NbB4CaKM79w7GxktwcfZykv9qH/fczsBM" +
            "pR5rfyrDfX2dmygsrgHLGnXHBbw6o/JT6VYF8IJZydAS+SNWpVjH1MYxGK5oO27drsL8cY13M5duqBY3Y0+rAmybuukCrX0Ssity6KSh" +
            "o9ytsmeP0WRQra/QAHPIfMxjc2RGVabQLNVWXvu9ZOy3XMy4bFt2eX1BY8x94j7zNvNP+lX+qzTaBV2Dy4tpxUEiNbWWIxqBJWng2vgp" +
            "JFbeJJgCvcztCCMxsUf8lF5RufvWdLSflokdTdYHtjhWRofxGJiCfgmVarU/ajSWhktZrIf7sD969o50R3guBtmYYkskCKj+G4M75o5K" +
            "ywOE8QPllRg9sVjRz7R1arKY6pLQ0MCPLefJULNln/t6qSm/atPgnyoQ+aTQDxAlVl9leHqIlrHU2tvxBwk1P15qfpurxdXZ9vj9DCs6" +
            "QUZQVHWJk7vl5+7w9RYqXW55gIqUlbS7wN/o8/j9AAAAAAAAAAAAAAAAAAAAAAAPHi4/"

        const val ACCOUNT_SIGNED_PUBLIC_KEY =
            "hFgfpAE4LwMYPARQneGhl2dx8UQ66EP0rlQ8kzoAATh/AaBZAU6jaWFsZ29yaXRobQBtY29udGVudEZvcm1hdABpcHVibGljS2V5WQEm" +
            "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAwejvcyWrKXPOrEut7Xl5TY1zyALYFIEMhybPmW5fF4SP4P34LH6pFo3Ffjgl" +
            "MZzlz2ykde5Fpn2z5OH/C7uow2IJRqv653TGa+VQgcVM5frjcAsbiAsXEwrInD6NkdWaYDfN9uEEOAe08W8mYLnW0+Z4hAgdwrO7THJZ" +
            "fxAWaEZEpABQrwHes7T776f6n6sSPkSAHx3NYuTAlaJYJD/8CTKRESrKE9gm14VSjKpIDBY9SbZtUtZMwzwpkILWEW9tHaenZxyg38BS" +
            "mLhQ/k7rfKcDBk8SwkYM/Zxc3C2hHjus8J5e+Oq83vqZRCxaSLx889OXIiSG0mEmQj2kmmb6ewIDAQABWQl0kmK0CkRLYf1HWokpihfk" +
            "bk+w2J3JX2B15MO8Np+XMesplqdqqwZwIJNHmsv0G9mlaZuUDHmpg1Z+SSFa4Fs6V0DGRaQJhpAKzO7p3BVbexH50HowOsoY6Ptz20Nq" +
            "gX8oWiGpE8eBkyN58ELXAgspLcLnFwGDa9PaiVsfpOUXJAS0N/1Vd0IJydupz5Yh4Ndira/WCkRJloOrbrJjiMvngZQCS9FnhuUilynl" +
            "6fNuEmD5XdzxLe7qiM/1hJnYodXKENKOhXmvGLGhOtmjtioDEfSU5p062mq63Vs+ROmxQ6p3ahDrCieOLrYit13dtcNyMIu6RwKER96r" +
            "7opWv1bu2Rf+a2cxwLU2HktupSIPumw4JSbzjwFPZ01kRdkv48J7Qu2xNKsNej+i4am2K1dn2+4LAgcMiHt9Uj78HOXzFc/DCziJAbcf" +
            "549Q0OVzxr3N5U6bpuSuiNW3+D+ViWBKHNHBW7OVyjh3dSm1xQYwXwruKNpxYhiNcIVSVFivsHUp2cxO0fz89PxKjRNbbcTo9fx0vfyi" +
            "Ro48m7JNRtNASWnGEfsgySFLSosCXQpcu+/1wI/U+QsTU3ZpCAAY2NKFp2o6Blo5yXi5rr2eKb1sicpemvtxtKhiSJPDrbstzWb2lAQF" +
            "QMXRq5ohaxWOkIW6XC9dnBYhgNl+0yeX3y7RxejGYXceEjIoBs+NngisXrt4qeesQALm3u/wa7FZKL68VSlKMCa8jjmRtsXwfkxMMceU" +
            "MsOyFBc5eb+kKJWl8iwLUqWwJChtbepwFC/EW8owLHRI8zcBW96XLnEoX0nUWfvoIuoFZUwjTjpj6DotXReKv+0ssJKSqjITCM8jsvdS" +
            "M9ASClV3ppc04Yew2r5I8AHd65A5vQMiu0mWQOrVKANm48Vf1EZNNo0Iyot4IKo5trjw/r8H2RKV//7EL7Ux31G3ZLj+Yav9AZHDrQ4H" +
            "dyLmSr1fShQfiQCju5V4Q85pRZdnqFI2nlHZNiqn+Rq2Hz53ee1IJd9ahxSqVHDUFySgxo+qIfrUxCACDewodKTBrgt+f7EzRtHvrn7s" +
            "BO70M91RzY3WkC4Mk44GUcXC10qJjTZfZESbfy17PwFBzK93o/mQ3GQOK6H0JP8e+aM1zHylPHD96IBwr/p+OJULKadgrYk568TU7Jkl" +
            "hmp71QWw1k+XslRQAhVx8zZL/65yT0wByqX/80sO9Yf3guYrSYZ5rBXoWiCZDd17HgQErb43THuSgdMjunh/Kq/SjM7tB7y6w/GaeN+c" +
            "e0UH21Z1bhCAuI3fzyDaN71wAV+JLortCaFXnwXvoRgFI8csrV2ySN6WEW5HaEz/O8lTsB2rZo54CKOl9F/q99eYpShxCeOHiRTPcXhz" +
            "yg+VTjE8UtwFaicYK5sIp4wSJJF0T3+1JAMLs8lC7FFkHe7Ugbi3k3y5UzYDz8p6+R0X+XmQW3hPnngfxA6PgZdFm0fHOIWs4kCOM7WC" +
            "uwV7Y2zFhXjGhsL32ziBJA9LRTuU2jBSEXlVec1ckMxg1nVNL/EK/FW3/B8HZNr17iv08i+p2Lvqfhv3G+Z6EeW687NzOiE71rZThZ7K" +
            "03BR0TQSK1FkbaAUUzksRnbGQf5+jffZMfwFm4izqROVu2LQr/xix1jyJ4ya4V4R4jiwptEyWC7N+D0yAAgMijZWsIavoVQBLBDIQNYa" +
            "Cb38YTb4X9tFOwds3bsfxwEXiuVfO6G8umR3w1teYhHGeVPfXRW6b4LpKnH30oibrl2RepDcpcq8Mok1pHzx9qyAXrd4xtuJREG7/DG2" +
            "XhKcxX9utsyti2yX2WzEEnrWy2ZMJ1nVWR19O24IF6Dv401480nXrnK9m7J68NCCbpjqnkeNc5lLHQcknAnjNiVUx63yJJuur3sqIXS+" +
            "de1nVu85gSR5ZUQ+QDpe2PKaoo0huDKZLnvorJmfMalQRM1vrT2FEllLyHzWRhAEKoCIQxS4q1fu3FzoPmgwZq2yjtROKzumHyQbHL6G" +
            "vx5uefYf3wYjtbAXJqK1/4mbCeJvSa1pDEzz3ek7vsGxkwBu8KLcD5C/P9IqPrjAvXM3/appCA1WUbxadmrcJpujleQehr4mXuyYcORz" +
            "0QMs2uxKYcP4J7hxM6o6r+lqbTNJTKgn0CROI3mthgno+QuWnC8RKORKldU572Wh4aD2pfvELR996nM8+kcydsX013cjrhKFR90jXnsN" +
            "eNIDBUfIExOyY43jSmacVnwTl3EIk7s+WY/n7y+IlE4oYKxRA14TlHfeuvFeXxfjnzbcdz6a/ZByKohjFGsV0RXKplsVpBak5boJTCuk" +
            "I+zg30dMI3PJo2FdxsV6OTQpFdwWobTDC6J6qwutR4gQ7rW/M//PJXIWhp4mpT2T8IfG5CWvBq0jiFEw8hpbASnoDfemAc0oZmKsaX3U" +
            "Ws0hhRp7GL7kci3Goz8O1cfPXJrJVWxqEqo8cVJnu6wOnlSnynbLJCbH0j3StueqI8AlWUCeF/RwlA+NyEpWVbEJoSTnH+E/efD+Kjj4" +
            "rn/QSyxoFNRSJsc0hcK+c+RIh2o0QpIfLPzjhInqKeTXSmjj8yPgeFKwN+0ZBg8lLxZamu5fvtTcUOfx35Z0jje6XfS+cXM4sDZhlcVg" +
            "jMDgawhZBBR1GbOhxcaTKw/u0b1hn7qmFYJRddtxdhHDwgkSMMrIJ+ESXzlZwx+kqDuhtq44zNDXeQyN+IYLS1B+Slp3ILufct8hlAaS" +
            "yNvCd+jdywQjv000lDsBnc57JWBb5RA9fpdfd+hTsyi/kpxA+fzEgLnDC1Iyrlztc7kIXpoyFnxBSthOOC8xO5SNQJZ5DurR1WD8KLBA" +
            "C/2/NbR3X5mfXK/XQGZsSTQlGU5RaomPDDXQhv4LcYu45paWAzESeyFvXBxDgmjcpKPENJfJSPp9WatdceOcbuqRXJZsokm1mn+bYawX" +
            "6mRX8p9XnM+MXEi30X6Gsr7UpQPFFUHDA8GSFCF6mu3a+PEcLmE9tJj9mDHRUapQs9cY0XnZoh0x4qw1wEM0EZfgICiGutWPnROIWRDu" +
            "u/WRr3nxTJik60RJ0qM66JDnXKMtI1dJfV6/ISTKKeZutO/TX+ptvZgxinT3ryC9g6bbzWmlEtCVWv0NPkxYmqy3v9jcBEdTWp6s1u78" +
            "DRsjJTE0S0xNXH6QlqPK7wMFEVd8ibzG4e8AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAoTIy0="

        const val ACCOUNT_PRIVATE_KEY =
            "g1gdowE6AAEReQMZARwEUCjDGMrdCCzcVeD+JcgfLKKhBVgYg3Pj/CxJIR9cNae+ymEKc31dyXAzmpFHWQTR+S9SAomtgUVOGhOI57so" +
            "Xm6zcjpp9Z91JduafpS+LSZ3CwXtVh5xVWqfcSQXf47PFFHzTFq3jvEVYYdn00Eje390kFnIs0bsj8/zN+7wTlgvM6MNRFDOiYFUhqpF" +
            "/J5m/tuCwEPbzgAY7TEAuJ16/s37SgNFTHeaWYp45YB6/5ub2EYmuDepynWGhZ2dc6yke+zCCEMQPPfHy6qO6QlHuZldWAA9Ob9uZQgL" +
            "Ks9+18gBewwkuyQw3SzM8LHkPFyKPa2lHbspHtPpdYL+IO+gxmAfr92JAWIj3+Wt3fmhjEuWXpdSC164LGAiOIl4VE2Y9i39h4aWiCeF" +
            "PEBvSfBmUbZZGFogFtUVno5dszJY2U+AolbFoTHxOgShaP1R/Mvbpa7RULBnJCpATLPQ7ttXZ7R9eLXc9sbswdsQ95zdWZdWqpSP0te7" +
            "mvSF2JEXODxuBf9/bWQY2bnEBNOeIwW5sLfRJbOHycVGD+clXq2BwexO2dbCmy6hgUB1ftGUlZP5NUH8cgQgx95coXEkVIjxYyOvbz1a" +
            "XrIWlz5iEtyCh/Z0/euVuvjkcOMVCDRJ5XqJNBqkXJS6t0+m71tgnhlz7HQzOFide+AQwCj183PlRUqN3tG/KdYCchfDVTENBWfCBIBA" +
            "h7ZcA4zG1hJKNGa0eGuV2kZzWGAA1W8k3Kf2cHQEavDFAXB1VxOW6ggILSG9bXSnuS4ZpUqeIaJ5/xpU4h02veJJAayht/S73Ymg5XdK" +
            "vo++7ieQL+FZgmjGXi51Ajm0kp4EU7EvhRiQ1vJtOdIWRWDUl8Pr0frIErQ9KRXacIW2g5m6JWbxk19R5ItkqOqjAcHXN4UxgXFoekm2" +
            "L1sNGSFaERcsvVzgu+THdkcepRUrESa8CBCGsLyHR1OatVRZivSaezTmH7Bm4+QmeVH6jzceL4AeXNgVYrcTFvqyBoC53mFBbSrjDnp4" +
            "p3zfBMK5YvzmRqGPVZt3Wl3P398S3n0qsVPuS9sPA4RDByqF033dj8i92HtNZZYFrjK3Zyq35hfFk/DymztY4bAKJZcExKX6s7mK2ypm" +
            "cPOXvekyac1mQjxEJpPcM+7et05Nc68YXFAvCPCZP70VkfGf5NwzuT0UaAz6oGMPC1b7YoVnKqpTHLZlkU8eRypSEkQqA5qn95JFvQYi" +
            "TitZu7ZgECq6pm6EMTDWayfiggvg2s3d/7grtV7XHJdtdZIRJuONXtmuh2I3TeObDoK1e6pElrIwEe5ak/pcQ23Ebg9pFGmSvikO4kuI" +
            "44ouT+ZN7hLColrMEsIFhXvCuySERmbBj55bBfv48PO1Agrmw3oHIbeE+xop4xoIa3OKMaZc/xExkMUV7R2t9ytAM98cKKcB4mRQfAkF" +
            "QND4gpOvl6ZSYMEBe6+O6FWRWr2L/K2k3dct5Th8omoh3h08M0M6Z1nv5qffPs5N3j8W+4tFkjwGSWMjVi0IJWmoBZO1hNY5nj7SbwjD" +
            "BhBc0iOPE2ellGU9u7MGnZRqJBXP3BHzbnTzU6xJtxdnX8m0AylgEaDTsDOqJl32bKwZ8gMEeHSuIOLSabKUOyMvtIqdCEjSKzCyJdcz" +
            "Txd3gwF7JN5TzM2/htlKTGhgzsRQkYNLPEG86AV795PvrpW6k7iFgtDP2Sull6Lo"

        /** The secure note "Fixture note" of the same account, sealed, and its key. */
        const val SECURE_NOTE_CEK =
            "pQEEAlD4sMGufFjZf0fFgQ89blhfAwMEgQQgWCCDKylnmOFnwxFW5zuoMcbHIGVHmNMvtN65IBCcQE63XAQEBAQ="

        const val SECURE_NOTE_ENVELOPE =
            "g1hHpQEDA3gjYXBwbGljYXRpb24veC5iaXR3YXJkZW4uY2Jvci1wYWRkZWQEUPiwwa58WNl/R8WBDz1uWF86AAE4gQI6AAE4gAGhBUyL" +
            "etPx1YshDSRFPd9YecoF/nhOxeF8v1Ow84woisfFGkddjCrxZBFGyE897iIIGC+4WpsY4xfFsFcAIGhqZ2NYCTuHAM/pX4sxZuGnBWPo" +
            "iF7kGIN+B41B8WkPLfDnkr11jTgw3qqx35kBNaJvCE6OwbIYlamFnOEkeE77RzP3SHD5ebfsk1g="
    }
}
