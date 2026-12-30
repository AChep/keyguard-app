package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.browser.ItemReceive
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.PickedDocument
import com.artemchep.keyguard.feature.filepicker.rememberDocumentSavePicker
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.attachment_archive_error_export
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.koin.compose.koinInject

@Composable
internal fun rememberReceiveSave(owner: ItemReceive): ((Int) -> Unit)? {
    val picker = rememberDocumentSavePicker()
    val messages: ShowMessage = koinInject()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    if (busy) return null
    return save@{ index ->
        if (busy) return@save
        val file = owner.state.value.files.getOrNull(index) ?: return@save
        busy = true
        scope.launch {
            try {
                runCatchingUnlessCancelled {
                    val selected = picker.select(file.name) ?: return@runCatchingUnlessCancelled
                    saveReceivedFile(selected, picker.fileService, picker::cleanupFailure) { owner.attachment(index) }
                }.onFailure {
                    messages.copy(
                        ToastMessage(
                            type = ToastMessage.Type.ERROR,
                            title = getString(Res.string.attachment_archive_error_export),
                        ),
                    )
                }
            } finally {
                busy = false
            }
        }
    }
}

/** Re-check ownership after the picker returns. Only the chosen export uses the platform's document writer. */
internal suspend fun saveReceivedFile(
    destination: FilePickerResult,
    files: FileService,
    onCleanupFailure: suspend () -> Unit,
    attachment: () -> ByteArray?,
) {
    val document = PickedDocument(destination, files)
    var saved = false
    try {
        val bytes = attachment() ?: return
        try {
            withContext(Dispatchers.IO) {
                document.write(currentCoroutineContext()) { it.write(bytes) }
                saved = true
            }
        } finally {
            bytes.fill(0)
        }
    } finally {
        if (!saved) document.discard(onCleanupFailure)
    }
}
