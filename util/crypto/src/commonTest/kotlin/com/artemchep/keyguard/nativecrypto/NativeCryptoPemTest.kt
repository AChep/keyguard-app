package com.artemchep.keyguard.nativecrypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NativeCryptoPemTest {
    @Test
    fun inspectsCertificateChain() {
        val result = NativeCrypto.pem.inspect(EC_CERT_CHAIN_PEM.encodeToByteArray())
        assertEquals(0, result.skippedBlocks)
        assertEquals(2, result.blocks.size)

        val leaf = assertIs<NativePemBlockPayload.Certificate>(result.blocks[0].payload)
        assertEquals("CERTIFICATE", result.blocks[0].label)
        assertEquals("Keyguard Test EC Client", leaf.subjectCommonName)
        assertEquals("Keyguard Test CA", leaf.issuerCommonName)
        assertEquals("EC P-256", leaf.keyType)
        assertEquals(3, leaf.version)
        assertFalse(leaf.isCa)
        assertEquals(32, leaf.sha256Fingerprint.size)
        assertTrue(leaf.notBefore < leaf.notAfter)

        val ca = assertIs<NativePemBlockPayload.Certificate>(result.blocks[1].payload)
        assertEquals("Keyguard Test CA", ca.subjectCommonName)
        assertTrue(ca.isCa)
    }

    @Test
    fun inspectsLegacyEncryptedPrivateKeyAndOpaqueBlocks() {
        val pem = """
            -----BEGIN RSA PRIVATE KEY-----
            Proc-Type: 4,ENCRYPTED
            DEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF

            AQIDBAUGBwgJCgsMDQ4PEA==
            -----END RSA PRIVATE KEY-----
            -----BEGIN DH PARAMETERS-----
            AQIDBA==
            -----END DH PARAMETERS-----
        """.trimIndent()
        val result = NativeCrypto.pem.inspect(pem.encodeToByteArray())
        assertEquals(2, result.blocks.size)

        val privateKey = assertIs<NativePemBlockPayload.PrivateKey>(result.blocks[0].payload)
        assertEquals(NativePemKeyFormat.PKCS1, privateKey.format)
        assertTrue(privateKey.encrypted)
        assertEquals("RSA", privateKey.keyType)
        assertEquals("AES-256-CBC", privateKey.encryptionAlgorithm)

        assertIs<NativePemBlockPayload.Opaque>(result.blocks[1].payload)
        assertEquals("DH PARAMETERS", result.blocks[1].label)
        assertEquals(4, result.blocks[1].byteLength)
    }

    @Test
    fun inspectsSpkiPublicKeyAndOpenSshPrivateKey() {
        val spkiPem = """
            -----BEGIN PUBLIC KEY-----
            MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOG7hcvPapiMlrwIaaPcHURo=
            -----END PUBLIC KEY-----
        """.trimIndent()
        val spkiResult = NativeCrypto.pem.inspect(spkiPem.encodeToByteArray())
        assertEquals(1, spkiResult.blocks.size)
        val pub = assertIs<NativePemBlockPayload.PublicKey>(spkiResult.blocks[0].payload)
        assertEquals(NativePemKeyFormat.SPKI, pub.format)
        assertEquals("Ed25519", pub.keyType)
        assertEquals(32, pub.sha256Fingerprint.size)

        val generated = NativeCrypto.ssh.generate(NativeSshKeyType.ED25519)
        val described = NativeCrypto.ssh.describe(
            type = generated.type,
            privateKey = generated.privateKey,
            publicKey = generated.publicKey,
        )
        val sshResult = NativeCrypto.pem.inspect(described.privateKeyPem.encodeToByteArray())
        assertEquals(1, sshResult.blocks.size)
        val priv = assertIs<NativePemBlockPayload.PrivateKey>(sshResult.blocks[0].payload)
        assertEquals(NativePemKeyFormat.OPENSSH, priv.format)
        assertFalse(priv.encrypted)
        assertEquals("Ed25519", priv.keyType)
        assertEquals(32, priv.publicSha256Fingerprint.size)

        val malformedPem = """
            -----BEGIN CERTIFICATE-----
            AAAA
            -----END CERTIFICATE-----
        """.trimIndent() + "\n"
        val malformedResult = NativeCrypto.pem.inspect(malformedPem.encodeToByteArray())
        assertEquals(1, malformedResult.blocks.size)
        assertEquals("CERTIFICATE", malformedResult.blocks[0].label)
        assertIs<NativePemBlockPayload.Malformed>(malformedResult.blocks[0].payload)
    }

    @Test
    fun returnsEmptyForPlainText() {
        val result = NativeCrypto.pem.inspect("plain text".encodeToByteArray())
        assertTrue(result.blocks.isEmpty())
        assertEquals(0, result.skippedBlocks)
    }

    private companion object {
        val EC_CERT_CHAIN_PEM = """
            -----BEGIN CERTIFICATE-----
            MIIBgjCCASegAwIBAgIUHbab0FIC/Odi9WhMO7ijIau+yyYwCgYIKoZIzj0EAwIw
            GzEZMBcGA1UEAwwQS2V5Z3VhcmQgVGVzdCBDQTAeFw0yNjExMDIwNTU4MjVaFw0z
            NjEwMzAwNTU4MjVaMCIxIDAeBgNVBAMMF0tleWd1YXJkIFRlc3QgRUMgQ2xpZW50
            MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAENgitAZTP1YgfLO8/eJ5+UaKaJ2nN
            GPqjEQeJ5Qfz7s2bhiNkZzri3vw/4m7B8OtO0QiEZ6ZZQY1PH1kT0ki2EaNCMEAw
            HQYDVR0OBBYEFNBrtftKoqSfB6bix29HWLMKGWNKMB8GA1UdIwQYMBaAFEXm9JqV
            Jk0ePHj+REeDVlZyZyBdMAoGCCqGSM49BAMCA0kAMEYCIQCuoR1Z0Ilpj1ocV1J9
            E7zxsfLLvB47TlvomVHCK88eCAIhAMKTfW4PNAjE+RnheRYdcrmKvRHifHbMyJ+r
            5WhnhNy9
            -----END CERTIFICATE-----
            -----BEGIN CERTIFICATE-----
            MIIBazCCARCgAwIBAgIUJpkF94hikdfzld2p+oAd5GEacnEwCgYIKoZIzj0EAwIw
            GzEZMBcGA1UEAwwQS2V5Z3VhcmQgVGVzdCBDQTAeFw0yNjExMDIwNTU4MjVaFw0z
            NjEwMzAwNTU4MjVaMBsxGTAXBgNVBAMMEEtleWd1YXJkIFRlc3QgQ0EwWTATBgcq
            hkjOPQIBBggqhkjOPQMBBwNCAAQYs5LDJ9lPOeINn8PVxWws7PqOTf1K6YkeV4Nf
            2WtRujA43cwrEB+5viOjLa84sKQwrxZCJRy21WIAZhJFOBowozIwMDAdBgNVHQ4E
            FgQUReb0mpUmTR48eP5ER4NWVnJnIF0wDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjO
            PQQDAgNJADBGAiEAtpU2o0x44ToLBh8jWU6BJM+UPl+oSQDx/jO0u+zSRG0CIQDa
            qQPVV24us6+jmRcoY7e+FCZLXJhcDkz2zvpP+9/Fmw==
            -----END CERTIFICATE-----
        """.trimIndent()
    }
}
