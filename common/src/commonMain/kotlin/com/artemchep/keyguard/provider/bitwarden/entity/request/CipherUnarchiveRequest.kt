package com.artemchep.keyguard.provider.bitwarden.entity.request

import kotlinx.serialization.Serializable

@Serializable
data class CipherUnarchiveRequest(
    val ids: List<String>,
)
