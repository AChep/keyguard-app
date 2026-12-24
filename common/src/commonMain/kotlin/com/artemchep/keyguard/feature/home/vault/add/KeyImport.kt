package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.gpgKey
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportError
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportRequest
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportResult
import com.artemchep.keyguard.common.service.crypto.SshKeyImportError
import com.artemchep.keyguard.common.service.crypto.SshKeyImportRequest
import com.artemchep.keyguard.common.service.crypto.SshKeyImportResult
import com.artemchep.keyguard.common.service.crypto.isSshCertificateFile
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*

/** Owns the file bytes until [block], including any passphrase prompt/retry, has completed. */
private suspend fun withKeyFileBytes(
    info: FilePickerResult,
    readBytes: suspend (String) -> ByteArray,
    onReadError: suspend () -> Unit,
    block: suspend (ByteArray) -> Unit,
) {
    val content = runCatchingNonFatal {
        readBytes(info.uri.toString())
    }.getOrElse {
        onReadError()
        return
    }
    content.useAndClear { block(it) }
}

internal suspend fun handleGpgKeyFileImport(
    info: FilePickerResult,
    readBytes: suspend (String) -> ByteArray,
    importGpgKey: suspend (GpgKeyImportRequest) -> GpgKeyImportResult,
    onSuccess: suspend (GeneratedGpgKey) -> Unit,
    onNeedsPassphrase: suspend (GpgKeyImportResult.NeedsPassphrase, String?, ByteArray) -> Unit,
    onImportError: suspend (GpgKeyImportError) -> Unit,
    onReadError: suspend () -> Unit,
) = withKeyFileBytes(info, readBytes, onReadError) { content ->
    when (
        val result = importGpgKey(
            GpgKeyImportRequest(
                content = content,
                fileName = info.name,
            ),
        )
    ) {
        is GpgKeyImportResult.Success -> {
            onSuccess(result.gpgKey)
        }

        is GpgKeyImportResult.NeedsPassphrase -> {
            onNeedsPassphrase(result, info.name, content)
        }

        is GpgKeyImportResult.Error -> {
            onImportError(result.reason)
        }
    }
}

suspend fun TranslatorScope.createLocalizedSshKeyImportErrorToast(reason: SshKeyImportError): ToastMessage =
    when (reason) {
        SshKeyImportError.UnsupportedFormat -> createSshKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
            text = translate(Res.string.ssh_key_import_error_unsupported_format),
        )

        SshKeyImportError.UnsupportedAlgorithm -> createSshKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
            text = translate(Res.string.ssh_key_import_error_unsupported_algorithm),
        )

        SshKeyImportError.InvalidPassphrase -> createSshKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
            text = translate(Res.string.key_import_error_invalid_passphrase, translate(Res.string.protocol_ssh)),
        )

        SshKeyImportError.MalformedKey -> createSshKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
            text = translate(Res.string.key_import_error_malformed_key, translate(Res.string.protocol_ssh)),
        )
    }

suspend fun TranslatorScope.createLocalizedSshKeyImportReadErrorToast(): ToastMessage = createSshKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
    text = translate(Res.string.key_import_error_read),
)

suspend fun TranslatorScope.createLocalizedSshKeyImportPassphraseErrorToast(): ToastMessage = createSshKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_ssh)),
    text = translate(Res.string.key_import_error_passphrase_required, translate(Res.string.protocol_ssh)),
)

private fun createSshKeyImportToast(
    title: String = "Failed to import SSH key",
    text: String,
): ToastMessage = ToastMessage(
    type = ToastMessage.Type.ERROR,
    title = title,
    text = text,
)

internal suspend fun handleSshKeyFileImport(
    info: FilePickerResult,
    readBytes: suspend (String) -> ByteArray,
    importSshKey: suspend (SshKeyImportRequest) -> SshKeyImportResult,
    onSuccess: suspend (KeyPair) -> Unit,
    onNeedsPassphrase: suspend (SshKeyImportResult.NeedsPassphrase, String?, ByteArray) -> Unit,
    onImportError: suspend (SshKeyImportError) -> Unit,
    onReadError: suspend () -> Unit,
    onCertificate: suspend (String) -> Unit,
) = withKeyFileBytes(info, readBytes, onReadError) { content ->
    if (isSshCertificateFile(content)) {
        // A certificate is public, so its text needs no clearing.
        onCertificate(content.decodeToString().trim())
        return@withKeyFileBytes
    }
    when (
        val result = importSshKey(
            SshKeyImportRequest(
                content = content,
                fileName = info.name,
                passphrase = null,
            ),
        )
    ) {
        is SshKeyImportResult.Success -> {
            onSuccess(result.keyPair)
        }

        is SshKeyImportResult.NeedsPassphrase -> {
            onNeedsPassphrase(result, info.name, content)
        }

        is SshKeyImportResult.Error -> {
            onImportError(result.reason)
        }
    }
}

internal fun KeyPair.toSshKeyValue() = SshKeyValue(
    privateKey = privateKey.ssh,
    publicKey = publicKey.ssh,
    fingerprint = publicKey.fingerprint,
)
