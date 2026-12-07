package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.KeyPair
import kotlin.test.Test
import kotlin.test.assertEquals

class KeyCertificateExportImplTest {
    @Test
    fun `a certificate is named after the key it certifies`() {
        val cases = listOf(
            "ssh-ed25519-cert-v01@openssh.com AAAA user@example.com" to "id_ed25519",
            "ssh-rsa-cert-v01@openssh.com AAAA" to "id_rsa",
            "ecdsa-sha2-nistp256-cert-v01@openssh.com AAAA" to "id_ecdsa-sha2-nistp256",
            // OpenSSH names this certificate type without the -cert-v01 suffix.
            "ssh-mldsa44-ed25519-cert AAAA" to "id_mldsa44_ed25519",
            "sk-ssh-ed25519@openssh.com-cert-v01@openssh.com AAAA" to "id_key",
            "" to "id_key",
        )
        for ((certificate, expected) in cases) {
            assertEquals(expected, sshCertificateFileName(certificate), certificate)
        }
    }

    @Test
    fun `a certificate is named like the key pair export of its key`() {
        assertEquals(
            sshKeyFileName(KeyPair.Type.MLDSA44_ED25519),
            sshCertificateFileName("ssh-mldsa44-ed25519-cert AAAA"),
        )
        assertEquals("id_ed25519", sshKeyFileName(KeyPair.Type.ED25519))
        assertEquals("id_rsa", sshKeyFileName(KeyPair.Type.RSA))
    }
}
