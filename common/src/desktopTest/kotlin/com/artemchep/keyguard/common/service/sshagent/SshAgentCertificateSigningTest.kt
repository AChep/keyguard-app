package com.artemchep.keyguard.common.service.sshagent

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.crypto.NativeSshCertificateParser
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** Signs through the native library, with the native certificate parser. */
class SshAgentCertificateSigningTest {
    @Test
    fun `a certificate request is signed by the key it certifies`() = runTest {
        var approvedCipher: String? = null
        val processor = certificateTestProcessor(
            unlockedVaultSession(certifiedSecret(TEST_ED25519_USER_CERTIFICATE)),
            parser = NativeSshCertificateParser,
            onApprovalRequest = { approvedCipher = it.cipherId; true },
        )

        // The Android bridge sends the blob without the comment of the line.
        val credential = TEST_ED25519_USER_CERTIFICATE.substringBeforeLast(' ')
        val result = processor.signData(certificateSignRequest(credential))

        val success = assertIs<SshAgentRequestProcessor.SignDataResult.Success>(result)
        assertEquals("ssh-ed25519", success.response.algorithm)
        assertEquals(64, success.response.signature.size)
        assertEquals("certified", approvedCipher)
    }

    @Test
    fun `an ECDSA certificate request is signed by the key it certifies`() = runTest {
        val processor = certificateTestProcessor(
            unlockedVaultSession(
                createSecret(
                    id = "certified",
                    name = "Certified",
                    accountId = "account",
                    type = DSecret.Type.SshKey,
                    sshKey = DSecret.SshKey(
                        privateKey = ECDSA_P384_PRIVATE_KEY,
                        publicKey = ECDSA_P384_PUBLIC_KEY,
                        fingerprint = "SHA256:KQqjMHRjbX8ukfNQu7RgQ6D8nhTP5LzoL2m640Q3PUo",
                        certificate = ECDSA_P384_USER_CERTIFICATE,
                    ),
                ),
            ),
            parser = NativeSshCertificateParser,
        )

        assertEquals(
            listOf("ecdsa-sha2-nistp384-cert-v01@openssh.com", "ecdsa-sha2-nistp384"),
            processor.listedKeys().map { it.keyType },
        )
        val request = certificateSignRequest(ECDSA_P384_USER_CERTIFICATE.substringBeforeLast(' '))
        val result = processor.signData(request)

        val success = assertIs<SshAgentRequestProcessor.SignDataResult.Success>(result)
        val curve = TestEcdsaCurve.P384
        assertEquals(curve.algorithm, success.response.algorithm)
        assertTrue(
            verifyEcdsaSshSignature(
                curve = curve,
                publicKey = toJcaEcPublicKey(curve, ECDSA_P384_PUBLIC_KEY),
                data = request.data,
                signature = success.response.signature,
            ),
        )
    }

    @Test
    fun `discovery leaves out a certificate of another key`() = runTest {
        val other = generateRsaSshKeyPair()
        val secret = certifiedSecret(TEST_ED25519_USER_CERTIFICATE).let {
            it.copy(
                sshKey = it.sshKey?.copy(
                    privateKey = other.privateKeyPem,
                    publicKey = other.publicKeyOpenSsh,
                ),
            )
        }
        val processor = certificateTestProcessor(
            unlockedVaultSession(secret),
            parser = NativeSshCertificateParser,
        )

        assertEquals(listOf(other.publicKeyOpenSsh), processor.listedKeys().map { it.publicKey })
        val result = processor.signData(certificateSignRequest(TEST_ED25519_USER_CERTIFICATE))
        assertIs<SshAgentRequestProcessor.SignDataResult.KeyNotFound>(result)
    }

    @Test
    fun `unlocked discovery offers the certificate of any cipher of its key`() = runTest {
        var approvedCipher: String? = null
        val processor = certificateTestProcessor(
            unlockedVaultSession(
                certifiedSecret(certificate = null, id = "plain", name = "Plain"),
                certifiedSecret(TEST_ED25519_USER_CERTIFICATE),
            ),
            parser = NativeSshCertificateParser,
            onApprovalRequest = { approvedCipher = it.cipherId; true },
        )

        assertEquals(
            listOf(
                TEST_ED25519_USER_CERTIFICATE to "Certified",
                TEST_ED25519_PUBLIC_KEY to "Plain",
            ),
            processor.listedKeys().map { it.publicKey to it.name },
        )
        val result = processor.signData(certificateSignRequest(TEST_ED25519_USER_CERTIFICATE))
        assertIs<SshAgentRequestProcessor.SignDataResult.Success>(result)
        assertEquals("certified", approvedCipher)
    }

