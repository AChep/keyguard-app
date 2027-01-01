package com.artemchep.keyguard.feature.attachmentpreview

import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.filepicker.PickedDocument
import com.artemchep.keyguard.util.io.spool.copyTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Keeps picker cancellation, failed writes, and completed publication distinct. */
@Suppress("TooGenericExceptionCaught") // Always release staging; cancellation and fatal failures propagate.
internal suspend fun saveAttachmentArchiveExport(
    export: AttachmentPreviewExport,
    fileService: FileService,
    onCleanupFailure: suspend () -> Unit,
    selectDestination: suspend () -> FilePickerResult?,
) {
    var outcome = AttachmentPreviewExportOutcome.Cancelled
    var destination: PickedDocument? = null
    try {
        val selected = selectDestination() ?: return
        destination = PickedDocument(selected, fileService)
        withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            export.withSource { source ->
                destination.write(context) { sink ->
                    source.copyTo(sink, checkCancellation = context::ensureActive)
                }
                // Record publication here: cancellation can discard withContext's return value.
                outcome = AttachmentPreviewExportOutcome.Saved
            }
        }
    } catch (e: Throwable) {
        if (outcome != AttachmentPreviewExportOutcome.Saved && e !is CancellationException) {
            outcome = AttachmentPreviewExportOutcome.Failed
        }
        e.throwIfFatalOrCancellation()
    } finally {
        withContext(NonCancellable) {
            try {
                if (outcome != AttachmentPreviewExportOutcome.Saved) {
                    destination?.discard(onCleanupFailure)
                }
            } finally {
                try {
                    withContext(Dispatchers.IO) { export.close() }
                } catch (e: Throwable) {
                    outcome = AttachmentPreviewExportOutcome.Failed
                    e.throwIfFatalOrCancellation()
                } finally {
                    export.finish(outcome)
                }
            }
        }
    }
}
