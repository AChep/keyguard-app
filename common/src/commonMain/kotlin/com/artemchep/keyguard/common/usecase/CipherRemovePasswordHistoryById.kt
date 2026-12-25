package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

interface CipherRemovePasswordHistoryById : (
    String,
    List<String>,
) -> IO<Unit> {
    /**
     * As [invoke], decided on the row of the [revision] the list was read from: a row of a
     * native account written since is handed back.
     */
    fun withRead(
        cipherId: String,
        passwordIds: List<String>,
        revision: Long,
    ): IO<Unit> = invoke(cipherId, passwordIds)
}
