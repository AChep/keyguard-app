package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.outlined.Key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.service.crypto.SshCertificate
import com.artemchep.keyguard.common.service.crypto.problemAt
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.generator.sshkey.SshKeyActions
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.util.formatSshCertificateProblem
import com.artemchep.keyguard.feature.home.vault.util.formatSshCertificateTime
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FingerprintPlaneta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** The SSH key of [cipher]: its keys, fingerprint, type and certificate. */
internal fun RememberStateFlowScope.cipherSshKeyItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val services = context.services
    val display = context.display
    val secrecy = context.secrecy
    val sshKey = cipher.sshKey ?: return@flow
    val keyPair = kotlin.run {
        if (sshKey.publicKey == null ||
            sshKey.privateKey == null
        ) {
            return@run null
        }

        ioEffect(Dispatchers.Default) {
            val gen = services.keyPairGenerator.parse(
                privateKey = sshKey.privateKey,
                publicKey = sshKey.publicKey,
            )
            services.keyPairGenerator.populate(gen)
        }
            .attempt()
            .bind()
            .getOrNull()
    }
    if (sshKey.publicKey != null) {
        val publicKeyItem = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("sshKey.publicKey"),
            accountId = context.account.id,
            title = translate(Res.string.public_key),
            value = sshKey.publicKey,
            shortcut = display.shortcut(
                KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                ),
            ),
            maxLines = 4, // public key is too long to always show
            monospace = true,
            colorize = true,
            elevated = true,
            onBuildActions = {
                if (keyPair == null) {
                    return@create
                }
                val export = context.vault?.keyPublicExport
                    ?: return@create

                this += SshKeyActions.savePublicKey(
                    keyPair = keyPair,
                    publicKeyExport = export,
                )
            },
        )
        emit(publicKeyItem)
    }
    if (sshKey.fingerprint != null) {
        val fingerprintItem = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("sshKey.fingerprint"),
            accountId = context.account.id,
            trailing = {
                Box(
                    modifier = Modifier
                        .size(72.dp),
                ) {
                    FingerprintPlaneta(
                        fingerprint = sshKey.fingerprint,
                        modifier = Modifier
                            .wrapContentSize(unbounded = true)
                            .size(96.dp),
                    )
                }
            },
            title = translate(Res.string.fingerprint),
            value = sshKey.fingerprint,
            monospace = true,
            colorize = true,
            elevated = true,
        )
        emit(fingerprintItem)
    }
    if (sshKey.privateKey != null) {
        val privateKeyItem = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("sshKey.privateKey"),
            accountId = context.account.id,
            title = translate(Res.string.private_key),
            value = sshKey.privateKey,
            shortcut = display.shortcut(
                KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                    isShiftPressed = true,
                ),
            ),
            verify = secrecy.secretVerify(),
            // Private key might be too long to show if you
            // select a 4096-bit RSA. There's no point in
            // torturing the device rendering that string.
            maxLines = 24,
            monospace = true,
            colorize = true,
            elevated = true,
            visibility = secrecy.secretVisibility(),
            onBuildActions = {
                if (keyPair == null) {
                    return@create
                }
                val export = context.vault?.keyPrivateExport
                    ?: return@create

                this += SshKeyActions.savePrivateKey(
                    keyPair = keyPair,
                    privateKeyExport = export,
                )
            },
        )
        emit(privateKeyItem)
    }
    if (keyPair != null) {
        val keyLength = services.keyPairGenerator.getPrivateKeyLengthOrNull(keyPair)
        val rows = mutableListOf<VaultViewItem.Table.Row>()
        rows += VaultViewItem.Table.Row(
            title = translate(Res.string.key_type),
            value = keyPair.type.title,
        )
        if (keyLength != null) {
            rows += VaultViewItem.Table.Row(
                title = translate(Res.string.length),
                value = translate(Res.string.generator_key_length_item, keyLength),
            )
        }
        val typeItem = VaultViewItem.Table(
            id = display.id("sshKey.keyType"),
            elevation = 1.dp,
            rows = rows,
        )
        emit(typeItem)
    }
    val certificate = sshKey.certificate
    if (certificate != null) {
        val section = VaultViewItem.Section(
            id = display.id("sshKey.certificate.section"),
            text = translate(Res.string.ssh_certificate),
        )
        emit(section)

        val description = withContext(Dispatchers.Default) {
            services.sshCertificateParser.parse(
                certificate = certificate,
                publicKey = sshKey.publicKey,
            )
        }
        val problem = description.problemAt(
            epochSeconds = context.now.epochSeconds,
            hasPublicKey = !sshKey.publicKey.isNullOrBlank(),
        )
        if (problem != null) {
            val problemItem = VaultViewItem.Info(
                id = display.id("sshKey.certificate.problem"),
                name = translate(Res.string.ssh_certificate),
                message = formatSshCertificateProblem(
                    problem = problem,
                    dateFormatter = services.dateFormatter,
                ),
            )
            emit(problemItem)
        }
        val certificateItem = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("sshKey.certificate"),
            accountId = context.account.id,
            title = translate(Res.string.ssh_certificate),
            value = certificate,
            maxLines = 4, // a certificate is too long to always show
            monospace = true,
            colorize = true,
            elevated = true,
            onBuildActions = {
                val export = context.vault?.keyCertificateExport
                    ?: return@create

                this += SshKeyActions.saveCertificate(
                    certificate = certificate,
                    certificateExport = export,
                )
            },
        )
        emit(certificateItem)
        if (description != null) {
            val detailsItem = VaultViewItem.Table(
                id = display.id("sshKey.certificate.details"),
                elevation = 1.dp,
                rows = createSshCertificateRows(
                    certificate = description,
                    dateFormatter = services.dateFormatter,
                ),
            )
            emit(detailsItem)
        }
    }
}

private suspend fun TranslatorScope.createSshCertificateRows(
    certificate: SshCertificate,
    dateFormatter: DateFormatter,
): List<VaultViewItem.Table.Row> = buildList {
    if (certificate.principals.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.ssh_certificate_principals),
            value = certificate.principals.joinToString(separator = "\n"),
        )
    }
    // A certificate without a start is valid from the Unix epoch.
    if (certificate.validAfter > 0L) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.valid_from),
            value = formatSshCertificateTime(certificate.validAfter, dateFormatter),
        )
    }
    this += VaultViewItem.Table.Row(
        title = translate(Res.string.expires),
        value = if (certificate.validBefore == Long.MAX_VALUE) {
            translate(Res.string.expiration_date_never)
        } else {
            formatSshCertificateTime(certificate.validBefore, dateFormatter)
        },
    )
    if (certificate.keyId.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.key_id),
            value = certificate.keyId,
        )
    }
    this += VaultViewItem.Table.Row(
        title = translate(Res.string.ssh_certificate_serial),
        value = certificate.serial.toString(),
    )
    this += VaultViewItem.Table.Row(
        title = translate(Res.string.ssh_certificate_authority),
        value = certificate.caFingerprint,
    )
    if (certificate.criticalOptions.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.ssh_certificate_critical_options),
            value = certificate.criticalOptions.joinToString(separator = "\n") { it.format() },
        )
    }
    if (certificate.extensions.isNotEmpty()) {
        this += VaultViewItem.Table.Row(
            title = translate(Res.string.ssh_certificate_extensions),
            value = certificate.extensions.joinToString(separator = "\n") { it.format() },
        )
    }
}

// Formatted as `ssh-keygen -L` prints them.
private fun SshCertificate.Option.format() =
    if (value.isEmpty()) name else "$name $value"
