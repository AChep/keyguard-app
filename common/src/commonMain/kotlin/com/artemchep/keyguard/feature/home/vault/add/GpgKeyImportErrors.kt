package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportError
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportError
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.StringResource

suspend fun TranslatorScope.createLocalizedGpgKeyImportErrorToast(reason: GpgKeyImportError): ToastMessage =
    when (reason) {
        GpgKeyImportError.Empty -> createGpgKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
            text = translate(Res.string.gpg_key_import_error_empty),
        )

        GpgKeyImportError.UnsupportedFormat -> createGpgKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
            text = translate(Res.string.gpg_key_import_error_unsupported_format),
        )

        GpgKeyImportError.UnsupportedPlatform -> createGpgKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
            text = translate(Res.string.gpg_key_import_error_unsupported_platform),
        )

        GpgKeyImportError.InvalidPassphrase -> createGpgKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
            text = translate(Res.string.key_import_error_invalid_passphrase, translate(Res.string.protocol_gpg)),
        )

        GpgKeyImportError.MalformedKey -> createGpgKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
            text = translate(Res.string.key_import_error_malformed_key, translate(Res.string.protocol_gpg)),
        )

        GpgKeyImportError.MultipleKeys -> createGpgKeyImportToast(
            title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
            text = translate(Res.string.gpg_key_import_error_multiple_keys),
        )
    }

internal suspend fun TranslatorScope.createLocalizedGpgKeyEditorImportErrorToast(
    reason: GpgKeyEditorImportError,
): ToastMessage = createGpgKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
    text = translate(gpgKeyEditorImportFailureMessage(reason), translate(Res.string.protocol_gpg)),
)

/**
 * The user-facing explanation for one editor import failure.
 *
 * Kept apart from the toast so the mapping can be read, and tested, without a
 * translator.
 */
internal fun gpgKeyEditorImportFailureMessage(reason: GpgKeyEditorImportError): StringResource = when (reason) {
    GpgKeyEditorImportError.ExistingMaterialInvalid ->
        Res.string.gpg_key_import_error_existing_malformed

    GpgKeyEditorImportError.IncomingMaterialInvalid ->
        Res.string.key_import_error_malformed_key

    GpgKeyEditorImportError.UnsupportedMaterial ->
        Res.string.gpg_key_import_error_unsupported_format

    GpgKeyEditorImportError.FingerprintMismatch ->
        Res.string.gpg_key_import_error_mismatched_key

    GpgKeyEditorImportError.ConflictingSecretMaterial ->
        Res.string.gpg_key_import_error_secret_conflict

    GpgKeyEditorImportError.ResourceLimit ->
        Res.string.gpg_key_import_error_resource_limit

    GpgKeyEditorImportError.InvalidRebuiltMaterial,
    GpgKeyEditorImportError.MetadataRebuildFailed,
    GpgKeyEditorImportError.UnexpectedFailure,
    -> Res.string.gpg_key_import_error_reconcile
}

suspend fun TranslatorScope.createLocalizedGpgKeyImportReadErrorToast(): ToastMessage = createGpgKeyImportToast(
    title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
    text = translate(Res.string.key_import_error_read),
)

internal fun createGpgKeyImportToast(
    title: String = "Failed to import GPG key",
    text: String,
): ToastMessage = ToastMessage(
    type = ToastMessage.Type.ERROR,
    title = title,
    text = text,
)
