package com.artemchep.keyguard.common.service.relays.api.anonaddy

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.EmailRelaySchema
import com.artemchep.keyguard.common.service.relays.api.KEY_API_KEY
import com.artemchep.keyguard.common.service.relays.api.KEY_BASE_URL
import com.artemchep.keyguard.common.service.relays.api.KEY_DOMAIN
import com.artemchep.keyguard.common.service.relays.api.MISSING_RELAY_ALIAS
import com.artemchep.keyguard.common.service.relays.api.apiKeySchema
import com.artemchep.keyguard.common.service.relays.api.baseUrlSchema
import com.artemchep.keyguard.common.service.relays.api.domainSchema
import com.artemchep.keyguard.common.service.relays.api.primitiveContentOrNull
import com.artemchep.keyguard.common.service.relays.api.relayEndpoint
import com.artemchep.keyguard.common.service.relays.api.relayJson
import com.artemchep.keyguard.common.service.relays.api.requireRawApiKey
import com.artemchep.keyguard.common.service.relays.api.requireRawDomain
import com.artemchep.keyguard.common.service.relays.api.setRelayJsonBody
import com.artemchep.keyguard.common.service.relays.api.trimmedOrNull
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.DrawableResource

class AnonAddyEmailRelay(
    private val httpClient: HttpClient,
) : EmailRelay {
    companion object {
        private const val ENDPOINT_BASE_URL = "https://app.addy.io/"
        private const val ENDPOINT_PATH = "api/v1/aliases"

        private const val HINT_API_KEY =
            "addy_io_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
        private const val HINT_DOMAIN = "anonaddy.me"
        private const val KEY_RECIPIENT_ID = "recipientId"
    }

    override val type = "AnonAddy"

    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_addyio

    override val name = "addy.io"

    override val docUrl = "https://bitwarden.com/help/generator/#tab-addy.io-3Uj911RtQsJD9OAhUuoKrz"

    override val schema = persistentMapOf(
        KEY_API_KEY to apiKeySchema(HINT_API_KEY),
        KEY_DOMAIN to domainSchema(HINT_DOMAIN),
        KEY_RECIPIENT_ID to EmailRelaySchema(
            title = TextHolder.Res(Res.string.emailrelay_addyio_recipient_id_label),
            description = TextHolder.Res(Res.string.emailrelay_addyio_recipient_id_note),
            canBeEmpty = true,
        ),
        KEY_BASE_URL to baseUrlSchema(ENDPOINT_BASE_URL, canBeEmpty = true),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val apiKey = config.requireRawApiKey()
        val domain = config.requireRawDomain()
        val recipientIds = config[KEY_RECIPIENT_ID].trimmedOrNull()?.let { listOf(it) }
        val apiUrl = config.relayEndpoint(ENDPOINT_BASE_URL, ENDPOINT_PATH)
        // https://app.addy.io/docs/#aliases-POSTapi-v1-aliases
        val response = httpClient
            .post(apiUrl) {
                bearerAuth(apiKey)

                val body = AnonAddyRequest(
                    domain = domain,
                    description = context.host,
                    recipientIds = recipientIds,
                )
                setRelayJsonBody(body)
            }
        val result = response.relayJson("message")
        val alias = (result["data"] as? JsonObject)?.get("email").primitiveContentOrNull()
        requireNotNull(alias) { MISSING_RELAY_ALIAS }
    }

    @Serializable
    private data class AnonAddyRequest(
        val domain: String,
        val description: String?,
        @SerialName("recipient_ids")
        val recipientIds: List<String>? = null,
    )
}
