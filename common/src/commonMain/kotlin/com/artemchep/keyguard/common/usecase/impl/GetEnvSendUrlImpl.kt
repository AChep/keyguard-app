package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.text.url
import com.artemchep.keyguard.common.usecase.GetEnvSendUrl
import com.artemchep.keyguard.common.usecase.SendUrlRequest

class GetEnvSendUrlImpl(
    private val base64Service: Base64Service,
) : GetEnvSendUrl {
    override fun invoke(request: SendUrlRequest): IO<String> = ioEffect {
        val baseUrl = requireNotNull(request.baseUrl) { "Missing Send endpoint." }
        require(request.accessId.isNotEmpty()) { "Missing Send access ID." }
        buildString {
            append(baseUrl)
            append(request.accessId)
            append('/')
            request.keyBase64?.let { append(base64Service.url(it)) }
        }
    }
}
