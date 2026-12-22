package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.feature.auth.common.util.REGEX_DOMAIN
import com.artemchep.keyguard.feature.auth.common.util.REGEX_EMAIL
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res

internal fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

// These providers require the key to exist but send its value verbatim.
internal fun Map<String, String>.requireRawApiKey(): String = this[KEY_API_KEY].requireRelayValue("API key")

internal fun Map<String, String>.requireRawDomain(): String = this[KEY_DOMAIN].requireRelayValue("Domain")

internal fun String?.requireTrimmedRelayValue(label: String): String = trimmedOrNull().requireRelayValue(label)

private fun String?.requireRelayValue(label: String): String = requireNotNull(this) {
    "$label is required for creating an email alias."
}

internal fun String.relayDomainOrNull(): String? = lowercase().removePrefix("@").takeIf(REGEX_DOMAIN::matches)

internal fun String.relayEmailOrNull(): String? = takeIf(REGEX_EMAIL::matches)

/** Configuration for providers that report validation errors using their localized field titles. */
internal class RelayConfig(
    private val relay: EmailRelay,
    private val values: Map<String, String>,
) {
    fun requireValue(key: String): String = values[key].trimmedOrNull()
        ?: throw RelayException(
            provider = relay.name,
            title = relay.schema.getValue(key).title,
            text = TextHolder.Res(Res.string.error_must_not_be_blank),
        )

    fun requireBaseUrl(): String = requireValue(KEY_BASE_URL).relayBaseUrlOrNull()
        ?: throw RelayException(relay.name, TextHolder.Res(Res.string.error_invalid_url))

    fun requireEmail(key: String): String = requireValue(key).relayEmailOrNull()
        ?: throw RelayException(relay.name, TextHolder.Res(Res.string.error_invalid_email))

    fun requireDomain(): String = validateDomain(requireValue(KEY_DOMAIN))

    fun optionalDomain(): String? = values[KEY_DOMAIN].trimmedOrNull()?.let(::validateDomain)

    private fun validateDomain(value: String): String = value.relayDomainOrNull()
        ?: throw RelayException(relay.name, TextHolder.Res(Res.string.error_invalid_domain))
}

internal fun EmailRelay.requestFailed(message: String? = null): Nothing = throw RelayException(
    provider = name,
    title = TextHolder.Res(Res.string.error_failed_unknown),
    text = message?.let(TextHolder::Value),
)

private class RelayException(
    provider: String,
    override val title: TextHolder,
    override val text: TextHolder? = null,
) : IllegalArgumentException("$provider email alias request failed"),
    Readable
