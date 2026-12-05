package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadWriter
import kotlinx.coroutines.flow.Flow

/**
 * Reads the offline copies of attachments in the vault session, with the
 * key from the vault. A copy that turns out to be invalid is forgotten and
 * fetched again, and the read falls back to the real source once.
 */
interface OfflineAttachmentReader {
    /**
     * Writes the plaintext of the copy into the [writer]. A writer that
     * publishes a file publishes nothing before all of the copy is verified,
     * and a sink gets the copy only once all of it was verified. The fallback
     * to the real source never follows a part of the copy.
     */
    fun fileLoader(
        request: DownloadAttachmentRequestData,
        writer: DownloadWriter,
    ): Flow<DownloadProgress>
}
