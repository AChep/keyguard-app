package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSink
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSource
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.MissingImportAttachmentException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Keep the original failure for rollback, cancellation and the specific error message. */
internal inline fun <T> withItemFailure(
    index: Int,
    noinline report: ((Int) -> Unit)?,
    block: () -> T,
): T {
    if (report == null) return block()
    return runCatchingNonFatal(block).onFailure { report(index) }.getOrThrow()
}

/**
 * Reads may run concurrently or fail after the last file. Attribute only a
 * single failed or missing reference with one unambiguous owner.
 */
internal suspend fun <T> ImportAttachmentSource.extractForImport(
    refs: Set<String>,
    plan: ImportPlan,
    report: ((Int) -> Unit)?,
    sink: ImportAttachmentSink<T>,
): Map<String, T> {
    if (report == null) return extract(refs, sink)
    fun reportOwner(ref: String) {
        plan.items.indices.singleOrNull { index ->
            plan.items[index].attachments.any { it.ref == ref }
        }?.let(report)
    }

    // The source may rethrow a different exception when it joins its readers.
    val failed = MutableStateFlow(emptySet<String>())
    return runCatchingNonFatal {
        extract(refs) { ref, input ->
            runCatchingNonFatal { sink.write(ref, input) }
                .onFailure { failed.update { it + ref } }
                .getOrThrow()
        }
    }.onFailure { error ->
        val ref = when (error) {
            is MissingImportAttachmentException -> refs.elementAtOrNull(error.refIndex)
            else -> failed.value.singleOrNull()
        }
        ref?.let(::reportOwner)
    }.onSuccess { files ->
        refs.firstOrNull { it !in files }?.let(::reportOwner)
    }.getOrThrow()
}
