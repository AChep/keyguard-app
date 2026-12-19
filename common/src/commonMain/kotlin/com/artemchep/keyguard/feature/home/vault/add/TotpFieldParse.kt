package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.model.getOrNull

internal data class TotpFieldParse(
    val raw: String?,
    val token: TotpToken? = null,
) {
    companion object {
        fun of(raw: String) = TotpFieldParse(
            raw = raw,
            token = raw
                .takeIf { it.isNotBlank() }
                ?.let { TotpToken.parse(it).getOrNull() },
        )
    }

    /**
     * Only reports the [text] that was parsed, so a pending
     * edit does not flash the error.
     */
    fun isUnsupported(text: String) = token == null &&
        !raw.isNullOrBlank() &&
        raw == text
}
