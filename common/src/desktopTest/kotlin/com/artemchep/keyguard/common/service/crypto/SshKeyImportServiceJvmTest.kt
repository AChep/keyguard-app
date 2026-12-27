package com.artemchep.keyguard.common.service.crypto

import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeKeyPairGenerator
import com.artemchep.keyguard.crypto.NativeSshKeyImportService
import com.artemchep.keyguard.nativecrypto.NativeCryptoErrorCode
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.nativecrypto.NativeCryptoSsh
import com.artemchep.keyguard.common.model.FileResource
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.text.readFromFileAsBytes
import com.artemchep.keyguard.common.util.toHex
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.home.vault.add.handleSshKeyFileImport
import com.artemchep.keyguard.platform.leParseUri
import kotlinx.coroutines.delay
import kotlinx.io.Buffer
import kotlinx.io.Source
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SshKeyImportServiceJvmTest {
    private val keyPairGenerator = NativeKeyPairGenerator(Base64ServiceImpl())
    private val service = NativeSshKeyImportService

    @Test
    fun `imported PKCS8 RSA key keeps canonical private pem after repopulate`() {
        val imported = service.`import`(
            SshKeyImportRequest(
                content = PKCS8_RSA,
                fileName = "id_rsa.pk8",
                passphrase = null,
            ),
        )
        val keyPair = assertIs<SshKeyImportResult.Success>(imported).keyPair

        val repopulated = keyPairGenerator.populate(
            keyPairGenerator.parse(
                privateKey = keyPair.privateKey.ssh,
                publicKey = keyPair.publicKey.ssh,
            ),
        )

        assertEquals(keyPair.privateKey.ssh, repopulated.privateKey.ssh)
    }

    @Test
    fun `unencrypted PuTTY integrity failures reach the application as malformed keys`() {
        for (version in 1..3) {
            val document = requireNotNull(
                javaClass.getResource("/ssh-import-corpus/ppk/v$version-rsa-none.ppk"),
            ).readText()
            val withoutMac = document.lineSequence()
                .filterNot { it.startsWith("Private-MAC:") }
                .joinToString("\n")
            val changedComment = document.replace("Comment: ", "Comment: corrupted ")
            for (content in listOf(withoutMac, changedComment)) {
                assertEquals(
                    SshKeyImportResult.Error(SshKeyImportError.MalformedKey),
                    service.`import`(SshKeyImportRequest(content = content)),
                )
            }
        }
    }

    @Test
    fun `PuTTY RSA key without private factors is malformed`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.MalformedKey),
            service.`import`(
                SshKeyImportRequest(
                    content = toPuTTYRsaPrivateKey(generateRsaKeyPair(), includeFactors = false),
                    fileName = "id_rsa.ppk",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `imported PuTTY RSA key signs through native crypto`() {
        val sourceKeyPair = generateRsaKeyPair()
        val imported = service.`import`(
            SshKeyImportRequest(
                content = toPuTTYRsaPrivateKey(sourceKeyPair),
                fileName = "id_rsa.ppk",
                passphrase = null,
            ),
        )
        val keyPair = assertIs<SshKeyImportResult.Success>(imported).keyPair
        val data = "PuTTY RSA import".encodeToByteArray()

        val result = NativeCrypto.ssh.sign(
            privateKeyPem = keyPair.privateKey.ssh,
            publicKeyOpenSsh = keyPair.publicKey.ssh,
            data = data,
            flags = 0x02,
        )

        assertEquals("rsa-sha2-256", result.algorithm)
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(sourceKeyPair.public)
        verifier.update(data)
        assertTrue(verifier.verify(result.signature))
    }

    @Test
    fun `file import preserves non UTF8 PuTTY comments through passphrase retry`() = kotlinx.coroutines.test.runTest {
        for ((fixture, passphrase) in listOf(
            "v1-rsa-none.ppk" to null,
            "v2-rsa-none.ppk" to null,
            "v3-rsa-none.ppk" to null,
            "v2-ed25519-aes256-cbc.ppk" to "123456",
        )) {
            val text = requireNotNull(javaClass.getResource("/ssh-import-corpus/ppk/$fixture")).readText()
            val raw = puttyWithRawComment(text, passphrase)
            var ownedBytes: ByteArray? = null
            var imported = false
            val textService = object : TextService {
                override suspend fun readFromResources(fileResource: FileResource): Source = error("unused")
                override fun readFromFile(uri: String): Source = Buffer().apply { write(raw) }
            }
            handleSshKeyFileImport(
                info = FilePickerResult(leParseUri("file:///key.ppk"), fixture, raw.size.toLong()),
                readBytes = { uri -> textService.readFromFileAsBytes(uri).also { ownedBytes = it } },
                importSshKey = { request ->
                    assertContentEquals(raw, request.content)
                    service.import(request)
                },
                onSuccess = { imported = true },
                onNeedsPassphrase = { result, fileName, content ->
                    assertEquals("PuTTY", result.formatLabel)
                    delay(1)
                    assertContentEquals(raw, content)
                    assertIs<SshKeyImportResult.Success>(
                        service.import(SshKeyImportRequest(content, fileName, passphrase)),
                    )
                    assertContentEquals(raw, content)
                    imported = true
                },
                onImportError = { error("Unexpected import error: $it") },
                onReadError = { error("Unexpected read error") },
                onCertificate = { error("Unexpected certificate") },
            )
            assertTrue(imported, fixture)
            assertContentEquals(ByteArray(raw.size), ownedBytes)
            // The same file after lossy UTF-8 decoding cannot verify its MAC.
            assertEquals(
                SshKeyImportResult.Error(
                    if (passphrase == null) SshKeyImportError.MalformedKey else SshKeyImportError.InvalidPassphrase,
                ),
                service.import(SshKeyImportRequest(raw.decodeToString(), fixture, passphrase)),
            )
        }
    }

    @Test
    fun `rejects unsupported algorithm in a supported container`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.UnsupportedAlgorithm),
            service.`import`(
                SshKeyImportRequest(
                    content = PKCS8_ECDSA_SECP256K1,
                    fileName = "id_ecdsa",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `rejects malformed key material`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.MalformedKey),
            service.`import`(
                SshKeyImportRequest(
                    content = """
                    -----BEGIN RSA PRIVATE KEY-----
                    not-base64
                    -----END RSA PRIVATE KEY-----
                """.trimIndent(),
                    fileName = "broken_rsa",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `rejects unsupported format`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.UnsupportedFormat),
            service.`import`(
                SshKeyImportRequest(
                    content = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleOnly",
                    fileName = "id_ed25519.pub",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `blank input returns the typed unsupported format result`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.UnsupportedFormat),
            service.`import`(
                SshKeyImportRequest(
                    content = "   ",
                    fileName = "empty",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `oversized import inputs return the stable resource limit error`() {
        listOf(
            assertFailsWith<NativeCryptoException> {
                NativeCryptoSsh.importPrivateKey(content = ByteArray(1024 * 1024 + 1))
            },
            assertFailsWith<NativeCryptoException> {
                NativeCryptoSsh.importPrivateKey(
                    content = "key".encodeToByteArray(),
                    passphrase = "x".repeat(16 * 1024 + 1),
                )
            },
        ).forEach { failure ->
            assertEquals("ssh_private_key_import", failure.operation)
            assertEquals(NativeCryptoErrorCode.RESOURCE_LIMIT, failure.code)
        }
    }

    @Test
    fun `generated SSH keys round-trip through import`() {
        val generated = keyPairGenerator.populate(
            keyPairGenerator.ed25519(),
        )

        val result = service.`import`(
            SshKeyImportRequest(
                content = generated.privateKey.ssh,
                fileName = "generated_ed25519",
                passphrase = null,
            ),
        )
        val imported = assertIs<SshKeyImportResult.Success>(result).keyPair

        assertEquals(generated.type, imported.type)
        assertEquals(generated.publicKey.ssh, imported.publicKey.ssh)
        assertEquals(generated.publicKey.fingerprint, imported.publicKey.fingerprint)
    }

    @Test
    fun `generated ECDSA keys round-trip through import on every curve`() {
        com.artemchep.keyguard.common.service.crypto.KeyPairGenerator.EcdsaCurve.entries.forEach { curve ->
            val generated = keyPairGenerator.populate(
                keyPairGenerator.ecdsa(curve),
            )

            val result = service.`import`(
                SshKeyImportRequest(
                    content = generated.privateKey.ssh,
                    fileName = "generated_ecdsa",
                    passphrase = null,
                ),
            )
            val imported = assertIs<SshKeyImportResult.Success>(result).keyPair

            assertEquals(curve.type, imported.type)
            assertEquals(generated.publicKey.ssh, imported.publicKey.ssh)
            assertEquals(generated.publicKey.fingerprint, imported.publicKey.fingerprint)
        }
    }

    private fun generateRsaKeyPair(): java.security.KeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA")
        keyPairGenerator.initialize(2048, SecureRandom())
        return keyPairGenerator.generateKeyPair()
    }

    private fun puttyWithRawComment(document: String, passphrase: String?): ByteArray {
        val lines = document.lines()
        fun payload(header: String): ByteArray {
            val index = lines.indexOfFirst { it.startsWith("$header: ") }
            val count = lines[index].substringAfter(": ").toInt()
            return Base64.getDecoder().decode(lines.subList(index + 1, index + 1 + count).joinToString(""))
        }
        val public = payload("Public-Lines")
        var private = payload("Private-Lines")
        val encrypted = passphrase != null
        val v3 = document.startsWith("PuTTY-User-Key-File-3:")
        if (encrypted) {
            val password = passphrase.encodeToByteArray()
            val digest = MessageDigest.getInstance("SHA-1")
            val key = (digest.digest(byteArrayOf(0, 0, 0, 0) + password) +
                digest.digest(byteArrayOf(0, 0, 0, 1) + password)).copyOf(32)
            private = Cipher.getInstance("AES/CBC/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
                doFinal(private)
            }
        }
        val comment = byteArrayOf(0x63, 0x61, 0x66, 0xe9.toByte())
        val mac = puttyMac(
            v3 = v3,
            passphrase = passphrase,
            lines.first().substringAfter(": ").encodeToByteArray(),
            (if (encrypted) "aes256-cbc" else "none").encodeToByteArray(),
            comment,
            public,
            private,
        )
        return ByteArrayOutputStream().use { output ->
            lines.filter(String::isNotEmpty).forEach { line ->
                when {
                    line.startsWith("Comment:") -> output.write("Comment: ".encodeToByteArray() + comment)
                    line.startsWith("Private-MAC:") -> output.write(
                        "Private-MAC: ${mac.toHex()}".encodeToByteArray(),
                    )
                    else -> output.write(line.encodeToByteArray())
                }
                output.write('\n'.code)
            }
            output.toByteArray()
        }
    }

    private fun toPuTTYRsaPrivateKey(
        keyPair: java.security.KeyPair,
        includeFactors: Boolean = true,
    ): String {
        val publicKey = keyPair.public as RSAPublicKey
        val privateKey = keyPair.private as RSAPrivateCrtKey

        val publicPayload = encodeSshWire(
            "ssh-rsa".encodeToByteArray(),
            publicKey.publicExponent.encodeMpint(),
            publicKey.modulus.encodeMpint(),
        )
        // PuTTY's iqmp is q^-1 mod p, the same value as the JDK CRT coefficient.
        val privateFields = listOf(privateKey.privateExponent) + if (includeFactors) {
            listOf(privateKey.primeP, privateKey.primeQ, privateKey.crtCoefficient)
        } else {
            emptyList()
        }
        val privatePayload = encodeSshWire(
            *privateFields.map { it.encodeMpint() }.toTypedArray(),
        )

        val comment = "keyguard-test-rsa"
        val publicBase64 = Base64.getEncoder().encodeToString(publicPayload)
        val privateBase64 = Base64.getEncoder().encodeToString(privatePayload)
        val mac = puttyMac(
            v3 = false,
            passphrase = null,
            "ssh-rsa".encodeToByteArray(),
            "none".encodeToByteArray(),
            comment.encodeToByteArray(),
            publicPayload,
            privatePayload,
        )

        return buildString {
            appendLine("PuTTY-User-Key-File-2: ssh-rsa")
            appendLine("Encryption: none")
            appendLine("Comment: $comment")
            appendLine("Public-Lines: ${publicBase64.chunked(70).size}")
            publicBase64.chunked(70).forEach { appendLine(it) }
            appendLine("Private-Lines: ${privateBase64.chunked(70).size}")
            privateBase64.chunked(70).forEach { appendLine(it) }
            appendLine("Private-MAC: ${mac.toHex()}")
        }
    }

    /** PPK v1/v2 use HMAC-SHA1; unencrypted v3 uses HMAC-SHA256 with an empty key. */
    private fun puttyMac(
        v3: Boolean,
        passphrase: String?,
        vararg fields: ByteArray,
    ): ByteArray {
        // JCE rejects an empty HMAC key; a zero-filled block is equivalent.
        val key = if (v3) ByteArray(64) else MessageDigest.getInstance("SHA-1")
            .digest(("putty-private-key-file-mac-key" + passphrase.orEmpty()).encodeToByteArray())
        return Mac.getInstance(if (v3) "HmacSHA256" else "HmacSHA1").run {
            init(SecretKeySpec(key, algorithm))
            doFinal(encodeSshWire(*fields))
        }
    }

    private fun encodeSshWire(vararg values: ByteArray): ByteArray =
        ByteArrayOutputStream().use { output ->
            values.forEach { value ->
                output.write(
                    byteArrayOf(
                        (value.size ushr 24).toByte(),
                        (value.size ushr 16).toByte(),
                        (value.size ushr 8).toByte(),
                        value.size.toByte(),
                    ),
                )
                output.write(value)
            }
            output.toByteArray()
        }

    private fun BigInteger.encodeMpint(): ByteArray = toByteArray()

    private companion object {
        private val PKCS8_RSA = """
            -----BEGIN PRIVATE KEY-----
            MIICdwIBADANBgkqhkiG9w0BAQEFAASCAmEwggJdAgEAAoGBAKbYgn2BYOQ9OVDf
            s01QHTNrmYKxDxuL77x/ISrDvCXxk0GHeq1Nycv6b41l9CNQLQFeJzs9wwtWbgDc
            gPYgBlAz5rF+r1oviG5Z6ubi5rq2923iBAqgvX7wkWZ0W8XDmlZb81ke2QimttV/
            sq1itTbtaYyFeu43TvVTOouzDTxzAgMBAAECgYAdDtw7K4tKdPdEhJFfx7IuQHEt
            99RfwdFxDNsj7Y8ZNKem5AeTo1af9e/zumv4soAEGvfOM4WCtfzWnZDATPeMPE1f
            Ns55nOG68ZcJfkahy4Q7ifkSEO9dEMXi6G269VXkWxC/+xM5HQ82jWcQuIADyTc1
            gPGtoHzervC2yYSu0QJBANhYyerybBF7j12Mhc0ol42K4tRjE7cIsj+/Hbv2AMqU
            qu3rvu2uvV7slmqb8NqkRYbnXW3DdxbreBD6rG2CTDUCQQDFbRR5o1ol3sMCmrAY
            BxLUmTKAIrDNDiez8KjXmpSAySoKSZBT0BT/NCm3b4GN1hV7nSv+evwrUpjCsGzK
            d2sHAkEAt73Q34W8WqzB+gWarb9H16KZOyBaYh00pgc+zaAE1AinkyGhKmQ52SC+
            LxT53feeRRDCvLJBtmmNs33ya5858QJAQwt4GJbQ1mt/7jJ5+q7sRiaAb+NYB0r3
            ULQ5on5sUBAApt20lcHkX4ZnZFQJuxEo2oHVnuZFHLFAD126lEdZoQJBAIz1tsK1
            8Z6yC9mWEFq+VZq+7yIK8mUBsZ1/lAyUVASQAGZmDzgXLc1QUIP5FcK5q1vg6j0/
            9Y8huNiILinSEsk=
            -----END PRIVATE KEY-----
        """.trimIndent()

        // Generated for this test with
        // `openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:secp256k1`.
        private val PKCS8_ECDSA_SECP256K1 = """
            -----BEGIN PRIVATE KEY-----
            MIGEAgEAMBAGByqGSM49AgEGBSuBBAAKBG0wawIBAQQgPhxnupHAMDkoMHetXJIh
            k6ib2ePYQzHui3V5b36Hd9ehRANCAATqdhbxfrtf5SIy4ZaycznfaYTjW6A1Mcde
            gQPzw4w2SWMWKAx80C73UB6Y5iQd2j+sTjPGMLgRUDE1xfWYe5fm
            -----END PRIVATE KEY-----
        """.trimIndent()
    }
}
