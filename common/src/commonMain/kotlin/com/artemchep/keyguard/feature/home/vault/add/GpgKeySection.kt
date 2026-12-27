package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.canEditCertificate
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportReconciler
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportResult
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationChange
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationError
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationResult
import com.artemchep.keyguard.common.service.crypto.GpgKeyExpirationService
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportRequest
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportResult
import com.artemchep.keyguard.common.service.crypto.GpgKeyImportService
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgUserIdReplacementService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdRevocationService
import com.artemchep.keyguard.common.service.crypto.GpgUserIdUpdateService
import com.artemchep.keyguard.common.service.crypto.parsePrimaryKeyInfo
import com.artemchep.keyguard.common.service.crypto.toGpgRevocationKeyCandidates
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.deleteDroppedCopy
import com.artemchep.keyguard.common.service.file.useDroppedCopy
import com.artemchep.keyguard.common.service.gpgagent.isCanonical
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.text.readFromFileAsBytes
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.filepicker.FileDrop
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.gpgkey.expiration.createLocalizedGpgKeyExpirationFailureToast
import com.artemchep.keyguard.feature.gpgkey.expiration.requestGpgKeyExpirationChange
import com.artemchep.keyguard.feature.gpgkey.userids.GpgUserIdsStateProducer
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

