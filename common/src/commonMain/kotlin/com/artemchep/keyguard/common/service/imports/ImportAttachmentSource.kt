package com.artemchep.keyguard.common.service.imports

/**
 * Reads the attachments of the source an import plan came from: the file of
 * every ref goes to the sink once per call.
 */
interface ImportAttachmentSource {
    suspend fun <T> extract(
        refs: Set<String>,
        sink: ImportAttachmentSink<T>,
    ): Map<String, T>
}

/** A missing file by position in the requested refs. File names can contain vault data. */
internal class MissingImportAttachmentException(
    val refIndex: Int,
) : IllegalStateException("An attachment is missing from the import source.")

internal fun Set<String>.checkExtracted(files: Map<String, *>) {
    val missing = indexOfFirst { it !in files }
    if (missing >= 0) throw MissingImportAttachmentException(missing)
}
