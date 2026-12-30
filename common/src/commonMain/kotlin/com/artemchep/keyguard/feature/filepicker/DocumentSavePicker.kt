package com.artemchep.keyguard.feature.filepicker

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.file.AtomicFileWriteOutcome
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.attachment_archive_error_export_cleanup
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.Sink
import org.jetbrains.compose.resources.getString
import org.koin.compose.koinInject
import kotlin.coroutines.CoroutineContext

@Composable
internal fun rememberDocumentSavePicker(): DocumentSavePicker {
    val events = remember { EventFlow<FilePickerIntent<*>>() }
    val files: FileService = koinInject()
    val messages: ShowMessage = koinInject()
    val window: WindowCoroutineScope = koinInject()
    FilePickerEffect(events)
    return remember(events, files, messages, window) { DocumentSavePicker(events, files, messages, window) }
}

internal class DocumentSavePicker(
    private val events: EventFlow<FilePickerIntent<*>>,
    val fileService: FileService,
    private val messages: ShowMessage,
    private val window: WindowCoroutineScope,
) {
    suspend fun select(name: String) = selectNewDocument(name, events::emit) { abandoned ->
        window.launch(start = CoroutineStart.UNDISPATCHED) {
            PickedDocument(abandoned, fileService).discard(::cleanupFailure)
        }
    }

    suspend fun cleanupFailure() {
        messages.copy(
            ToastMessage(
                type = ToastMessage.Type.ERROR,
                title = getString(Res.string.attachment_archive_error_export_cleanup),
            ),
        )
    }
}

internal class PickedDocument(
    private val destination: FilePickerResult,
    private val fileService: FileService,
) {
    private val uri = destination.uri.toString()
    private var emptyBeforeWrite: Boolean? = null

    fun write(
        context: CoroutineContext,
        write: (Sink) -> Unit,
    ) {
        context.ensureActive()
        val result = fileService.atomicWriteToFile(uri) { sink ->
            write(sink)
            sink.flush()
            context.ensureActive()
        }
        if (result == AtomicFileWriteOutcome.Unsupported) {
            // Only a create-document result authorizes an in-place write. Never fall back after an atomic failure.
            if (!destination.created) throw IOException("Destination does not support atomic saving")
            val empty = isEmpty()
            context.ensureActive()
            emptyBeforeWrite = empty
            fileService.writeToFile(uri).use(write)
        }
    }

    suspend fun discard(onCleanupFailure: suspend () -> Unit) {
        if (!destination.created) return
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                // Android can return an existing document after a confirmed replacement.
                // Only remove a known empty placeholder or our partial write into one.
                if (emptyBeforeWrite ?: isEmpty()) {
                    val deleted = runCatchingNonFatal { fileService.delete(uri) }.getOrDefault(false)
                    if (!deleted) onCleanupFailure()
                }
            }
        }
    }

    private fun isEmpty() = runCatchingNonFatal { fileService.metadata(uri)?.size == 0L }.getOrDefault(false)
}

/** A late picker result may still have created a placeholder after the screen closed. */
internal suspend fun selectNewDocument(
    name: String,
    launchPicker: (FilePickerIntent.NewDocument) -> Unit,
    onAbandoned: (FilePickerResult) -> Unit,
): FilePickerResult? = suspendCancellableCoroutine { continuation ->
    launchPicker(
        FilePickerIntent.NewDocument(name, writeUriPermission = true) { result ->
            continuation.resume(result) { _, abandoned, _ -> abandoned?.let(onAbandoned) }
        },
    )
}
