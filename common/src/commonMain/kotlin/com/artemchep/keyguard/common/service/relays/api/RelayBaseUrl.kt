package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.service.browser.BrowserPage

internal fun String.relayBaseUrlOrNull(): String? {
    val url = BrowserPage.parse(this)?.url ?: return null
    val valid = url.user == null && url.password == null &&
            url.host.none { it.isWhitespace() } && '?' !in this && '#' !in this
    return url.toString().trimEnd('/').takeIf { valid }
}
