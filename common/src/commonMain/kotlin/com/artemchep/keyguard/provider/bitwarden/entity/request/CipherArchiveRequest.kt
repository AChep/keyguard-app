package com.artemchep.keyguard.provider.bitwarden.entity.request

import kotlinx.serialization.Serializable

@Serializable
data class CipherArchiveRequest(
    val ids: List<String>,
)
