package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

interface RemoveFolderById : (
    Set<String>,
    RemoveFolderById.OnCiphersConflict,
) -> IO<Unit> {
    enum class OnCiphersConflict {
        IGNORE,
        TRASH,
    }

    /**
     * As [invoke], decided on the folders of the revisions [reads], by folder id, as a screen
     * read them (`DFolder.revision`): a folder of a native account written since is handed back
     * and nothing is written.
     */
    fun withReads(
        folderIds: Set<String>,
        onCiphersConflict: OnCiphersConflict,
        reads: Map<String, Long>,
    ): IO<Unit> = invoke(folderIds, onCiphersConflict)
}
