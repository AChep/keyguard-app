package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.CipherFieldSwitchToggleRequest

interface CipherFieldSwitchToggle : (
    Map<String, List<CipherFieldSwitchToggleRequest>>,
) -> IO<Unit> {
    /**
     * As [invoke], decided on the rows of the revisions [reads], by cipher id, as a screen
     * read them: a row of a native account written since is handed back.
     */
    fun withReads(
        cipherIdsToRequests: Map<String, List<CipherFieldSwitchToggleRequest>>,
        reads: Map<String, Long>,
    ): IO<Unit> = invoke(cipherIdsToRequests)
}
