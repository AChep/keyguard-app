package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.service.crypto.SSH_CERTIFICATE_FILE_SUFFIX
import com.artemchep.keyguard.common.service.crypto.sshCertificateKeyAlgorithm
import com.artemchep.keyguard.common.service.dirs.DirsService
import com.artemchep.keyguard.common.service.sshagent.extractSshKeyType
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.KeyCertificateExport
import com.artemchep.keyguard.util.io.writeText
import kotlin.time.Clock

class KeyCertificateExportImpl(
    private val dirsService: DirsService,
    private val dateFormatter: DateFormatter,
) : KeyCertificateExport {
    override fun invoke(
        certificate: String,
    ): IO<String?> = ioEffect {
        val filePrefix = sshCertificateFileName(certificate)
        val fileName = kotlin.run {
            val now = Clock.System.now()
            val dt = dateFormatter.formatDateTimeMachine(now)
            "${filePrefix}_$dt$SSH_CERTIFICATE_FILE_SUFFIX"
        }
        dirsService.saveToDownloads(fileName) { os ->
            os.writeText(certificate.trim() + "\n")
        }.bind()
    }
}

/**
 * The file name of the key that the [certificate] certifies, without the
 * `-cert.pub` suffix: `ssh-ed25519-cert-v01@openssh.com` → `id_ed25519`.
 */
internal fun sshCertificateFileName(certificate: String): String {
    val keyAlgorithm = extractSshKeyType(certificate)
        ?.let { algorithm -> sshCertificateKeyAlgorithm(algorithm) ?: algorithm }
    val keyPairType = KeyPair.Type.entries
        .firstOrNull { type -> keyAlgorithm == "ssh-${type.key}" }
    if (keyPairType != null) {
        return sshKeyFileName(keyPairType)
    }
    val keyType = keyAlgorithm
        ?.removePrefix("ssh-")
        ?.takeIf { it.isNotEmpty() && it.all { char -> char.isLetterOrDigit() || char == '-' } }
        ?: "key"
    return "id_$keyType"
}
