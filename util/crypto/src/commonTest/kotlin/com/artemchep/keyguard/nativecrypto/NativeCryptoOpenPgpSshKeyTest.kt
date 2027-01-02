package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** An OpenPGP authentication key turned into an SSH key through the real native library. */
class NativeCryptoOpenPgpSshKeyTest {
    @Test
    fun parsesTheAuthenticationCapabilityAndTheSshKeyType() {
        val result = NativeCrypto.openPgp.parsePublicKeys(
            keyData = PRIVATE_KEY.encodeToByteArray(),
            referenceTimeEpochSeconds = REFERENCE_TIME,
        )

        val key = assertIs<NativeOpenPgpPublicKeyParseResult.Success>(result).keys.single()
        assertEquals(FINGERPRINT, key.fingerprint)
        assertTrue(key.primaryCanAuthenticate)
        assertEquals(NativeSshKeyType.ED25519, key.primarySshKeyType)
    }

    @Test
    fun exportsTheSameKeyAsGnuPg() {
        val material = NativeCrypto.ssh.fromOpenPgpKey(
            privateKey = PRIVATE_KEY.encodeToByteArray(),
            componentFingerprint = FINGERPRINT,
        )
        try {
            assertEquals(NativeSshKeyType.ED25519, material.type)
            val description = NativeCrypto.ssh.describe(
                type = material.type,
                privateKey = material.privateKey,
                publicKey = material.publicKey,
            )
            assertEquals(PUBLIC_KEY_OPENSSH, description.publicKeyOpenSsh.trim())
            assertTrue(description.privateKeyPem.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
        } finally {
            material.privateKey.fill(0)
        }
    }

    @Test
    fun anUnknownComponentHasNoUsableKey() {
        val error = assertFailsWith<NativeCryptoException> {
            NativeCrypto.ssh.fromOpenPgpKey(
                privateKey = PRIVATE_KEY.encodeToByteArray(),
                componentFingerprint = FINGERPRINT.reversed(),
            )
        }
        assertEquals(NativeCryptoErrorCode.NO_USABLE_KEY, error.code)
    }

    private companion object {
        const val REFERENCE_TIME = 1_784_073_601L
        const val FINGERPRINT = "67AB63A3FA23CCD1BE57C65F4DDDF02C70F79859"

        /** `gpg --export-ssh-key` for [PRIVATE_KEY]. */
        const val PUBLIC_KEY_OPENSSH =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIHhfrAE5zWpcXxMOzcid4lxSVrPcRHAbpqUXPXX6oUty"

        /** The `ssh-auth-primary-secret.asc` fixture of the Rust crate: a public test key. */
        val PRIVATE_KEY = """
            -----BEGIN PGP PRIVATE KEY BLOCK-----

            lFgEaVW5ABYJKwYBBAHaRw8BAQdAeF+sATnNalxfEw7NyJ3iXFJWs9xEcBumpRc9
            dfqhS3IAAQC5LQVZ2k259An8+W9vwE65/fpWbX9eY8JDcmFoQwVbXw/4tCZTU0gg
            cHJpbWFyeSA8c3NoLXByaW1hcnlAdGVzdC5pbnZhbGlkPoivBBMWCgBXFiEEZ6tj
            o/ojzNG+V8ZfTd3wLHD3mFkFAmlVuQAbFIAAAAAABAAObWFudTIsMi41KzEuMTIs
            MCwzAhsjBQsJCAcCAiICBhUKCQgLAgQWAgMBAh4HAheAAAoJEE3d8Cxw95hZLIQA
            /RfvN6X+b7c7E3NE7WaEU2pjWFXpmmwV7F75Gnj5ds11AP9YPnry6w/znTTavl4k
            pOqYgnIXXUotdR0BnP6VkvaOCA==
            =rMdJ
            -----END PGP PRIVATE KEY BLOCK-----
        """.trimIndent()
    }
}
