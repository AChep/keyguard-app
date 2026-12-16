package com.artemchep.keyguard.copy

import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.dirs.DirsService
import com.artemchep.keyguard.common.service.download.DownloadAttachmentSourceLoader
import com.artemchep.keyguard.common.service.export.ExportVaultDataService
import com.artemchep.keyguard.common.service.export.KdbxExportService
import com.artemchep.keyguard.common.service.export.awaitExportNotification
import com.artemchep.keyguard.common.service.export.impl.ExportManagerBase
import com.artemchep.keyguard.common.service.session.VaultSessionLocker
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.DownloadAttachmentMetadata
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.util.zip.ZipService
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ExportManagerImpl(

    windowCoroutineScope: WindowCoroutineScope,
    cryptoGenerator: CryptoGenerator,
    exportVaultDataService: ExportVaultDataService,
    kdbxExportService: KdbxExportService,
    dirsService: DirsService,
    zipService: ZipService,
    dateFormatter: DateFormatter,
    downloadSourceLoader: DownloadAttachmentSourceLoader,
    downloadAttachmentMetadata: DownloadAttachmentMetadata,
    vaultSessionLocker: VaultSessionLocker,
    private val showMessage: ShowMessage,
    private val context: LeContext,
) : ExportManagerBase(
    windowCoroutineScope = windowCoroutineScope,
    cryptoGenerator = cryptoGenerator,
    exportVaultDataService = exportVaultDataService,
    kdbxExportService = kdbxExportService,
    dirsService = dirsService,
    zipService = zipService,
    dateFormatter = dateFormatter,
    downloadSourceLoader = downloadSourceLoader,
    downloadAttachmentMetadata = downloadAttachmentMetadata,
    vaultSessionLocker = vaultSessionLocker,
    onLaunch = { exportId ->
        GlobalScope.launch {
            val result = getProgressFlowByExportId(exportId)
                .first()
                ?.awaitExportNotification() ?: return@launch
            result.result.fold(
                ifLeft = { e ->
                    val translator = TranslatorScope.of(context)
                    val message = ToastMessage(
                        title = textResource(Res.string.exportaccount_export_failure, context),
                        text = getErrorReadableMessage(e, translator).run { text ?: title },
                        type = ToastMessage.Type.ERROR,
                    )
                    showMessage.copy(message)
                },
                ifRight = {
                    val message = ToastMessage(
                        title = textResource(Res.string.exportaccount_export_success, context),
                        type = ToastMessage.Type.SUCCESS,
                    )
                    showMessage.copy(message)
                },
            )
        }
    },
)
