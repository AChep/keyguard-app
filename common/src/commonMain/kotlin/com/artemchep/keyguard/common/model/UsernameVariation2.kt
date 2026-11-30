package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.feature.favicon.GravatarUrl

sealed interface UsernameVariation2 {
    data class Email(
        val gravatarUrl: GravatarUrl? = null,
    ) : UsernameVariation2

    data object Username : UsernameVariation2

    data object Phone : UsernameVariation2

    data object Ssid : UsernameVariation2

    companion object {
        val default get() = Username

        suspend fun of(
            getGravatarUrl: GetGravatarUrl,
            username: String,
        ) = when (UsernameVariation.of(username)) {
            UsernameVariation.EMAIL -> {
                val gravatarUrl = getGravatarUrl(username)
                    .attempt()
                    .bind()
                    .getOrNull()
                Email(
                    gravatarUrl = gravatarUrl,
                )
            }

            UsernameVariation.PHONE -> Phone
            UsernameVariation.USERNAME -> Username
            else -> default
        }
    }
}
