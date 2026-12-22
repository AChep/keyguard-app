package com.artemchep.keyguard.common.service.relays.api

import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res

/**
 * Schema defines the data that a user must fill
 * for sending a request. All the UI is drawn automatically
 * basing on the schema.
 */
data class EmailRelaySchema(
    val title: TextHolder,
    val hint: TextHolder? = null,
    val description: TextHolder? = null,
    val type: ConfirmationRoute.Args.Item.StringItem.Type = ConfirmationRoute.Args.Item.StringItem.Type.Text,
    /**
     * `true` if the empty value is a valid
     * value, `false` otherwise.
     */
    val canBeEmpty: Boolean = true,
)

internal const val KEY_API_KEY = "apiKey"
internal const val KEY_BASE_URL = "base_url"
internal const val KEY_DOMAIN = "domain"
internal const val KEY_DESTINATION_EMAIL = "destinationEmail"

internal fun apiKeySchema(
    hint: String = "XXXX",
    description: TextHolder? = null,
) = EmailRelaySchema(
    title = TextHolder.Res(Res.string.api_key),
    hint = TextHolder.Value(hint),
    description = description,
    type = ConfirmationRoute.Args.Item.StringItem.Type.Token,
    canBeEmpty = false,
)

internal fun domainSchema(hint: String = "example.com") = EmailRelaySchema(
    title = TextHolder.Res(Res.string.domain),
    hint = TextHolder.Value(hint),
    canBeEmpty = false,
)

internal fun destinationEmailSchema(hint: String = "user@example.com") = EmailRelaySchema(
    title = TextHolder.Res(Res.string.destination_email),
    hint = TextHolder.Value(hint),
    canBeEmpty = false,
)

internal fun baseUrlSchema(
    hint: String,
    canBeEmpty: Boolean,
) = EmailRelaySchema(
    title = TextHolder.Res(Res.string.emailrelay_base_env_server_url_label),
    hint = TextHolder.Value(hint),
    description = TextHolder.Res(Res.string.emailrelay_base_env_note),
    canBeEmpty = canBeEmpty,
)
