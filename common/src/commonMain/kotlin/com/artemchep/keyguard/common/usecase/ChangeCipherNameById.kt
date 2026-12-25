package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

interface ChangeCipherNameById : (
    Map<String, String>,
) -> IO<Unit> {
    /**
     * As [invoke], decided on the rows of the revisions [reads], by cipher id, as a screen
     * read them: a row of a native account written since is handed back.
     */
    fun withReads(
        cipherIdsToNames: Map<String, String>,
        reads: Map<String, Long>,
    ): IO<Unit> = invoke(cipherIdsToNames)
}
