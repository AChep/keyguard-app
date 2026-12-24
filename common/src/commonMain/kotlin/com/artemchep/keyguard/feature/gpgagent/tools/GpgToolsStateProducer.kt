package com.artemchep.keyguard.feature.gpgagent.tools

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.agent.isEligibleForAgent
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpDecryptTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpDecryptionWarning
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpEncryptFileRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpEncryptTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpLiteralFileName
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpReadFileRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpReadFileResult
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpService
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpSignFileRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpSignTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerification
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerificationStatus
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerificationWarning
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifier
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifyDetachedTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifyFileRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifyTextRequest
import com.artemchep.keyguard.common.service.crypto.toGpgRevocationKeyCandidates
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentAuthorizationSnapshot
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentSecret
import com.artemchep.keyguard.common.service.gpgagent.authorizedSigningFingerprints
import com.artemchep.keyguard.common.service.gpgagent.chunkedGpgFingerprint
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgFingerprint
import com.artemchep.keyguard.common.service.gpgagent.preferredGpgFingerprintOrNull
import com.artemchep.keyguard.common.service.gpgagent.resolveAuthorizationOrClear
import com.artemchep.keyguard.common.service.gpgagent.toGpgOpenPgpSecretOrNull
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.droppedFileCopies
import com.artemchep.keyguard.feature.gpgagent.gpgKeyDescription
import com.artemchep.keyguard.feature.gpgagent.tools.keypicker.GpgToolsKeyPickerRoute
import com.artemchep.keyguard.feature.gpgagent.tools.publickey.GpgToolsPublicKeyRoute
import com.artemchep.keyguard.feature.gpgagent.tools.publickey.createGpgToolsPublicKeyDialogIntent
import com.artemchep.keyguard.feature.gpgagent.tools.result.GpgToolsResultRoute
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.nativecrypto.NativeCryptoOpenPgp
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.gpg_encryption_recipient_limit
import com.artemchep.keyguard.res.gpg_tools_encrypted_text_label
import com.artemchep.keyguard.res.gpg_tools_invalid_signature
import com.artemchep.keyguard.res.gpg_tools_missing_public_key
import com.artemchep.keyguard.res.gpg_tools_run_success
import com.artemchep.keyguard.res.gpg_tools_signature_by
import com.artemchep.keyguard.res.gpg_tools_signature_created_at
import com.artemchep.keyguard.res.gpg_tools_signature_label
import com.artemchep.keyguard.res.gpg_tools_signed_text_label
import com.artemchep.keyguard.res.gpg_tools_valid_signature
import com.artemchep.keyguard.res.gpg_tools_warning_elgamal_decryption_key
import com.artemchep.keyguard.res.gpg_tools_warning_key_expired
import com.artemchep.keyguard.res.gpg_tools_warning_key_revoked
import com.artemchep.keyguard.res.gpg_tools_warning_policy_conflict
import com.artemchep.keyguard.res.gpg_tools_warning_signature_expired
import com.artemchep.keyguard.res.gpg_tools_warning_weak_digest
import com.artemchep.keyguard.res.gpg_tools_warning_weak_rsa_decryption_key
import com.artemchep.keyguard.res.output
import com.artemchep.keyguard.res.result
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.util.io.writeText
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

@Composable
fun produceGpgToolsState(
    operation: GpgToolsOperation,
    inputFile: FilePickerResult?,
): Loadable<GpgToolsState> = with(currentKoinScope()) {
    produceGpgToolsState(
        operation = operation,
        inputFile = inputFile,
        getCiphers = get(),
        fileService = get(),
        keyMetadataResolver = get(),
        openPgpService = get(),
        openPgpVerifier = get(),
    )
}

@Composable
fun produceGpgToolsState(
    operation: GpgToolsOperation,
    inputFile: FilePickerResult?,
    getCiphers: GetCiphers,
    fileService: FileService,
    keyMetadataResolver: GpgKeyMetadataResolver,
    openPgpService: GpgOpenPgpService,
    openPgpVerifier: GpgOpenPgpVerifier,
): Loadable<GpgToolsState> = produceScreenState(
    key = "gpg_tools_${operation.key}",
    initial = Loadable.Loading,
    args = arrayOf(
        operation,
        inputFile,
        getCiphers,
        fileService,
        keyMetadataResolver,
        openPgpService,
        openPgpVerifier,
    ),
) {
    gpgToolsStateProducer(
        operation = operation,
        inputFile = inputFile,
        getCiphers = getCiphers,
        fileService = fileService,
        keyMetadataResolver = keyMetadataResolver,
        openPgpService = openPgpService,
        openPgpVerifier = openPgpVerifier,
    )
}

