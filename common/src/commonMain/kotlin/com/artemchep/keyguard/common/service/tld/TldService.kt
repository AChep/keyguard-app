package com.artemchep.keyguard.common.service.tld

import com.artemchep.keyguard.common.io.IO

interface TldService {
    val version: String

    fun getDomainName(host: String): IO<String>

    /**
     * The registrable domain of [host], or `null` when no public suffix
     * matches it, which tells a domain from any other name.
     *
     * The default answers as [getDomainName] does, which never returns
     * `null`. It exists for the test doubles that model only
     * [getDomainName]; the real implementation overrides it.
     */
    fun getDomainNameOrNull(host: String): IO<String?> = getDomainName(host)
}
