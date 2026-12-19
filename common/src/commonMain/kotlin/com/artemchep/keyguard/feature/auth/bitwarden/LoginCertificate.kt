package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.auth.certificate.chooseSystemClientCertificate
import com.artemchep.keyguard.feature.auth.certificate.importClientCertificate
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsCertificateMetadata
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsService
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsSystemStore
import com.artemchep.keyguard.provider.bitwarden.transport.describeFlow
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val KEY_SERVER_CUSTOM_MTLS = "login.server.custom.mtls"

internal class LoginCertificate(
    val current: StateFlow<ServerEnv.MutualTls?>,
    val verified: StateFlow<ServerEnv.MutualTls?>,
    val item: LoginStateItem.MutualTls,
    val picker: Flow<FilePickerIntent<*>>,
)

private class MutualTlsUiState(
    val certificate: ServerEnv.MutualTls?,
    val certificateMetadata: LoginStateItem.MutualTls.CertificateMetadata?,
)

@OptIn(ExperimentalCoroutinesApi::class)
private fun RememberStateFlowScope.describeCertificate(
    mutualTlsSink: StateFlow<ServerEnv.MutualTls?>,
    dateFormatter: DateFormatter,
    mutualTlsService: MutualTlsService,
): StateFlow<MutualTlsUiState> {
    suspend fun MutualTlsCertificateMetadata.toLoginMetadata() = LoginStateItem.MutualTls.CertificateMetadata(
        displayName = displayName,
        issuerText = translate(Res.string.client_certificate_issuer, issuerName),
        expiresText = translate(
            Res.string.client_certificate_expires,
            dateFormatter.formatDate(expiresAt),
        ),
    )

    return mutualTlsSink
        .flatMapLatest { certificate ->
            mutualTlsService.describeFlow(certificate)
                .map { metadata ->
                    MutualTlsUiState(
                        certificate = certificate,
                        certificateMetadata = metadata?.toLoginMetadata(),
                    )
                }
                .catch { e ->
                    e.throwIfFatalOrCancellation()
                    emit(MutualTlsUiState(certificate = certificate, certificateMetadata = null))
                }
        }
        .stateIn(screenScope, SharingStarted.Eagerly, MutualTlsUiState(null, null))
}

internal suspend fun RememberStateFlowScope.loginCertificate(
    initial: ServerEnv.MutualTls?,
    envReadOnlyFlow: Flow<Boolean>,
    dateFormatter: DateFormatter,
    fileService: FileService,
    mutualTlsService: MutualTlsService,
    mutualTlsSystemStore: MutualTlsSystemStore?,
    confirmationRouteFactory: ConfirmationRouteFactory,
): LoginCertificate {
    val mutualTlsSink = MutableStateFlow(initial)
    val filePickerIntentFlow = EventFlow<FilePickerIntent<*>>()

    var mutualTlsImportJob: Job? = null

    fun clearMutualTlsImportState() {
        mutualTlsImportJob?.cancel()
        mutualTlsSink.value = null
    }

    fun importMutualTlsFile(info: FilePickerResult) {
        mutualTlsImportJob?.cancel()
        mutualTlsImportJob = screenScope.launch {
            val result = importClientCertificate(
                info = info,
                fileService = fileService,
                mutualTlsService = mutualTlsService,
                confirmationRouteFactory = confirmationRouteFactory,
            ) ?: return@launch
            mutualTlsSink.value = result.imported
            message(
                ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = translate(Res.string.addaccount_mutual_tls_status_imported),
                    text = result.metadata.displayName,
                ),
            )
        }
    }

    fun onMutualTlsImport() {
        val intent = FilePickerIntent.OpenDocument(
            mimeTypes = FilePickerIntent.mimeTypesPkcs12,
            readUriPermission = false,
        ) { info ->
            if (info != null) importMutualTlsFile(info)
        }
        filePickerIntentFlow.emit(intent)
    }

    val onMutualTlsChooseSystem: (() -> Unit)? = mutualTlsSystemStore?.let { store ->
        // lambda
        {
            mutualTlsImportJob?.cancel()
            mutualTlsImportJob = screenScope.launch {
                chooseSystemClientCertificate(store, mutualTlsSink.value)
                    ?.let { mutualTlsSink.value = it }
            }
        }
    }

    val mutualTlsUiStateFlow = describeCertificate(mutualTlsSink, dateFormatter, mutualTlsService)
    val mutualTlsItem = LoginStateItem.MutualTls(
        id = KEY_SERVER_CUSTOM_MTLS,
        state = combine(
            mutualTlsUiStateFlow,
            envReadOnlyFlow,
        ) { importState, readOnly ->
            val exists = importState.certificate != null
            val canImport = !readOnly && !CurrentPlatform.hasWatch()
            LoginStateItem.MutualTls.State(
                certificateMetadata = importState.certificateMetadata,
                certificate = importState.certificate,
                onPickFile = ::onMutualTlsImport
                    .takeIf { canImport },
                onFileDrop = ::importMutualTlsFile
                    .takeIf { canImport },
                systemStore = onMutualTlsChooseSystem != null,
                onChooseSystem = onMutualTlsChooseSystem
                    .takeIf { canImport },
                onClearFile = if (readOnly || !exists) {
                    null
                } else {
                    // lambda
                    {
                        clearMutualTlsImportState()
                    }
                },
            )
        }
            .persistingStateIn(screenScope, SharingStarted.Lazily),
    )
    val verified = mutualTlsUiStateFlow.map { state ->
        state.certificate?.takeIf { state.certificateMetadata != null }
    }.stateIn(screenScope, SharingStarted.Eagerly, null)
    return LoginCertificate(mutualTlsSink, verified, mutualTlsItem, filePickerIntentFlow)
}
