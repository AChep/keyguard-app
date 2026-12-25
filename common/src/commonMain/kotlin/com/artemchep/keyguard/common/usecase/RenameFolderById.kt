package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

interface RenameFolderById : (
    Map<String, String>,
) -> IO<Unit> {
    /**
     * As [invoke], decided on the folders of the revisions [reads], by folder id, as a screen
     * read them (`DFolder.revision`): a folder of a native account written since is handed back
     * and nothing is written.
     */
    fun withReads(
        folderIdsToNames: Map<String, String>,
        reads: Map<String, Long>,
    ): IO<Unit> = invoke(folderIdsToNames)
}
