package com.artemchep.keyguard.common.service.relays.api.improvmx

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.KEY_API_KEY
import com.artemchep.keyguard.common.service.relays.api.KEY_DESTINATION_EMAIL
import com.artemchep.keyguard.common.service.relays.api.KEY_DOMAIN
import com.artemchep.keyguard.common.service.relays.api.RelayConfig
import com.artemchep.keyguard.common.service.relays.api.apiKeySchema
import com.artemchep.keyguard.common.service.relays.api.destinationEmailSchema
import com.artemchep.keyguard.common.service.relays.api.domainSchema
import com.artemchep.keyguard.common.service.relays.api.generateRelayLocalPart
import com.artemchep.keyguard.common.service.relays.api.relayBasicAuth
import com.artemchep.keyguard.common.service.relays.api.relayBodyOrNull
import com.artemchep.keyguard.common.service.relays.api.requestFailed
import com.artemchep.keyguard.common.service.relays.api.setRelayJsonBody
import com.artemchep.keyguard.common.service.relays.api.successOrNull
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.http.isSuccess
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jetbrains.compose.resources.DrawableResource

class ImprovMxEmailRelay(
    private val base64Service: Base64Service,
    private val httpClient: HttpClient,
    private val cryptoGenerator: CryptoGenerator,
) : EmailRelay {
    companion object {
        private const val ENDPOINT_BASE_URL = "https://api.improvmx.com/v4/domains"
    }

    override val type = "ImprovMX"

    override val name = "ImprovMX"

    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_improvmx

    override val docUrl = "https://www.improvmx.com/api/v4/"

    override val schema = persistentMapOf(
        KEY_API_KEY to apiKeySchema(),
        KEY_DOMAIN to domainSchema(),
        KEY_DESTINATION_EMAIL to destinationEmailSchema(),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val fields = RelayConfig(this, config)
        val apiKey = fields.requireValue(KEY_API_KEY)
        val domain = fields.requireDomain()
        val destinationEmail = fields.requireEmail(KEY_DESTINATION_EMAIL)

        val localPart = cryptoGenerator.generateRelayLocalPart()
        val response = httpClient.post("$ENDPOINT_BASE_URL/$domain/aliases") {
            relayBasicAuth(base64Service, username = "api", password = apiKey)
            setRelayJsonBody(ImprovMxRequest(alias = localPart, forward = destinationEmail))
        }
        val result = response.relayBodyOrNull<JsonObject>()
        if (!response.status.isSuccess() || result.successOrNull() == false) {
            val message = (result?.get("message") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            requestFailed(message ?: response.status.description)
        }

        val alias = (result?.get("alias") as? JsonObject)?.get("alias") as? JsonPrimitive
        if (alias?.contentOrNull != localPart) {
            requestFailed()
        }
        "$localPart@$domain"
    }

    @Serializable
    private data class ImprovMxRequest(
        val alias: String,
        val forward: String,
    )
}