// Keep the state flows and their session-scoped callbacks in one lifecycle scope.
@Suppress("CyclomaticComplexMethod", "LongMethod")
suspend fun RememberStateFlowScope.gpgToolsStateProducer(
    operation: GpgToolsOperation,
    inputFile: FilePickerResult? = null,
    getCiphers: GetCiphers,
    fileService: FileService,
    keyMetadataResolver: GpgKeyMetadataResolver,
    openPgpService: GpgOpenPgpService,
    openPgpVerifier: GpgOpenPgpVerifier,
    outputCoordinator: GpgToolsOutputCoordinator? = null,
    operationScope: CoroutineScope? = null,
): Flow<Loadable<GpgToolsState>> {
    val copyText = copier()
    val filePickerIntentSink = EventFlow<FilePickerIntent<*>>()
    val sideEffects = GpgToolsState.SideEffects(
        filePickerIntentFlow = filePickerIntentSink,
    )

    fun FilePickerResult.toFileRef() = GpgToolsState.FileRef(
        uri = uri.toString(),
        name = name,
        size = size,
    )

    val scopeSink = mutablePersistedFlow("scope") {
        if (inputFile != null) {
            GpgToolsScope.FILE.key
        } else {
            GpgToolsScope.TEXT.key
        }
    }
    val scopeFlow = scopeSink
        .map { it.toGpgToolsScopeOrDefault() }
        .distinctUntilChanged()
    val signModeSink = mutablePersistedFlow("sign_mode") {
        GpgToolsSignMode.CLEAR_TEXT.key
    }
    val signModeFlow = signModeSink
        .map { it.toGpgToolsSignModeOrDefault() }
        .distinctUntilChanged()
    val verifyModeSink = mutablePersistedFlow("verify_mode") {
        GpgToolsVerifyMode.INLINE.key
    }
    val verifyModeFlow = verifyModeSink
        .map { it.toGpgToolsVerifyModeOrDefault() }
        .distinctUntilChanged()
    val armorSink = mutablePersistedFlow("armor") {
        true
    }
    val inputTextHandle = textFieldHandle("input_text")
    val detachedSignatureTextHandle = textFieldHandle("detached_signature_text")
    val customPublicKeysSink = MutableStateFlow<List<GpgToolsState.CustomPublicKeyItem>>(emptyList())
    var customPublicKeyCounter = 0
    val inputFileSink = MutableStateFlow<GpgToolsState.FileRef?>(inputFile?.toFileRef())
    val signatureFileSink = MutableStateFlow<GpgToolsState.FileRef?>(null)
    // A dropped copy goes once its field no longer holds it.
    val droppedFiles = droppedFileCopies(fileService)
    fun syncDroppedFiles() {
        val uris = setOfNotNull(
            inputFileSink.value?.uri,
            signatureFileSink.value?.uri,
        )
        droppedFiles.sync(uris)
    }
    syncDroppedFiles()
    val selectedPrivateKeyIdSink = mutablePersistedFlow<String?>("selected_private_key_id") {
        null
    }
    val selectedEncryptSigningKeyIdSink = mutablePersistedFlow<String?>("selected_encrypt_signing_key_id") {
        null
    }
    val selectedRecipientIdsSink = mutablePersistedFlow<Set<String>, List<String>>(
        key = "selected_recipient_ids",
        serialize = { _, value -> value.toList() },
        deserialize = { _, value -> value.toSet() },
    ) { emptySet() }
    val busySink = MutableStateFlow(false)
    val hasArmorOption = operation == GpgToolsOperation.ENCRYPT ||
        operation == GpgToolsOperation.SIGN

    fun launchOperation(block: suspend () -> Unit) {
        if (busySink.value) {
            return
        }
        busySink.value = true
        // A run reads its files after the screen may have closed.
        val releaseFiles = droppedFiles.lease()
        val work: suspend () -> Unit = {
            try {
                if (outputCoordinator != null) {
                    outputCoordinator.run(block)
                } else {
                    block()
                }
                message(
                    ToastMessage(
                        type = ToastMessage.Type.SUCCESS,
                        title = translate(Res.string.gpg_tools_run_success),
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val errorResource = e.gpgToolsInputErrorResource(operation)
                if (errorResource != null) {
                    message(ToastMessage(
                        type = ToastMessage.Type.ERROR,
                        title = translate(errorResource),
                    ))
                } else {
                    message(e)
                }
            } finally {
                busySink.value = false
                releaseFiles()
            }
        }
        if (operationScope != null) {
            operationScope.launch(start = CoroutineStart.UNDISPATCHED) { work() }
        } else {
            action { work() }
        }
    }

    fun selectFile(target: MutableStateFlow<GpgToolsState.FileRef?>) {
        filePickerIntentSink.emit(
            FilePickerIntent.OpenDocument(
                mimeTypes = FilePickerIntent.mimeTypesAll,
                readUriPermission = true,
            ) { result ->
                if (result != null) {
                    target.value = result.toFileRef()
                    syncDroppedFiles()
                }
            },
        )
    }

    fun saveAs(
        fileName: String,
        onFile: (GpgToolsState.FileRef) -> Unit,
    ) {
        filePickerIntentSink.emit(
            FilePickerIntent.NewDocument(
                fileName = fileName,
                mimeType = FilePickerIntent.MIME_TYPE_ALL,
                writeUriPermission = true,
            ) { result ->
                if (result != null) {
                    onFile(result.toFileRef())
                }
            },
        )
    }

    suspend fun showResultDialog(
        output: GpgToolsResultRoute.Args.Output? = null,
        notes: List<SimpleNote> = emptyList(),
        fileOutput: GpgToolsResultRoute.Args.FileOutput? = null,
    ) {
        if (output == null && fileOutput == null && notes.isEmpty()) {
            return
        }
        val route = GpgToolsResultRoute(
            args = GpgToolsResultRoute.Args(
                title = translate(Res.string.result),
                notes = notes,
                output = output,
                fileOutput = fileOutput,
            ),
        )
        navigate(NavigationIntent.NavigateToRoute(route))
    }

    fun writeOutput(
        fileName: String,
        incognito: Boolean = false,
        block: suspend (uri: String) -> List<SimpleNote>,
    ) {
        if (outputCoordinator != null) {
            launchOperation {
                var notes: List<SimpleNote> = emptyList()
                val fileOutput = outputCoordinator.write(fileName, incognito) { uri ->
                    notes = block(uri)
                }
                showResultDialog(notes = notes, fileOutput = fileOutput)
            }
        } else {
            saveAs(fileName) { file ->
                launchOperation {
                    val notes = block(file.uri)
                    showResultDialog(notes = notes)
                }
            }
        }
    }

    fun saveTextOutput(output: String) {
        if (output.isBlank()) {
            return
        }
        writeOutput(
            fileName = "gpg-output.txt",
            incognito = operation == GpgToolsOperation.DECRYPT,
        ) { uri ->
            withContext(Dispatchers.Default) {
                fileService.writeToFile(uri).use { sink ->
                    sink.writeText(output)
                }
            }
            emptyList()
        }
    }

    // The label mirrors the input's meaning for each operation, so the result
    // dialog reads the same way as the source screen.
    fun outputLabelResource(signMode: GpgToolsSignMode): StringResource = when (operation) {
        GpgToolsOperation.SIGN -> if (signMode == GpgToolsSignMode.DETACHED) {
            Res.string.gpg_tools_signature_label
        } else {
            Res.string.gpg_tools_signed_text_label
        }

        GpgToolsOperation.ENCRYPT -> Res.string.gpg_tools_encrypted_text_label
        GpgToolsOperation.VERIFY -> Res.string.output
        GpgToolsOperation.DECRYPT -> Res.string.output
    }

    suspend fun buildOutput(
        text: String,
        signMode: GpgToolsSignMode,
    ): GpgToolsResultRoute.Args.Output {
        val incognito = operation == GpgToolsOperation.DECRYPT
        return GpgToolsResultRoute.Args.Output(
            label = translate(outputLabelResource(signMode)),
            text = text,
            incognito = incognito,
            onCopy = {
                copyText.copy(
                    text = text,
                    hidden = incognito,
                    type = CopyText.Type.VALUE,
                )
            },
            onSave = {
                saveTextOutput(text)
            },
        )
    }

    fun requireInputText(form: GpgToolsForm): String =
        form.textFields.inputText.text
            .takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Enter text to process.")

    fun requireDetachedSignatureText(form: GpgToolsForm): String =
        form.textFields.detachedSignatureText.text
            .takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Enter a detached signature.")

    fun requireInputFile(form: GpgToolsForm): GpgToolsState.FileRef =
        form.files.inputFile
            ?: throw IllegalStateException("Choose an input file.")

    fun requireSignatureFile(form: GpgToolsForm): GpgToolsState.FileRef =
        form.files.signatureFile
            ?: throw IllegalStateException("Choose a signature file.")

    fun List<ResolvedGpgKey>.resolveSigningKey(
        selection: GpgToolsSelection,
    ): GpgOpenPgpPrivateKey {
        val selectedId = selection.selectedPrivateKeyId
        val key = firstOrNull { it.id == selectedId && it.canSign }
            ?: firstOrNull { it.canSign }
            ?: throw IllegalStateException("No signing-capable GPG key selected.")
        return key.toPrivateKey()
    }

    fun List<ResolvedGpgKey>.resolveOptionalEncryptionSigningKey(
        selection: GpgToolsSelection,
    ): GpgOpenPgpPrivateKey? {
        val selectedId = selection.selectedEncryptSigningKeyId
            ?: return null
        val key = firstOrNull { it.id == selectedId && it.canSign }
            ?: throw IllegalStateException("Selected signing-capable GPG key is no longer available.")
        return key.toPrivateKey()
    }

    fun List<ResolvedGpgKey>.resolveVerificationPublicKeys(
        customPublicKeys: List<GpgToolsState.CustomPublicKeyItem>,
    ): List<GpgOpenPgpPublicKey> =
        mapNotNull { it.toPublicKeyOrNull() } + customPublicKeys.toPublicKeyList()

    fun List<ResolvedGpgKey>.resolveRevocationKeyCandidates(
        customPublicKeys: List<GpgToolsState.CustomPublicKeyItem>,
    ): List<GpgOpenPgpPublicKey> =
        resolveVerificationPublicKeys(customPublicKeys).distinct()

    fun List<ResolvedGpgKey>.resolveEncryptionPublicKeys(
        selection: GpgToolsSelection,
        customPublicKeys: List<GpgToolsState.CustomPublicKeyItem>,
    ): List<GpgOpenPgpPublicKey> {
        val selectedIds = selection.selectedRecipientIds
        val keys = filter { it.id in selectedIds }
            .mapNotNull { it.toPublicKeyOrNull() } + customPublicKeys.toPublicKeyList()
        if (keys.isEmpty()) {
            throw IllegalStateException("Select a stored recipient or add a public key.")
        }
        return keys
    }

    fun handleTextOperation(
        keys: List<ResolvedGpgKey>,
        form: GpgToolsForm,
        selection: GpgToolsSelection,
        customPublicKeys: List<GpgToolsState.CustomPublicKeyItem>,
    ) {
        launchOperation {
            when (operation) {
                GpgToolsOperation.SIGN -> {
                    val text = requireInputText(form)
                    val privateKey = keys.resolveSigningKey(selection)
                    val candidateRevocationKeys = keys.resolveRevocationKeyCandidates(customPublicKeys)
                    val output = withContext(Dispatchers.Default) {
                        val request = GpgOpenPgpSignTextRequest(
                            text = text,
                            privateKey = privateKey,
                            candidateRevocationKeys = candidateRevocationKeys,
                        )
                        when (form.controls.signMode) {
                            GpgToolsSignMode.CLEAR_TEXT ->
                                openPgpService.clearSignText(request)

                            GpgToolsSignMode.DETACHED ->
                                openPgpService.signTextDetached(request)
                        }
                    }
                    showResultDialog(
                        output = buildOutput(
                            text = output,
                            signMode = form.controls.signMode,
                        ),
                    )
                }

                GpgToolsOperation.ENCRYPT -> {
                    val text = requireInputText(form)
                    val publicKeys = keys.resolveEncryptionPublicKeys(selection, customPublicKeys)
                    val signingPrivateKey = keys.resolveOptionalEncryptionSigningKey(selection)
                    val candidateRevocationKeys = keys.resolveRevocationKeyCandidates(customPublicKeys)
                    val output = withContext(Dispatchers.Default) {
                        openPgpService.encryptText(
                            GpgOpenPgpEncryptTextRequest(
                                text = text,
                                publicKeys = publicKeys,
                                candidateRevocationKeys = candidateRevocationKeys,
                                signingPrivateKey = signingPrivateKey,
                            ),
                        )
                    }
                    showResultDialog(
                        output = buildOutput(
                            text = output,
                            signMode = form.controls.signMode,
                        ),
                    )
                }

                GpgToolsOperation.VERIFY -> {
                    val text = requireInputText(form)
                    val publicKeys = keys.resolveVerificationPublicKeys(customPublicKeys)
                    val verification = withContext(Dispatchers.Default) {
                        when (form.controls.verifyMode) {
                            GpgToolsVerifyMode.INLINE -> openPgpVerifier.verifyClearSignedText(
                                GpgOpenPgpVerifyTextRequest(
                                    signedText = text,
                                    publicKeys = publicKeys,
                                ),
                            )

                            GpgToolsVerifyMode.DETACHED -> openPgpVerifier.verifyDetachedText(
                                GpgOpenPgpVerifyDetachedTextRequest(
                                    text = text,
                                    signature = requireDetachedSignatureText(form),
                                    publicKeys = publicKeys,
                                ),
                            )
                        }
                    }
                    showResultDialog(notes = toVerificationNotes(verification))
                }

                GpgToolsOperation.DECRYPT -> {
                    val text = requireInputText(form)
                    val privateKeys = keys.resolveDecryptKeys()
                    val publicKeys = keys.resolveVerificationPublicKeys(customPublicKeys)
                    val result = withContext(Dispatchers.Default) {
                        openPgpService.decryptText(
                            GpgOpenPgpDecryptTextRequest(
                                encryptedText = text,
                                privateKeys = privateKeys,
                                publicKeys = publicKeys,
                            ),
                        )
                    }
                    showResultDialog(
                        output = buildOutput(
                            text = result.text,
                            signMode = form.controls.signMode,
                        ),
                        notes = toResultNotes(
                            verification = result.verification,
                            decryptionWarnings = result.warnings,
                        ),
                    )
                }
            }
        }
    }

    fun handleFileOperation(
        keys: List<ResolvedGpgKey>,
        form: GpgToolsForm,
        selection: GpgToolsSelection,
        customPublicKeys: List<GpgToolsState.CustomPublicKeyItem>,
    ) {
        try {
            when (operation) {
                GpgToolsOperation.SIGN -> {
                    val input = requireInputFile(form)
                    val privateKey = keys.resolveSigningKey(selection)
                    val candidateRevocationKeys = keys.resolveRevocationKeyCandidates(customPublicKeys)
                    val armored = form.controls.armor
                    writeOutput(fileName = input.signatureOutputName(armored)) { outputUri ->
                        withContext(Dispatchers.Default) {
                            fileService.readFromFile(input.uri).use { inputSource ->
                                fileService.writeToFile(outputUri).use { outputSink ->
                                    openPgpService.signFile(
                                        GpgOpenPgpSignFileRequest(
                                            input = inputSource,
                                            signatureOutput = outputSink,
                                            privateKey = privateKey,
                                            candidateRevocationKeys = candidateRevocationKeys,
                                            armored = armored,
                                        ),
                                    )
                                }
                            }
                        }
                        emptyList()
                    }
                }

                GpgToolsOperation.ENCRYPT -> {
                    val input = requireInputFile(form)
                    val publicKeys = keys.resolveEncryptionPublicKeys(selection, customPublicKeys)
                    val signingPrivateKey = keys.resolveOptionalEncryptionSigningKey(selection)
                    val candidateRevocationKeys = keys.resolveRevocationKeyCandidates(customPublicKeys)
                    val armored = form.controls.armor
                    writeOutput(fileName = input.encryptedOutputName(armored)) { outputUri ->
                        withContext(Dispatchers.Default) {
                            fileService.readFromFile(input.uri).use { inputSource ->
                                fileService.writeToFile(outputUri).use { outputSink ->
                                    openPgpService.encryptFile(
                                        GpgOpenPgpEncryptFileRequest(
                                            input = inputSource,
                                            output = outputSink,
                                            publicKeys = publicKeys,
                                            candidateRevocationKeys = candidateRevocationKeys,
                                            fileName = GpgOpenPgpLiteralFileName.fromUntrusted(
                                                input.name ?: "message",
                                            ),
                                            armored = armored,
                                            signingPrivateKey = signingPrivateKey,
                                        ),
                                    )
                                }
                            }
                        }
                        emptyList()
                    }
                }

                GpgToolsOperation.VERIFY -> {
                    val input = requireInputFile(form)
                    val signature = requireSignatureFile(form)
                    val publicKeys = keys.resolveVerificationPublicKeys(customPublicKeys)
                    launchOperation {
                        val verification = withContext(Dispatchers.Default) {
                            fileService.readFromFile(input.uri).use { inputSource ->
                                fileService.readFromFile(signature.uri).use { signatureSource ->
                                    openPgpVerifier.verifyFile(
                                        GpgOpenPgpVerifyFileRequest(
                                            input = inputSource,
                                            signatureInput = signatureSource,
                                            publicKeys = publicKeys,
                                        ),
                                    )
                                }
                            }
                        }
                        showResultDialog(notes = toVerificationNotes(verification))
                    }
                }

                GpgToolsOperation.DECRYPT -> {
                    val input = requireInputFile(form)
                    val privateKeys = keys.resolveDecryptKeys()
                    val publicKeys = keys.resolveVerificationPublicKeys(customPublicKeys)
                    writeOutput(
                        fileName = input.decryptedOutputName(),
                        incognito = true,
                    ) { outputUri ->
                        val result = withContext(Dispatchers.Default) {
                            fileService.readFromFile(input.uri).use { inputSource ->
                                fileService.writeToFile(outputUri).use { outputSink ->
                                    openPgpService.readFile(
                                        GpgOpenPgpReadFileRequest(
                                            input = inputSource,
                                            output = outputSink,
                                            privateKeys = privateKeys,
                                            publicKeys = publicKeys,
                                        ),
                                    )
                                }
                            }
                        }
                        when (result) {
                            is GpgOpenPgpReadFileResult.Message -> toResultNotes(
                                verification = result.verification,
                                decryptionWarnings = result.warnings,
                            )

                            is GpgOpenPgpReadFileResult.ClearSigned ->
                                toVerificationNotes(result.verification)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            message(e)
        }
    }

    val keysFlow = getCiphers()
        .map { ciphers ->
            withContext(Dispatchers.Default) {
                ciphers.toGpgToolsKeys(keyMetadataResolver)
            }
        }
        .distinctUntilChanged()
        .shareInScreenScope()

    fun chooseKeys(
        mode: GpgToolsKeyPickerRoute.Mode,
        keys: List<GpgToolsState.KeyItem>,
        selectedIds: Set<String>,
    ) {
        if (busySink.value) return
        val route = registerRouteResultReceiver(
            route = GpgToolsKeyPickerRoute(
                args = GpgToolsKeyPickerRoute.Args(
                    keys = keys,
                    selectedIds = selectedIds,
                    mode = mode,
                ),
            ),
        ) { ids ->
            // resolveSelection() drops ids that a vault update made unusable
            // while the picker was open.
            when (mode) {
                GpgToolsKeyPickerRoute.Mode.Recipients -> selectedRecipientIdsSink.value = ids
                GpgToolsKeyPickerRoute.Mode.Signing -> selectedPrivateKeyIdSink.value = ids.singleOrNull()
                GpgToolsKeyPickerRoute.Mode.OptionalSigning ->
                    selectedEncryptSigningKeyIdSink.value = ids.singleOrNull()
            }
        }
        navigate(NavigationIntent.NavigateToRoute(route))
    }

    val controlsFlow = combine(
        scopeFlow,
        signModeFlow,
        verifyModeFlow,
        armorSink,
    ) { scope, signMode, verifyMode, armor ->
        GpgToolsControls(
            scope = scope,
            signMode = signMode,
            verifyMode = verifyMode,
            armor = armor,
        )
    }
        .distinctUntilChanged()

    val textFieldsFlow = combine(
        inputTextHandle.sink,
        detachedSignatureTextHandle.sink,
    ) { inputTextCell, detachedSignatureTextCell ->
        GpgToolsTextFields(
            inputText = TextFieldModel.of(
                cell = inputTextCell,
                handle = inputTextHandle,
                validated = Validated.Success(inputTextCell.text),
                hint = "",
            ),
            detachedSignatureText = TextFieldModel.of(
                cell = detachedSignatureTextCell,
                handle = detachedSignatureTextHandle,
                validated = Validated.Success(detachedSignatureTextCell.text),
                hint = "",
            ),
        )
    }
        .distinctUntilChanged()

    val filesFlow = combine(
        inputFileSink,
        signatureFileSink,
    ) { inputFile, signatureFile ->
        GpgToolsFiles(
            inputFile = inputFile,
            signatureFile = signatureFile,
        )
    }
        .distinctUntilChanged()

    val selectionFlow = combine(
        selectedPrivateKeyIdSink,
        selectedEncryptSigningKeyIdSink,
        selectedRecipientIdsSink,
    ) { selectedPrivateKeyId, selectedEncryptSigningKeyId, selectedRecipientIds ->
        GpgToolsSelection(
            selectedPrivateKeyId = selectedPrivateKeyId,
            selectedEncryptSigningKeyId = selectedEncryptSigningKeyId,
            selectedRecipientIds = selectedRecipientIds,
        )
    }
        .distinctUntilChanged()

    combine(
        keysFlow,
        selectionFlow,
    ) { keys, selection ->
        keys.resolveSelection(selection)
    }
        .distinctUntilChanged()
        .onEach { selection ->
            if (selectedPrivateKeyIdSink.value != selection.selectedPrivateKeyId) {
                selectedPrivateKeyIdSink.value = selection.selectedPrivateKeyId
            }
            if (selectedEncryptSigningKeyIdSink.value != selection.selectedEncryptSigningKeyId) {
                selectedEncryptSigningKeyIdSink.value = selection.selectedEncryptSigningKeyId
            }
            if (selectedRecipientIdsSink.value != selection.selectedRecipientIds) {
                selectedRecipientIdsSink.value = selection.selectedRecipientIds
            }
        }
        .launchIn(screenScope)

    val formFlow = combine(
        controlsFlow,
        textFieldsFlow,
        filesFlow,
        selectionFlow,
        busySink,
    ) { controls, textFields, files, selection, busy ->
        GpgToolsForm(
            controls = controls,
            textFields = textFields,
            files = files,
            selection = selection,
            busy = busy,
        )
    }
        .distinctUntilChanged()

    val scopes = GpgToolsScope.entries.toImmutableList()
    val signModes = GpgToolsSignMode.entries.toImmutableList()
    val verifyModes = GpgToolsVerifyMode.entries.toImmutableList()

    return combine(
        formFlow,
        keysFlow,
        customPublicKeysSink,
    ) { form, keys, customPublicKeys ->
        val keyItems = keys
            .map { toStateItem(it) }
            .toImmutableList()
        val selection = keys.resolveSelection(form.selection)
        val showArmor = hasArmorOption && form.controls.scope == GpgToolsScope.FILE

        GpgToolsState(
            sideEffects = sideEffects,
            operation = operation,
            scope = form.controls.scope,
            scopes = scopes,
            signMode = form.controls.signMode,
            signModes = signModes,
            verifyMode = form.controls.verifyMode,
            verifyModes = verifyModes,
            armor = form.controls.armor,
            showArmor = showArmor,
            inputText = form.textFields.inputText,
            detachedSignatureText = form.textFields.detachedSignatureText,
            customPublicKeys = customPublicKeys.toImmutableList(),
            inputFile = form.files.inputFile,
            signatureFile = form.files.signatureFile,
            storedKeys = keyItems,
            selectedPrivateKeyId = selection.selectedPrivateKeyId,
            selectedEncryptSigningKeyId = selection.selectedEncryptSigningKeyId,
            selectedRecipientIds = selection.selectedRecipientIds,
            busy = form.busy,
            onScopeChange = {
                scopeSink.value = it.key
            },
            onSignModeChange = {
                signModeSink.value = it.key
            },
            onVerifyModeChange = {
                verifyModeSink.value = it.key
            },
            onArmorChange = {
                if (showArmor) {
                    armorSink.value = it
                }
            },
            onChooseRecipients = {
                chooseKeys(
                    mode = GpgToolsKeyPickerRoute.Mode.Recipients,
                    keys = keyItems.filter { it.publicKeyAvailable },
                    selectedIds = selection.selectedRecipientIds,
                )
            },
            onChooseSigningKey = {
                val optional = operation == GpgToolsOperation.ENCRYPT
                chooseKeys(
                    mode = if (optional) GpgToolsKeyPickerRoute.Mode.OptionalSigning
                    else GpgToolsKeyPickerRoute.Mode.Signing,
                    keys = keyItems.filter { it.canSign },
                    selectedIds = setOfNotNull(
                        if (optional) selection.selectedEncryptSigningKeyId else selection.selectedPrivateKeyId,
                    ),
                )
            },
            onSelectPrivateKey = {
                selectedPrivateKeyIdSink.value = it
            },
            onSelectEncryptSigningKey = {
                selectedEncryptSigningKeyIdSink.value = it
            },
            onToggleRecipient = { id ->
                selectedRecipientIdsSink.update { current ->
                    if (id in current) {
                        current - id
                    } else {
                        current + id
                    }
                }
            },
            onSelectInputFile = {
                selectFile(inputFileSink)
            },
            onDropInputFile = { file ->
                inputFileSink.value = file.toFileRef()
                syncDroppedFiles()
            },
            onClearInputFile = {
                inputFileSink.value = null
                syncDroppedFiles()
            },
            onSelectSignatureFile = {
                selectFile(signatureFileSink)
            },
            onDropSignatureFile = { file ->
                signatureFileSink.value = file.toFileRef()
                syncDroppedFiles()
            },
            onClearSignatureFile = {
                signatureFileSink.value = null
                syncDroppedFiles()
            },
            onAddPublicKey = {
                val intent = createGpgToolsPublicKeyDialogIntent(
                    args = GpgToolsPublicKeyRoute.Args(
                        publicKey = "",
                    ),
                ) { publicKeys ->
                    // Stored keys are already trimmed, so a set difference dedups new input.
                    val existingKeys = customPublicKeysSink.value.mapTo(HashSet()) { it.publicKey }
                    val newItems = (publicKeys.map(String::trim).filter(String::isNotBlank).toSet() - existingKeys)
                        .map { publicKey ->
                            GpgToolsState.CustomPublicKeyItem(
                                id = "custom_public_key_${++customPublicKeyCounter}",
                                publicKey = publicKey,
                            )
                        }
                    customPublicKeysSink.update { items ->
                        items + newItems
                    }
                }
                navigate(intent)
            },
            onRemovePublicKey = { id ->
                customPublicKeysSink.update { items ->
                    items.filterNot { it.id == id }
                }
            },
            onRun = {
                // Reject before opening the output file, which can overwrite an existing file.
                val limit = NativeCryptoOpenPgp.MAX_KEY_DOCUMENTS_PER_REQUEST
                if (operation == GpgToolsOperation.ENCRYPT &&
                    selection.selectedRecipientIds.size + customPublicKeys.size > limit
                ) {
                    action {
                        message(ToastMessage(
                            type = ToastMessage.Type.ERROR,
                            title = translate(Res.string.gpg_encryption_recipient_limit, limit),
                        ))
                    }
                } else if (form.controls.scope == GpgToolsScope.TEXT) {
                    handleTextOperation(
                        keys = keys,
                        form = form,
                        selection = selection,
                        customPublicKeys = customPublicKeys,
                    )
                } else {
                    handleFileOperation(
                        keys = keys,
                        form = form,
                        selection = selection,
                        customPublicKeys = customPublicKeys,
                    )
                }
            },
        )
    }
        .distinctUntilChanged()
        .map { Loadable.Ok(it) }
}

private data class GpgToolsControls(
    val scope: GpgToolsScope,
    val signMode: GpgToolsSignMode,
    val verifyMode: GpgToolsVerifyMode,
    val armor: Boolean,
)

private data class GpgToolsTextFields(
    val inputText: TextFieldModel,
    val detachedSignatureText: TextFieldModel,
)

private data class GpgToolsFiles(
    val inputFile: GpgToolsState.FileRef?,
    val signatureFile: GpgToolsState.FileRef?,
)

private data class GpgToolsSelection(
    val selectedPrivateKeyId: String?,
    val selectedEncryptSigningKeyId: String?,
    val selectedRecipientIds: Set<String>,
)

private data class GpgToolsForm(
    val controls: GpgToolsControls,
    val textFields: GpgToolsTextFields,
    val files: GpgToolsFiles,
    val selection: GpgToolsSelection,
    val busy: Boolean,
)

internal data class ResolvedGpgKey(
    val id: String,
    val title: String,
    val privateKeyArmored: String?,
    val publicKeyArmored: String?,
    val fingerprint: String?,
    /** See [GpgAgentAuthorizationSnapshot.signingFingerprints]. */
    val signingFingerprints: Set<String>,
    /**
     * False only when a supported evaluation found no stored component the
     * reader can decrypt with. Unknown metadata lets the reader try the key.
     */
    private val mayDecrypt: Boolean,
) {
    private val hasPrivateKey: Boolean
        get() = privateKeyArmored?.isNotBlank() == true

    val canSign: Boolean
        get() = hasPrivateKey && signingFingerprints.isNotEmpty()

    val canDecrypt: Boolean
        get() = hasPrivateKey && mayDecrypt

    fun toPrivateKey() = GpgOpenPgpPrivateKey(
        armored = privateKeyArmored
            ?: throw IllegalStateException("No private key material is available."),
        preferredFingerprint = fingerprint,
    )

    fun toPublicKeyOrNull() = publicKeyArmored
        ?.takeIf { it.isNotBlank() }
        ?.let(::GpgOpenPgpPublicKey)
}

private fun String.toGpgToolsScopeOrDefault(): GpgToolsScope =
    GpgToolsScope.entries.firstOrNull { it.key == this }
        ?: GpgToolsScope.TEXT

private fun String.toGpgToolsSignModeOrDefault(): GpgToolsSignMode =
    GpgToolsSignMode.entries.firstOrNull { it.key == this }
        ?: GpgToolsSignMode.CLEAR_TEXT

private fun String.toGpgToolsVerifyModeOrDefault(): GpgToolsVerifyMode =
    GpgToolsVerifyMode.entries.firstOrNull { it.key == this }
        ?: GpgToolsVerifyMode.INLINE

private fun List<ResolvedGpgKey>.resolveSelection(
    selection: GpgToolsSelection,
): GpgToolsSelection {
    val selectedPrivateKeyId = selection.selectedPrivateKeyId
        ?.takeIf { id -> any { it.id == id && it.canSign } }
        ?: firstOrNull { it.canSign }?.id
    val selectedEncryptSigningKeyId = selection.selectedEncryptSigningKeyId
        ?.takeIf { id -> any { it.id == id && it.canSign } }
    val availableRecipientIds = asSequence()
        .filter { it.publicKeyArmored?.isNotBlank() == true }
        .map { it.id }
        .toSet()
    return GpgToolsSelection(
        selectedPrivateKeyId = selectedPrivateKeyId,
        selectedEncryptSigningKeyId = selectedEncryptSigningKeyId,
        selectedRecipientIds = selection.selectedRecipientIds.intersect(availableRecipientIds),
    )
}

/**
 * The vault's OpenPGP keys GPG Tools offers, sorted by name. These include
 * keys the gpg-agent cannot route, such as RFC 9980 keys.
 */
internal suspend fun List<DSecret>.toGpgToolsKeys(
    resolver: GpgKeyMetadataResolver,
): List<ResolvedGpgKey> = coroutineScope {
    val candidateRevocationKeys = toGpgRevocationKeyCandidates()
    filter { it.isEligibleForAgent() }
        .mapNotNull { it.toGpgOpenPgpSecretOrNull() }
        .map { secret ->
            async {
                secret.resolveAuthorizationOrClear(
                    resolver = resolver,
                    candidateRevocationKeys = candidateRevocationKeys,
                )
            }
        }
        .awaitAll()
        .sortedBy { it.cipher.name.lowercase() }
        .map { it.toResolvedGpgKey() }
}

internal fun List<ResolvedGpgKey>.resolveDecryptKeys(): List<GpgOpenPgpPrivateKey> {
    val keys = filter { it.canDecrypt }
        .map { it.toPrivateKey() }
    if (keys.isEmpty()) {
        throw IllegalStateException("No decryption-capable private key is available.")
    }
    return keys
}

internal fun GpgAgentSecret.toResolvedGpgKey(): ResolvedGpgKey = ResolvedGpgKey(
    id = "${cipher.accountId}:${cipher.id}",
    title = cipher.name,
    privateKeyArmored = privateKeyArmored,
    publicKeyArmored = publicKeyArmored,
    fingerprint = preferredGpgFingerprintOrNull(),
    signingFingerprints = authorizedSigningFingerprints,
    mayDecrypt = authorization
        ?.takeIf(GpgAgentAuthorizationSnapshot::isSupported)
        ?.decryptionFingerprints
        ?.isNotEmpty()
        ?: true,
)

private suspend fun RememberStateFlowScope.toStateItem(
    key: ResolvedGpgKey,
): GpgToolsState.KeyItem {
    val description = gpgKeyDescription(
        fingerprint = key.fingerprint,
    )
    return GpgToolsState.KeyItem(
        id = key.id,
        title = key.title,
        description = description,
        canSign = key.canSign,
        canDecrypt = key.canDecrypt,
        publicKeyAvailable = key.publicKeyArmored?.isNotBlank() == true,
    )
}

private fun List<GpgToolsState.CustomPublicKeyItem>.toPublicKeyList(): List<GpgOpenPgpPublicKey> =
    mapNotNull { item ->
        item.publicKey
            .trim()
            .takeIf { it.isNotBlank() }
            ?.let(::GpgOpenPgpPublicKey)
    }

private fun GpgToolsState.FileRef.outputBaseName(): String =
    name?.takeIf { it.isNotBlank() } ?: "message"

private fun GpgToolsState.FileRef.encryptedOutputName(
    armored: Boolean,
): String = outputBaseName() + if (armored) {
    ".gpg.asc"
} else {
    ".gpg"
}

private fun GpgToolsState.FileRef.signatureOutputName(
    armored: Boolean,
): String = outputBaseName() + if (armored) {
    ".sig.asc"
} else {
    ".sig"
}

private fun GpgToolsState.FileRef.decryptedOutputName(): String {
    val fileName = outputBaseName()
    val lower = fileName.lowercase()
    val suffix = listOf(".gpg.asc", ".pgp.asc", ".asc", ".gpg", ".pgp")
        .firstOrNull { lower.endsWith(it) }
    return if (suffix != null) {
        fileName.dropLast(suffix.length)
            .takeIf { it.isNotBlank() }
            ?: "message.decrypted"
    } else {
        "$fileName.decrypted"
    }
}

private suspend fun RememberStateFlowScope.toVerificationNotes(
    verification: GpgOpenPgpVerification,
): List<SimpleNote> = verification.verificationLeaves().map { leaf ->
    toVerificationNote(leaf)
}

private suspend fun RememberStateFlowScope.toResultNotes(
    verification: GpgOpenPgpVerification?,
    decryptionWarnings: List<GpgOpenPgpDecryptionWarning>,
): List<SimpleNote> = buildList {
    verification?.let { addAll(toVerificationNotes(it)) }
    decryptionWarnings
        .distinct()
        .map { warning ->
            SimpleNote(
                type = SimpleNote.Type.WARNING,
                text = translate(warning.decryptionWarningStringResource()),
            )
        }
        .let(::addAll)
}

private suspend fun RememberStateFlowScope.toVerificationNote(
    verification: GpgOpenPgpVerification,
): SimpleNote {
    val title = when (verification.status) {
        GpgOpenPgpVerificationStatus.VALID -> translate(Res.string.gpg_tools_valid_signature)
        GpgOpenPgpVerificationStatus.INVALID -> translate(Res.string.gpg_tools_invalid_signature)
        GpgOpenPgpVerificationStatus.MISSING_PUBLIC_KEY -> translate(Res.string.gpg_tools_missing_public_key)
    }
    val signer = verification.fingerprint
        ?.normalizeGpgFingerprint()
        ?.chunkedGpgFingerprint()
        ?: verification.keyId
    val lines = buildList {
        add(title)
        add(translate(Res.string.gpg_tools_signature_by, signer))
        verification.createdAt?.let {
            add(translate(Res.string.gpg_tools_signature_created_at, it.toString()))
        }
        if (verification.userIds.isNotEmpty()) {
            add(verification.userIds.joinToString(separator = "\n"))
        }
        verification.warnings
            .map { translateWarning(it) }
            .forEach(::add)
    }
    return SimpleNote(
        type = verification.verificationNoteType(),
        text = lines.joinToString(separator = "\n"),
    )
}

internal fun GpgOpenPgpVerification.verificationLeaves(): List<GpgOpenPgpVerification> =
    signatures.ifEmpty { listOf(this) }

internal fun GpgOpenPgpDecryptionWarning.decryptionWarningStringResource(): StringResource =
    when (this) {
        GpgOpenPgpDecryptionWarning.WEAK_RSA_KEY ->
            Res.string.gpg_tools_warning_weak_rsa_decryption_key

        GpgOpenPgpDecryptionWarning.ELGAMAL_KEY ->
            Res.string.gpg_tools_warning_elgamal_decryption_key
    }

internal fun GpgOpenPgpVerification.verificationNoteType(): SimpleNote.Type = when (status) {
    GpgOpenPgpVerificationStatus.VALID -> if (isPolicyAccepted) {
        SimpleNote.Type.OK
    } else {
        SimpleNote.Type.WARNING
    }
    GpgOpenPgpVerificationStatus.INVALID -> SimpleNote.Type.ERROR
    GpgOpenPgpVerificationStatus.MISSING_PUBLIC_KEY -> SimpleNote.Type.WARNING
}

private suspend fun RememberStateFlowScope.translateWarning(
    warning: GpgOpenPgpVerificationWarning,
): String = when (warning) {
    GpgOpenPgpVerificationWarning.KEY_REVOKED -> translate(Res.string.gpg_tools_warning_key_revoked)
    GpgOpenPgpVerificationWarning.KEY_EXPIRED -> translate(Res.string.gpg_tools_warning_key_expired)
    GpgOpenPgpVerificationWarning.SIGNATURE_EXPIRED -> translate(Res.string.gpg_tools_warning_signature_expired)
    GpgOpenPgpVerificationWarning.POLICY_CONFLICT -> translate(Res.string.gpg_tools_warning_policy_conflict)
    GpgOpenPgpVerificationWarning.WEAK_DIGEST -> translate(Res.string.gpg_tools_warning_weak_digest)
}
