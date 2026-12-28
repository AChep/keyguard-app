package com.artemchep.keyguard.provider.bitwarden.upload

import com.artemchep.keyguard.util.io.LocalPath
import com.artemchep.keyguard.util.io.source
import kotlinx.io.Source
import kotlinx.io.buffered

/** A request can be retried. Each invocation must start at byte zero without copying the file. */
class PendingUploadContent(
    val size: Long,
    val openSource: () -> Source,
) {
    internal constructor(size: Long, path: LocalPath) : this(size, { path.source().buffered() })
}

interface PendingUploadLocationResolver {
    fun reference(
        scope: PendingUploadScope,
        fileName: String,
        path: LocalPath,
    ): PendingUploadRef

    fun resolve(ref: PendingUploadRef): LocalPath

    suspend fun content(
        upload: PendingUploadFile,
        scope: PendingUploadScope,
    ): PendingUploadContent = PendingUploadContent(upload.encryptedSize, resolve(upload.ref))

    /** Called before any orphan deletion. An invalid reference aborts the namespace sweep. */
    fun sweepPath(
        ref: PendingUploadRef,
        scope: PendingUploadScope,
    ): LocalPath = resolve(ref)
}

internal object AbsolutePendingUploadLocations : PendingUploadLocationResolver {
    override fun reference(
        scope: PendingUploadScope,
        fileName: String,
        path: LocalPath,
    ) = PendingUploadRef(path.value)

    override fun resolve(ref: PendingUploadRef): LocalPath = ref.absolutePath()
}
