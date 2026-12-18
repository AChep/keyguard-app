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
    fun `imports unencrypted OpenSSH Ed25519 private key`() {
        assertImported(
            request = SshKeyImportRequest(
                content = OPENSSH_ED25519,
                fileName = "id_ed25519",
                passphrase = null,
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.ED25519,
        )
    }

    @Test
    fun `imports unencrypted PEM PKCS1 RSA private key`() {
        assertImported(
            request = SshKeyImportRequest(
                content = PEM_PKCS1_RSA,
                fileName = "id_rsa",
                passphrase = null,
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.RSA,
        )
    }

    @Test
    fun `imports unencrypted PKCS8 RSA private key`() {
        assertImported(
            request = SshKeyImportRequest(
                content = PKCS8_RSA,
                fileName = "id_rsa.pk8",
                passphrase = null,
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.RSA,
        )
    }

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
    fun `encrypted OpenSSH key requests a passphrase first`() {
        assertEquals(
            SshKeyImportResult.NeedsPassphrase("OpenSSH"),
            service.`import`(
                SshKeyImportRequest(
                    content = OPENSSH_ED25519_ENCRYPTED,
                    fileName = "id_ed25519",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `encrypted OpenSSH key imports with correct passphrase`() {
        assertImported(
            request = SshKeyImportRequest(
                content = OPENSSH_ED25519_ENCRYPTED,
                fileName = "id_ed25519",
                passphrase = "foobar",
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.ED25519,
        )
    }

    @Test
    fun `encrypted OpenSSH key rejects wrong passphrase`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.InvalidPassphrase),
            service.`import`(
                SshKeyImportRequest(
                    content = OPENSSH_ED25519_ENCRYPTED,
                    fileName = "id_ed25519",
                    passphrase = "incorrect",
                ),
            ),
        )
    }

    @Test
    fun `encrypted PEM key requests a passphrase first`() {
        assertEquals(
            SshKeyImportResult.NeedsPassphrase("PEM"),
            service.`import`(
                SshKeyImportRequest(
                    content = PEM_PKCS1_RSA_ENCRYPTED,
                    fileName = "id_rsa",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `encrypted PEM key imports with correct passphrase`() {
        assertImported(
            request = SshKeyImportRequest(
                content = PEM_PKCS1_RSA_ENCRYPTED,
                fileName = "id_rsa",
                passphrase = "passphrase",
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.RSA,
        )
    }

    @Test
    fun `encrypted PEM key rejects wrong passphrase`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.InvalidPassphrase),
            service.`import`(
                SshKeyImportRequest(
                    content = PEM_PKCS1_RSA_ENCRYPTED,
                    fileName = "id_rsa",
                    passphrase = "incorrect",
                ),
            ),
        )
    }

    @Test
    fun `imports unencrypted PuTTY Ed25519 private key`() {
        assertImported(
            request = SshKeyImportRequest(
                content = PUTTY_ED25519,
                fileName = "id_ed25519.ppk",
                passphrase = null,
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.ED25519,
        )
    }

    @Test
    fun `imports unencrypted PuTTY RSA private key`() {
        assertImported(
            request = SshKeyImportRequest(
                content = toPuTTYRsaPrivateKey(generateRsaKeyPair()),
                fileName = "id_rsa.ppk",
                passphrase = null,
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.RSA,
        )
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
    fun `encrypted PuTTY key requests a passphrase first`() {
        assertEquals(
            SshKeyImportResult.NeedsPassphrase("PuTTY"),
            service.`import`(
                SshKeyImportRequest(
                    content = PUTTY_ED25519_ENCRYPTED,
                    fileName = "id_ed25519.ppk",
                    passphrase = null,
                ),
            ),
        )
    }

    @Test
    fun `encrypted PuTTY key imports with correct passphrase`() {
        assertImported(
            request = SshKeyImportRequest(
                content = PUTTY_ED25519_ENCRYPTED,
                fileName = "id_ed25519.ppk",
                passphrase = "123456",
            ),
            type = com.artemchep.keyguard.common.model.KeyPair.Type.ED25519,
        )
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
    fun `encrypted PuTTY key rejects wrong passphrase`() {
        assertEquals(
            SshKeyImportResult.Error(SshKeyImportError.InvalidPassphrase),
            service.`import`(
                SshKeyImportRequest(
                    content = PUTTY_ED25519_ENCRYPTED,
                    fileName = "id_ed25519.ppk",
                    passphrase = "incorrect",
                ),
            ),
        )
    }

    @Test
    fun `imports unencrypted PKCS8 ECDSA private key`() {
        val result = service.`import`(
            SshKeyImportRequest(
                content = PKCS8_ECDSA,
                fileName = "id_ecdsa",
                passphrase = null,
            ),
        )
        val keyPair = assertIs<SshKeyImportResult.Success>(result).keyPair

        assertEquals(com.artemchep.keyguard.common.model.KeyPair.Type.ECDSA_P256, keyPair.type)
        // From `ssh-keygen -y` and `ssh-keygen -l -E sha256`.
        assertEquals(
            "ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABBBP/AtGkvjPGbffNU6RNgCPND+hPNQu+" +
                "FCDT9e2wJymncUQXeCycklld70oQ3GvmlDdB7FnRBxRIT/NaPHnOEJ58=",
            keyPair.publicKey.ssh,
        )
        assertEquals("SHA256:1dKkUBasRBrIflnlDUr6QrwhlLh451H1er6i3S85Obg", keyPair.publicKey.fingerprint)
        assertTrue(keyPair.privateKey.ssh.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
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
    fun `application adapter enforces the resource limit before trimming`() {
        val failure = assertFailsWith<NativeCryptoException> {
            service.`import`(
                SshKeyImportRequest(
                    content = " ".repeat(1024 * 1024 + 1),
                ),
            )
        }

        assertEquals("ssh_private_key_import", failure.operation)
        assertEquals(NativeCryptoErrorCode.RESOURCE_LIMIT, failure.code)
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

    private fun assertImported(
        request: SshKeyImportRequest,
        type: com.artemchep.keyguard.common.model.KeyPair.Type,
    ) {
        val result = service.`import`(request)
        val success = assertIs<SshKeyImportResult.Success>(result)
        assertEquals(type, success.keyPair.type)
        assertTrue(success.keyPair.publicKey.ssh.startsWith("${type.sshAlgorithm} "))
        assertTrue(success.keyPair.publicKey.fingerprint.startsWith("SHA256:"))
        assertTrue(success.keyPair.privateKey.ssh.contains("PRIVATE KEY"))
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
        private val OPENSSH_ED25519 = """
            -----BEGIN OPENSSH PRIVATE KEY-----
            b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtzc2gtZW
            QyNTUxOQAAACAwHSYkZJATPMgvLHkxKAJ9j38Gyyq5HGoWdMcT6FiAiQAAAJDimgR84poE
            fAAAAAtzc2gtZWQyNTUxOQAAACAwHSYkZJATPMgvLHkxKAJ9j38Gyyq5HGoWdMcT6FiAiQ
            AAAECmsckQycWnfGQK6XtQpaMGODbAkMQOdJNK6XJSipB7dDAdJiRkkBM8yC8seTEoAn2P
            fwbLKrkcahZ0xxPoWICJAAAACXJvb3RAc3NoagECAwQ=
            -----END OPENSSH PRIVATE KEY-----
        """.trimIndent()

        private val OPENSSH_ED25519_ENCRYPTED = """
            -----BEGIN OPENSSH PRIVATE KEY-----
            b3BlbnNzaC1rZXktdjEAAAAACmFlczI1Ni1jYmMAAAAGYmNyeXB0AAAAGAAAABBLQVXV9f
            Wpw8AL9RTpAr//AAAAEAAAAAEAAAAzAAAAC3NzaC1lZDI1NTE5AAAAIJ8ww4hJG/gHJYdk
            jTTBDF1GNz+228nuWprPV+NbQauAAAAAoGHEO7x3fSRBohvrIR52U4XD3uqRnhrPYm01k1
            f4HHNNv46m92Zw6JKIB9Trrvp0sdMI8MVb79bN45rbn6mvpABtWl6T5TOTyMnKzDfAOx9c
            FTaasWFmgtgkXOsu5pLrYBAQgCHWbzjjz6KoV1DmD4SAn9Ojf9Oh+YdAEKZcsvklgpu+Kj
            nzN/DR0jt7Nzep2kNCLAS24QEkvQeATVSDiL8=
            -----END OPENSSH PRIVATE KEY-----
        """.trimIndent()

        private val PEM_PKCS1_RSA = """
            -----BEGIN RSA PRIVATE KEY-----
            MIICXQIBAAKBgQCm2IJ9gWDkPTlQ37NNUB0za5mCsQ8bi++8fyEqw7wl8ZNBh3qt
            TcnL+m+NZfQjUC0BXic7PcMLVm4A3ID2IAZQM+axfq9aL4huWerm4ua6tvdt4gQK
            oL1+8JFmdFvFw5pWW/NZHtkIprbVf7KtYrU27WmMhXruN071UzqLsw08cwIDAQAB
            AoGAHQ7cOyuLSnT3RISRX8eyLkBxLffUX8HRcQzbI+2PGTSnpuQHk6NWn/Xv87pr
            +LKABBr3zjOFgrX81p2QwEz3jDxNXzbOeZzhuvGXCX5GocuEO4n5EhDvXRDF4uht
            uvVV5FsQv/sTOR0PNo1nELiAA8k3NYDxraB83q7wtsmErtECQQDYWMnq8mwRe49d
            jIXNKJeNiuLUYxO3CLI/vx279gDKlKrt677trr1e7JZqm/DapEWG511tw3cW63gQ
            +qxtgkw1AkEAxW0UeaNaJd7DApqwGAcS1JkygCKwzQ4ns/Co15qUgMkqCkmQU9AU
            /zQpt2+BjdYVe50r/nr8K1KYwrBsyndrBwJBALe90N+FvFqswfoFmq2/R9eimTsg
            WmIdNKYHPs2gBNQIp5MhoSpkOdkgvi8U+d33nkUQwryyQbZpjbN98mufOfECQEML
            eBiW0NZrf+4yefqu7EYmgG/jWAdK91C0OaJ+bFAQAKbdtJXB5F+GZ2RUCbsRKNqB
            1Z7mRRyxQA9dupRHWaECQQCM9bbCtfGesgvZlhBavlWavu8iCvJlAbGdf5QMlFQE
            kABmZg84Fy3NUFCD+RXCuatb4Oo9P/WPIbjYiC4p0hLJ
            -----END RSA PRIVATE KEY-----
        """.trimIndent()

        private val PEM_PKCS1_RSA_ENCRYPTED = """
            -----BEGIN RSA PRIVATE KEY-----
            Proc-Type: 4,ENCRYPTED
            DEK-Info: AES-128-CBC,AE7ED92A1A2D5FB584B537DAB45A62E5

            J/o72rIJRjtdVzgu862AH79AXyZaSakgRh9SbzGQ00msDss6jKY6GxHhaZFutilO
            BX0bc3sOx+8XWlqnNpMiWy6ImorTMH6gr95SotrUQ3LuZ3rVW4u4FI+VQ/Jc7Dm9
            LkLj7N7hHGfsVw6SsywKtfYdnAu/ySg5hlngVDB+pTKNDon1Fzs8vYI4n0ou1OAM
            G/XjqMEbcQdqhhbdlLmmTElNRzIJE6Ojrx5swXmeVj31teH4oXKLiOVKNJQg37A+
            CN51VN8GNalqPBXeZ/DcguB18M/CMb8YTlk3V3XaOwgLLc1vXpDBz2rtkaluhcD+
            GzmquGZbcX9saP89Gq2HWzWzIMCuMFGHGSJlZvNp805PCVX0nF+iIqcwIArNRetA
            gAWxBIm6Y9f5Kp4kQE2UNFsaLKrQlKQHIPAwdQFBmIyQulYJ1qMJeCQvCTB8jPkk
            yrl2diiaK/TxexRaKgxeuML8jcSjfY8dYsaSda7gt8i/zCn+rSjc4CfOGSlCnSwl
            DDh3i9Yv0enZ+oHzRjYjwUFXxfQBg8MFSoth4YkPV2oMn+pKXyaIqe4AcFmlyYX7
            q3Vw+w86QA4gTX9d82nwW+svpiab1KqvnH78YJf4qYkcla54VbeuXApODE7INe9a
            +Hd9g3cQTnrJ7M5TiZViT/LPtRQHz6y9mckHHS0HsLZjHGrhrvlZHYPvdlE3AwJ8
            O6wGA7Ni51D1TjMPcTukb/H8VW+JhF4oUswVTjNkYE1C467GeT6q4H2oQ/Z9cIyR
            8IiI8jh4etL8QGyh3oFwQJ+j3i22zThyGylc58tyg6DbWF3modeOwd2p07tfuKH0
            M8ojQM9uo2SLZ5aOS65UzmawGXKQD7JjiuhQBupQrlb1w3tp1BNc0bSdcsckhGHK
            VZjCZNPTBbeoofsZf3xfUlxOG9HnWtJZ1ra8jlyQLTAD7VR+rjhZFSnRkY0POMg6
            iQFbJ4mM3i79Ut2MNz2kbYkL6uhHL0SDM1GABKWHxzhZ8+gb+ET6kraGJbxf5OTa
            JbVH5HmAkOaoLk8vnvhTG32gvEAF9ZDYQBiUq6g8jdbSVwh7XooIeJtU3zjiuzSv
            KRc1AbU/GDI6N5HZCQ0T7wr53dyEsUMdLRsVHrEN5wJrZFfV2hFi/zzgkTAcgYqf
            fHwjunoy8q2YyLKljR2WZpr5DJ+nFMsNedrhJSmr7N9wYMAWc5HO6ZmXOHVgkjlR
            ELUZDWHT7JImCpsqyBb1oAbPvX5Ehk6ONhwcAH0HW3XJ1B160wXkqwmS60fZVSgp
            Pyx1pzmAUP2yuc/gZqKo32jLbsh53ASScLgnhbjhwFgdK5dybUrK4traFOf9wabJ
            qBKqiJK8v6IAsZ6v0mCOSyS+uBat5+xOQlwuoKySNpbZRwHiQ3XdO+SsqrFMPDkc
            ZhJwE+Tw7tufE49IDaOG2CPLTj4MP+9jtl+GYe65xzvYS5CYMROUeA9lmzNxoDR5
            EqC8Dy/+T+mVZ+qD+w3kko9ShHEMf4NBWcrnv/bl3bia8KaiaXM3647H5P25il+E
            I9OzXdKPX937ozPzdb4jebRZZEHlviIm5bZLrIpqgtZIxTsQ8CY1gedL8nyX7EWX
            -----END RSA PRIVATE KEY-----
        """.trimIndent()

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

        private val PKCS8_ECDSA = """
            -----BEGIN PRIVATE KEY-----
            MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgSO8998+yUgpmRqyc
            qJZdKVyBBPyJafnyrkXpW4QF52+hRANCAAT/wLRpL4zxm33zVOkTYAjzQ/oTzULv
            hQg0/XtsCcpp3FEF3gsnJJZXe9KENxr5pQ3QexZ0QcUSE/zWjx5zhCef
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

        private val PUTTY_ED25519 = """
            PuTTY-User-Key-File-2: ssh-ed25519
            Encryption: none
            Comment: root@sshj
            Public-Lines: 2
            AAAAC3NzaC1lZDI1NTE5AAAAIDAdJiRkkBM8yC8seTEoAn2PfwbLKrkcahZ0xxPo
            WICJ
            Private-Lines: 1
            AAAAIKaxyRDJxad8ZArpe1ClowY4NsCQxA50k0rpclKKkHt0
            Private-MAC: 388f807649f181243015cad9650633ec28b25208
        """.trimIndent()

        private val PUTTY_ED25519_ENCRYPTED = """
            PuTTY-User-Key-File-2: ssh-ed25519
            Encryption: aes256-cbc
            Comment: root@sshj
            Public-Lines: 2
            AAAAC3NzaC1lZDI1NTE5AAAAIDAdJiRkkBM8yC8seTEoAn2PfwbLKrkcahZ0xxPo
            WICJ
            Private-Lines: 1
            XFJyRzRt5NjuCVhDEyb50sI+gRn8FB65hh0U8uhGvP3VBl4haChinQasOTBYa4pj
            Private-MAC: 80f50e1a7075567980742644460edffeb67ca829
        """.trimIndent()
    }
}