internal suspend fun RememberStateFlowScope.produceGpgKeySection(
    args: AddRoute.Args,
    getCiphers: GetCiphers,
    textService: TextService,
    fileService: FileService,
    dateFormatter: DateFormatter,
    gpgKeyImportService: GpgKeyImportService,
    gpgKeyEditorImportReconciler: GpgKeyEditorImportReconciler,
    gpgPublicKeyParser: GpgPublicKeyParser,
    gpgKeyExpirationService: GpgKeyExpirationService,
    gpgUserIdReplacementService: GpgUserIdReplacementService,
    gpgUserIdUpdateService: GpgUserIdUpdateService,
    gpgUserIdRevocationService: GpgUserIdRevocationService,
    showMessage: ShowMessage,
    filePickerIntentSink: EventFlow<FilePickerIntent<*>>,
    confirmationRouteFactory: ConfirmationRouteFactory,
): GpgKeySection {
    val prefix = "gpgKey"

    val (gpgKey, keySink, keyMutationInProgress) = kotlin.run {
        val id = "$prefix.gpgKey"

        val sink = mutablePersistedFlow(
            id,
            serialize = { json, m: GeneratedGpgKey ->
                json.encodeToString(m)
            },
            deserialize = { json, m: String ->
                json.decodeFromString(m)
            },
        ) {
            args.gpgKey
                ?: args.gpgKeyValue?.let { gpgKey ->
                    GeneratedGpgKey(
                        privateKeyArmored = gpgKey.privateKeyArmored.orEmpty(),
                        publicKeyArmored = gpgKey.publicKeyArmored.orEmpty(),
                        fingerprint = gpgKey.fingerprint.orEmpty(),
                        metadata = gpgKey.metadata,
                        userId = "",
                        typeLabel = "",
                    )
                }
                ?: args.initialValue?.gpgKey?.let { gpgKey ->
                    GeneratedGpgKey(
                        privateKeyArmored = gpgKey.privateKeyArmored.orEmpty(),
                        publicKeyArmored = gpgKey.publicKeyArmored.orEmpty(),
                        fingerprint = gpgKey.fingerprint.orEmpty(),
                        metadata = gpgKey.metadata,
                        userId = args.initialValue.name,
                        typeLabel = "",
                    )
                }
                ?: GeneratedGpgKey(
                    privateKeyArmored = "",
                    publicKeyArmored = "",
                    fingerprint = "",
                    metadata = null,
                    userId = "",
                    typeLabel = "",
                )
        }
        val keyMutations = GpgKeyMutationGuard(sink)
        val keyMutationCoordinator = DraftGpgKeyMutationCoordinator(
            mutations = keyMutations,
            loadCandidateRevocationKeys = {
                getCiphers()
                    .first()
                    .toGpgRevocationKeyCandidates()
            },
            expirationService = gpgKeyExpirationService,
            userIdReplacementService = gpgUserIdReplacementService,
            userIdUpdateService = gpgUserIdUpdateService,
            userIdRevocationService = gpgUserIdRevocationService,
        )

        suspend fun showImportConflict() {
            val msg = createGpgKeyImportToast(
                title = translate(Res.string.key_import_failed_title, translate(Res.string.protocol_gpg)),
                text = translate(Res.string.gpg_key_import_error_key_changed),
            )
            showMessage.copy(msg)
        }

        suspend fun publishImportedKey(
            snapshot: GpgKeyMutationGuard.Snapshot,
            imported: GeneratedGpgKey,
        ) {
            when (
                val prepared = withContext(Dispatchers.Default) {
                    gpgKeyEditorImportReconciler(snapshot.key, imported)
                }
            ) {
                is GpgKeyEditorImportResult.Error -> {
                    if (!keyMutations.isCurrent(snapshot)) {
                        showImportConflict()
                        return
                    }
                    val msg = createLocalizedGpgKeyEditorImportErrorToast(prepared.reason)
                    showMessage.copy(msg)
                }

                is GpgKeyEditorImportResult.Success -> {
                    if (!keyMutations.commitReplacement(snapshot, prepared.key)) {
                        showImportConflict()
                        return
                    }
                    showMessage.copy(
                        ToastMessage(
                            type = ToastMessage.Type.SUCCESS,
                            title = translate(Res.string.key_import_success_title, translate(Res.string.protocol_gpg)),
                        ),
                    )
                }
            }
        }

        suspend fun importGpgKey(request: GpgKeyImportRequest): GpgKeyImportResult = withContext(Dispatchers.Default) {
            gpgKeyImportService.import(request)
        }

        suspend fun onImportKeyWithPassphrase(
            result: GpgKeyImportResult.NeedsPassphrase,
            fileName: String?,
            content: ByteArray,
            snapshot: GpgKeyMutationGuard.Snapshot,
        ) {
            suspend fun isCurrent(): Boolean = keyMutations.isCurrent(snapshot)
                .also { current -> if (!current) showImportConflict() }

            importGpgKeyWithPassphrases(
                initial = result,
                importGpgKey = { passphrases ->
                    importGpgKey(
                        GpgKeyImportRequest(
                            content = content,
                            fileName = fileName,
                            passphrases = passphrases,
                        ),
                    )
                },
                promptPassphrase = { formatLabel, invalid ->
                    if (isCurrent()) {
                        awaitGpgKeyPassphrase(
                            confirmationRouteFactory = confirmationRouteFactory,
                            key = "$id.passphrase",
                            formatLabel = formatLabel,
                            invalid = invalid,
                        )
                    } else {
                        null
                    }
                },
                promptComponentPassphrases = { components, invalidFingerprints ->
                    if (isCurrent()) {
                        awaitGpgKeyComponentPassphrases(
                            confirmationRouteFactory = confirmationRouteFactory,
                            keyPrefix = "$id.passphrase",
                            components = components,
                            invalidFingerprints = invalidFingerprints,
                        )
                    } else {
                        null
                    }
                },
                onSuccess = { importedGpgKey ->
                    publishImportedKey(snapshot, importedGpgKey)
                },
                onError = { reason ->
                    val msg = createLocalizedGpgKeyImportErrorToast(reason)
                    showMessage.copy(msg)
                },
            )
        }

        // A dropped key arrives as a copy only this import needs.
        suspend fun onImportKey(info: FilePickerResult) = fileService.useDroppedCopy(info.uri.toString()) {
            val snapshot = keyMutations.snapshot()
            handleGpgKeyFileImport(
                info = info,
                readBytes = textService::readFromFileAsBytes,
                importGpgKey = ::importGpgKey,
                onSuccess = { importedGpgKey ->
                    publishImportedKey(snapshot, importedGpgKey)
                },
                onNeedsPassphrase = { result, fileName, content ->
                    onImportKeyWithPassphrase(
                        result = result,
                        fileName = fileName,
                        content = content,
                        snapshot = snapshot,
                    )
                },
                onImportError = { reason ->
                    val msg = createLocalizedGpgKeyImportErrorToast(reason)
                    showMessage.copy(msg)
                },
                onReadError = {
                    val msg = createLocalizedGpgKeyImportReadErrorToast()
                    showMessage.copy(msg)
                },
            )
        }

        fun requestImportKey() {
            if (keyMutationCoordinator.inProgress.value) {
                return
            }
            val intent = FilePickerIntent.OpenDocument(
                mimeTypes = FilePickerIntent.mimeTypesAll,
            ) { info ->
                if (info == null) {
                    return@OpenDocument
                }

                screenScope.launch {
                    onImportKey(info)
                }
            }
            filePickerIntentSink.emit(intent)
        }

        suspend fun showExpirationError(reason: GpgKeyExpirationError? = null) = showMessage.copy(
            createLocalizedGpgKeyExpirationFailureToast(reason),
        )

        suspend fun updateExpiration(
            snapshot: GpgKeyMutationGuard.Snapshot,
            change: GpgKeyExpirationChange,
        ) {
            when (
                val outcome = keyMutationCoordinator.updateExpiration(
                    snapshot = snapshot,
                    change = change,
                )
            ) {
                DraftGpgKeyMutationOutcome.Busy -> Unit

                DraftGpgKeyMutationOutcome.Conflict,
                DraftGpgKeyMutationOutcome.Failed,
                DraftGpgKeyMutationOutcome.Unsupported,
                -> showExpirationError()

                is DraftGpgKeyMutationOutcome.Complete -> when (val result = outcome.result) {
                    is GpgKeyExpirationResult.Success -> showMessage.copy(
                        ToastMessage(
                            type = ToastMessage.Type.SUCCESS,
                            title = translate(Res.string.gpg_key_expiry_success_title),
                            text = translate(Res.string.gpg_key_expiry_success_message),
                        ),
                    )

                    is GpgKeyExpirationResult.Error -> showExpirationError(result.reason)
                }
            }
        }

        suspend fun formatExpiration(expiresAt: Instant?): String = expiresAt
            ?.toLocalDateTime(TimeZone.currentSystemDefault())
            ?.date
            ?.let(dateFormatter::formatDateMedium)
            ?: translate(Res.string.gpg_key_expiry_never)

        suspend fun requestExpirationChange(
            expectedKey: GeneratedGpgKey,
            keyInfo: GpgPublicKeyInfo,
        ) {
            if (keyMutationCoordinator.inProgress.value) {
                return
            }
            val snapshot = keyMutations.snapshot()
            if (snapshot.key != expectedKey) {
                showExpirationError()
                return
            }
            requestGpgKeyExpirationChange(
                keyInfo = keyInfo,
            ) { change ->
                screenScope.launch {
                    updateExpiration(snapshot, change)
                }
            }
        }

        suspend fun createExpirationDecor(
            value: GeneratedGpgKey,
            keyInfo: Loadable<GpgPublicKeyInfo?>,
            updateInProgress: Boolean,
        ): GpgKeyFieldState.SupportingRow? {
            val publicKeyArmored = value.publicKeyArmored
            val loadedKeyInfo = (keyInfo as? Loadable.Ok)?.value
            return when {
                publicKeyArmored.isBlank() || keyInfo == Loadable.Loading -> null

                loadedKeyInfo == null -> GpgKeyFieldState.SupportingRow(
                    value = translate(Res.string.gpg_key_expiry_unknown),
                    text = translate(
                        if (gpgPublicKeyParser.isSupported) {
                            Res.string.gpg_key_expiry_key_unreadable
                        } else {
                            Res.string.gpg_key_expiry_unavailable
                        },
                    ),
                )

                else -> {
                    val canEdit = value.canEditCertificate &&
                        gpgKeyExpirationService.isSupported &&
                        !loadedKeyInfo.revoked &&
                        !updateInProgress
                    val supportingText = when {
                        !value.canEditCertificate ->
                            translate(Res.string.gpg_key_expiry_private_key_required)

                        !gpgKeyExpirationService.isSupported ->
                            translate(Res.string.gpg_key_expiry_unavailable)

                        loadedKeyInfo.revoked ->
                            translate(Res.string.gpg_key_expiry_revoked_message)

                        loadedKeyInfo.expiresAt?.let { it <= Clock.System.now() } == true ->
                            translate(Res.string.expired)

                        else -> null
                    }
                    GpgKeyFieldState.SupportingRow(
                        value = formatExpiration(loadedKeyInfo.expiresAt),
                        text = supportingText,
                        onClick = if (canEdit) {
                            {
                                screenScope.launch {
                                    requestExpirationChange(value, loadedKeyInfo)
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        val userIds = GpgUserIdsStateProducer(
            scope = screenScope,
            mutations = keyMutations,
            coordinator = keyMutationCoordinator,
            translator = this,
            formatDateTime = dateFormatter::formatDateTimeWithSeconds,
        )

        val parsedKeyFlow = sink.withLatestAsyncDecoration { value ->
            // The secret certificate retains local-only identity history that an
            // ordinary public export intentionally withholds.
            value.privateKeyArmored.ifBlank { value.publicKeyArmored }
                .takeIf { it.isNotBlank() }
                ?.let { keyMaterial ->
                    withContext(Dispatchers.Default) {
                        gpgPublicKeyParser.parsePrimaryKeyInfo(
                            armored = keyMaterial,
                            fingerprint = value.fingerprint,
                        )
                    }
                }
        }
        val stateItem = combine(
            parsedKeyFlow,
            keyMutationCoordinator.inProgress,
            userIds.editor,
        ) { (value, keyInfo), updateInProgress, editor ->
            val info = (keyInfo as? Loadable.Ok)?.value
            GpgKeyFieldState(
                gpgKey = value,
                expiration = createExpirationDecor(
                    value = value,
                    keyInfo = keyInfo,
                    updateInProgress = updateInProgress,
                ),
                identityManagement = if (value.publicKeyArmored.isNotBlank()) {
                    GpgKeyFieldState.SupportingRow(
                        value = info?.userIdDetails?.firstOrNull { it.primary }?.userId,
                        text = info?.let {
                            val count = it.userIdDetails.size
                            translate(Res.plurals.gpg_user_ids_count_plural, count, count)
                        },
                        onClick = (userIds::open).takeUnless { updateInProgress },
                    )
                } else {
                    null
                },
                userIds = userIds.state(
                    key = value,
                    info = info,
                    loading = keyInfo == Loadable.Loading,
                    busy = updateInProgress,
                    editor = editor,
                ),
                enabled = !updateInProgress,
                onChange = {
                    if (!keyMutationCoordinator.inProgress.value) {
                        keyMutations.replace(it)
                    }
                },
                onImport = ::requestImportKey,
            )
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                initialValue = GpgKeyFieldState(
                    onChange = {
                        // Do nothing
                    },
                    onImport = ::requestImportKey,
                ),
            )
        val item = EditorItem.GpgKey(
            id = id,
            fileDrop = FileDrop(
                text = translate(Res.string.gpg_key_import_drop_here),
                onFileDrop = { info ->
                    if (!keyMutationCoordinator.inProgress.value) {
                        screenScope.launch {
                            onImportKey(info)
                        }
                    } else {
                        appScope.launch {
                            fileService.deleteDroppedCopy(info.uri.toString())
                        }
                    }
                },
            ),
            state = stateItem,
        )
        Triple(item, sink, keyMutationCoordinator.inProgress)
    }
    return GpgKeySection(
        capture = {
            if (keyMutationInProgress.value) {
                null
            } else {
                keySink.value.let { key ->
                    CreateRequest.GpgKey(
                        privateKeyArmored = key.privateKeyArmored,
                        publicKeyArmored = key.publicKeyArmored,
                        fingerprint = key.fingerprint,
                        metadata = key.metadata?.takeIf { it.isCanonical },
                    )
                }
            }
        },
        saveEnabled = keyMutationInProgress
            .map { inProgress -> !inProgress }
            .distinctUntilChanged(),
        items = listOfNotNull<EditorItem>(
            gpgKey,
        ),
    )
}