    /**
     * Generated with OpenSSH_10.6p1 for this test:
     *
     * ```text
     * ssh-keygen -q -t ecdsa -b 384 -N '' -C keyguard-ecdsa-p384-user -f user
     * ssh-keygen -q -t ed25519 -N '' -C keyguard-ca -f ca
     * ssh-keygen -q -s ca -I keyguard-ecdsa-p384-user -n test-user -z 384 user.pub
     * ```
     *
     * The constants are `user`, `user.pub` and `user-cert.pub`, a user
     * certificate that never expires.
     */
    private companion object {
        val ECDSA_P384_PRIVATE_KEY = """
            -----BEGIN OPENSSH PRIVATE KEY-----
            b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAiAAAABNlY2RzYS
            1zaGEyLW5pc3RwMzg0AAAACG5pc3RwMzg0AAAAYQRYkttJxvhDvcAO/ZItOzk7KlDOUizJ
            pkUShiQqOorSrwz85651Q3axUc8cGPC29oNp7gGR1yXthjYngecVjdgPkwxlr+GbO3wk7W
            rGF0W1K+3wWwG1lOvK71V4O/cvFTwAAADgsrqgtLK6oLQAAAATZWNkc2Etc2hhMi1uaXN0
            cDM4NAAAAAhuaXN0cDM4NAAAAGEEWJLbScb4Q73ADv2SLTs5OypQzlIsyaZFEoYkKjqK0q
            8M/OeudUN2sVHPHBjwtvaDae4Bkdcl7YY2J4HnFY3YD5MMZa/hmzt8JO1qxhdFtSvt8FsB
            tZTryu9VeDv3LxU8AAAAMFWvzHvPE855Ip+GSS1G1jipedSwn0v5YMsAz66AvRxlpNmSur
            LVYLzkl10qbItW9gAAABhrZXlndWFyZC1lY2RzYS1wMzg0LXVzZXI=
            -----END OPENSSH PRIVATE KEY-----
        """.trimIndent() + "\n"

        const val ECDSA_P384_PUBLIC_KEY =
            "ecdsa-sha2-nistp384 AAAAE2VjZHNhLXNoYTItbmlzdHAzODQAAAAIbmlzdHAzODQAAABhBFiS20nG+EO9wA79ki07OTsq" +
                "UM5SLMmmRRKGJCo6itKvDPznrnVDdrFRzxwY8Lb2g2nuAZHXJe2GNieB5xWN2A+TDGWv4Zs7fCTtasYXRbUr7fBbAbWU68rv" +
                "VXg79y8VPA== keyguard-ecdsa-p384-user"

        const val ECDSA_P384_USER_CERTIFICATE =
            "ecdsa-sha2-nistp384-cert-v01@openssh.com AAAAKGVjZHNhLXNoYTItbmlzdHAzODQtY2VydC12MDFAb3BlbnNzaC5" +
                "jb20AAAAg3k2pLqfdwPhEI9EPRC96pk3AXd+Fh2ToRJ/IXX7M4GAAAAAIbmlzdHAzODQAAABhBFiS20nG+EO9wA79ki07OTs" +
                "qUM5SLMmmRRKGJCo6itKvDPznrnVDdrFRzxwY8Lb2g2nuAZHXJe2GNieB5xWN2A+TDGWv4Zs7fCTtasYXRbUr7fBbAbWU68r" +
                "vVXg79y8VPAAAAAAAAAGAAAAAAQAAABhrZXlndWFyZC1lY2RzYS1wMzg0LXVzZXIAAAANAAAACXRlc3QtdXNlcgAAAAAAAAA" +
                "A//////////8AAAAAAAAAggAAABVwZXJtaXQtWDExLWZvcndhcmRpbmcAAAAAAAAAF3Blcm1pdC1hZ2VudC1mb3J3YXJkaW5" +
                "nAAAAAAAAABZwZXJtaXQtcG9ydC1mb3J3YXJkaW5nAAAAAAAAAApwZXJtaXQtcHR5AAAAAAAAAA5wZXJtaXQtdXNlci1yYwA" +
                "AAAAAAAAAAAAAMwAAAAtzc2gtZWQyNTUxOQAAACAigSc/OcrF8kdTJrSdesLx2YMibJMXSZVV2cdEpfL65gAAAFMAAAALc3N" +
                "oLWVkMjU1MTkAAABAw3BIgBNVRrgvOEIxK6RLi8TrrHi5JQei7CKZiU86sZ5XriWnQGuLXuw4wByPBj86LQU6iIQYM692KIv" +
                "768hvDQ== keyguard-ecdsa-p384-user"
    }
}
