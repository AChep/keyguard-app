package com.artemchep.keyguard.common.usecase

interface CipherUnsecureUrlCheck : (String) -> Boolean {
    /** A cheap rejection before looking up or storing a per-cipher report. */
    fun isCandidate(url: String): Boolean = true
}
