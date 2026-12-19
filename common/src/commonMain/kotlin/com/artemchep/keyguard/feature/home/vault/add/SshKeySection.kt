package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.service.crypto.SSH_CERTIFICATE_FILE_SUFFIX
import com.artemchep.keyguard.common.service.crypto.SshCertificateParser
import com.artemchep.keyguard.common.service.crypto.SshKeyImportRequest
import com.artemchep.keyguard.common.service.crypto.SshKeyImportResult
import com.artemchep.keyguard.common.service.crypto.SshKeyImportService
import com.artemchep.keyguard.common.service.crypto.problemAt
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.useDroppedCopy
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.text.readFromFileAsBytes
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmationDialog
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.filepicker.FileDrop
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.home.vault.util.formatSshCertificateProblem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlin.time.Clock

internal suspend fun RememberStateFlowScope.produceSshKeySection(
    args: AddRoute.Args,
    textService: TextService,
    fileService: FileService,
    sshKeyImportService: SshKeyImportService,
    sshCertificateParser: SshCertificateParser,
    dateFormatter: DateFormatter,
    showMessage: ShowMessage,
    filePickerIntentSink: EventFlow<FilePickerIntent<*>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
): SshKeySection {
    val prefix = "sshKey"

    // Importing a -cert.pub file through the key fills the certificate.
    val certificateHandle = textFieldHandle(
        key = "$prefix.certificate",
        initial = args.initialValue?.sshKey?.certificate.orEmpty(),
    )

    val (sshKey, keySink) = kotlin.run {
        val id = "$prefix.sshKey"

        val sink = mutablePersistedFlow(
            id,
            serialize = { json, m: SshKeyValue ->
                json.encodeToString(m)
            },
            deserialize = { json, m: String ->
                json.decodeFromString(m)
            },
        ) {
            SshKeyValue(
                privateKey = args.keyPair?.privateKey?.ssh ?: args.initialValue?.sshKey?.privateKey ?: "",
                publicKey = args.keyPair?.publicKey?.ssh ?: args.initialValue?.sshKey?.publicKey ?: "",
                fingerprint = args.keyPair?.publicKey?.fingerprint ?: args.initialValue?.sshKey?.fingerprint ?: "",
            )
        }

        suspend fun importKey(
            fileName: String?,
            content: ByteArray,
            passphrase: String?,
            // callbacks
            onNeedsPassphrase: suspend (SshKeyImportResult.NeedsPassphrase) -> Unit,
        ) = when (
            val result = sshKeyImportService.import(
                SshKeyImportRequest(
                    content = content,
                    fileName = fileName,
                    passphrase = passphrase,
                ),
            )
        ) {
            is SshKeyImportResult.Success -> {
                val msg = ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = translate(Res.string.key_import_success_title, translate(Res.string.protocol_ssh)),
                )
                showMessage.copy(msg)
                // success!
                sink.value = result.keyPair.toSshKeyValue()
            }

            is SshKeyImportResult.NeedsPassphrase -> {
                // Redirect to a next flow or
                // exit there!
                onNeedsPassphrase(result)
            }

            is SshKeyImportResult.Error -> {
                val msg = createLocalizedSshKeyImportErrorToast(result.reason)
                showMessage.copy(msg)
            }
        }

        suspend fun onImportKeyWithPassphrase(
            result: SshKeyImportResult.NeedsPassphrase,
            fileName: String?,
            content: ByteArray,
        ) {
            val passphraseTitle = translate(Res.string.key_import_passphrase_title)
            val passphraseHint = translate(Res.string.key_import_passphrase_hint, translate(Res.string.protocol_ssh))

            val passphrase = awaitConfirmationDialog(
                confirmationRouteFactory = confirmationRouteFactory,
                item = ConfirmationRoute.Args.Item.StringItem(
                    key = "$id.passphrase",
                    title = passphraseTitle,
                    hint = passphraseHint,
                    type = ConfirmationRoute.Args.Item.StringItem.Type.Password,
                    canBeEmpty = false,
                ),
                title = passphraseHint,
                message = translate(
                    Res.string.ssh_key_import_passphrase_dialog_message,
                    result.formatLabel,
                ),
            ) ?: return
            importKey(
                content = content,
                fileName = fileName,
                passphrase = passphrase,
                onNeedsPassphrase = {
                    val msg = createLocalizedSshKeyImportPassphraseErrorToast()
                    showMessage.copy(msg)
                },
            )
        }

        // A dropped key arrives as a copy only this import needs.
        suspend fun onImportKey(info: FilePickerResult) = fileService.useDroppedCopy(info.uri.toString()) {
            handleSshKeyFileImport(
                info = info,
                readBytes = textService::readFromFileAsBytes,
                importSshKey = sshKeyImportService::import,
                onSuccess = { keyPair ->
                    val msg = ToastMessage(
                        type = ToastMessage.Type.SUCCESS,
                        title = translate(Res.string.key_import_success_title, translate(Res.string.protocol_ssh)),
                    )
                    showMessage.copy(msg)
                    sink.value = keyPair.toSshKeyValue()
                },
                onCertificate = { certificate ->
                    val msg = ToastMessage(
                        type = ToastMessage.Type.SUCCESS,
                        title = translate(Res.string.ssh_certificate_import_success_title),
                    )
                    showMessage.copy(msg)
                    certificateHandle.setText(certificate)
                },
                onNeedsPassphrase = { result, fileName, content ->
                    onImportKeyWithPassphrase(
                        result = result,
                        fileName = fileName,
                        content = content,
                    )
                },
                onImportError = { reason ->
                    val msg = createLocalizedSshKeyImportErrorToast(reason)
                    showMessage.copy(msg)
                },
                onReadError = {
                    val msg = createLocalizedSshKeyImportReadErrorToast()
                    showMessage.copy(msg)
                },
            )
        }

        fun requestImportKey() {
            val intent = FilePickerIntent.OpenDocument(
                mimeTypes = FilePickerIntent.mimeTypesAll,
            ) { info ->
                if (info == null) {
                    return@OpenDocument
                }

                appScope.launch {
                    onImportKey(info)
                }
            }
            filePickerIntentSink.emit(intent)
        }

        val stateItem = sink
            .map { value ->
                SshKeyFieldState(
                    keyPair = value,
                    onChange = {
                        sink.value = it.toSshKeyValue()
                    },
                    onImport = ::requestImportKey,
                )
            }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = SshKeyFieldState(
                    onChange = {
                        // Do nothing
                    },
                    onImport = ::requestImportKey,
                ),
            )
        EditorItem.SshKey(
            id = id,
            fileDrop = FileDrop(
                text = translate(Res.string.ssh_key_import_drop_here),
                onFileDrop = { info ->
                    appScope.launch {
                        onImportKey(info)
                    }
                },
            ),
            state = stateItem,
        ) to sink
    }
    val certificate = kotlin.run {
        val label = translate(Res.string.ssh_certificate)
        val publicKeyFlow = sshKey.state
            .map { it.keyPair?.publicKey }
            .distinctUntilChanged()
        val vlFlow = combine(
            certificateHandle.sink
                .map { it.text }
                .debounce(80L)
                .distinctUntilChanged(),
            publicKeyFlow,
        ) { text, publicKey ->
            if (text.isBlank()) return@combine null
            val problem = sshCertificateParser.parse(
                certificate = text,
                publicKey = publicKey,
            ).problemAt(
                epochSeconds = Clock.System.now().epochSeconds,
                // The key may be added after its certificate.
                hasPublicKey = !publicKey.isNullOrBlank(),
            )
                ?: return@combine null
            TextFieldModel.Vl(
                type = TextFieldModel.Vl.Type.WARNING,
                text = formatSshCertificateProblem(
                    problem = problem,
                    dateFormatter = dateFormatter,
                ),
            )
        }
            .flowOn(Dispatchers.Default)
            .onStart { emit(null) }
        val stateFlow = combine(
            certificateHandle.sink,
            vlFlow,
        ) { cell, vl ->
            EditorItem.Text.State(
                value = TextFieldModel(
                    text = cell.text,
                    textRevision = cell.revision,
                    vl = vl,
                    onChange = certificateHandle.editAt(cell.revision),
                    onSetText = certificateHandle::setText,
                ),
                label = label,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = EditorItem.Text.State(
                    value = TextFieldModel.empty,
                    label = label,
                ),
            )
        EditorItem.Text(
            id = certificateHandle.id,
            note = translate(Res.string.ssh_certificate_note, SSH_CERTIFICATE_FILE_SUFFIX),
            state = stateFlow,
        )
    }
    return SshKeySection(
        capture = {
            val key = keySink.value
            CreateRequest.SshKey(
                privateKey = key.privateKey,
                publicKey = key.publicKey,
                fingerprint = key.fingerprint,
                certificate = certificateHandle.sink.value.text.trim().ifEmpty { null },
            )
        },
        items = listOfNotNull<EditorItem>(
            sshKey,
            certificate,
        ),
    )
}
