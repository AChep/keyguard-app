package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.service.staging.SpoolLimits
import com.artemchep.keyguard.common.service.staging.StagingPurpose
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.util.io.spool.ByteSnapshot
import com.artemchep.keyguard.util.io.spool.buildSnapshot
import kotlinx.io.IOException
import kotlinx.io.Sink

/**
 * Stages a backup object for an upload that needs its length and a body
 * that it can replay. [uploadLimit] names the limit in the error, such as
 * "S3 single-upload".
 */
internal suspend fun StagingSpoolFactory.stageBackupObject(
    uploadLimit: String,
    write: suspend (Sink) -> Unit,
): ByteSnapshot = create(
    purpose = StagingPurpose.BackupObjectUpload,
    limits = SpoolLimits(
        memoryBytes = MAX_IN_MEMORY_UPLOAD_BYTES,
        maximumBytes = MAX_UPLOAD_BYTES,
    ),
    limitExceeded = { limit ->
        IOException("Backup object exceeds the $uploadLimit limit of $limit bytes")
    },
).buildSnapshot { sink -> write(sink) }

private const val MAX_IN_MEMORY_UPLOAD_BYTES = 8L * 1024L * 1024L

/** The largest object a single S3 PUT may upload; Google Drive and WebDAV allow more. */
private const val MAX_UPLOAD_BYTES = 5L * 1024L * 1024L * 1024L
