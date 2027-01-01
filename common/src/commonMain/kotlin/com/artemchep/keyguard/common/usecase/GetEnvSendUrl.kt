package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

/** Only the inputs to the public URL. Never log or persist the key. */
data class SendUrlRequest(
    val baseUrl: String?,
    val accessId: String,
    val keyBase64: String?,
) {
    override fun toString() = "SendUrlRequest(redacted)"
}

interface GetEnvSendUrl : (SendUrlRequest) -> IO<String>
