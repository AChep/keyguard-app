package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator

private const val ALIAS_LENGTH = 8
private const val ALIAS_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

internal fun CryptoGenerator.generateRelayLocalPart(): String = buildString(ALIAS_LENGTH) {
    repeat(ALIAS_LENGTH) {
        append(ALIAS_CHARS[random(ALIAS_CHARS.indices)])
    }
}
