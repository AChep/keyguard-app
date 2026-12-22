package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.service.browser.BrowserPage
import com.artemchep.keyguard.provider.bitwarden.api.builder.ensureSuffix

internal fun String.relayBaseUrlOrNull(): String? {
    val url = BrowserPage.parse(this)?.url ?: return null
    val valid = url.user == null && url.password == null &&
            url.host.none { it.isWhitespace() } && '?' !in this && '#' !in this
    return url.toString().trimEnd('/').takeIf { valid }
}

internal fun Map<String, String>.relayEndpoint(defaultBaseUrl: String, path: String): String {
    val baseUrl = this[KEY_BASE_URL].trimmedOrNull() ?: defaultBaseUrl
    return baseUrl.ensureSuffix("/") + path
}
