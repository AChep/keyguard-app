package com.artemchep.keyguard.common.service.relays.api.mailcow

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.KEY_API_KEY
import com.artemchep.keyguard.common.service.relays.api.KEY_BASE_URL
import com.artemchep.keyguard.common.service.relays.api.KEY_DESTINATION_EMAIL
import com.artemchep.keyguard.common.service.relays.api.KEY_DOMAIN
import com.artemchep.keyguard.common.service.relays.api.RelayConfig
import com.artemchep.keyguard.common.service.relays.api.apiKeySchema
import com.artemchep.keyguard.common.service.relays.api.baseUrlSchema
import com.artemchep.keyguard.common.service.relays.api.destinationEmailSchema
import com.artemchep.keyguard.common.service.relays.api.domainSchema
import com.artemchep.keyguard.common.service.relays.api.generateRelayLocalPart
import com.artemchep.keyguard.common.service.relays.api.nonBlankStringOrNull
import com.artemchep.keyguard.common.service.relays.api.relayBodyOrNull
import com.artemchep.keyguard.common.service.relays.api.relayClientWithoutRedirects
import com.artemchep.keyguard.common.service.relays.api.requestFailed
import com.artemchep.keyguard.common.service.relays.api.setRelayJsonBody
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.DrawableResource

class MailcowEmailRelay(
    private val httpClient: HttpClient,
    private val cryptoGenerator: CryptoGenerator,
) : EmailRelay {
    override val type = "Mailcow"

    override val name = "mailcow"

    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_mailcow

    override val docUrl = "https://docs.mailcow.email/manual-guides/mailcow-UI/u_e-mailcow_ui-api/"

    override val schema = persistentMapOf(
        KEY_BASE_URL to baseUrlSchema("https://mail.example.com", canBeEmpty = false),
        KEY_API_KEY to apiKeySchema(),
        KEY_DOMAIN to domainSchema(),
        KEY_DESTINATION_EMAIL to destinationEmailSchema("user@example.net"),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val fields = RelayConfig(this, config)
        val baseUrl = fields.requireBaseUrl()
        val apiKey = fields.requireValue(KEY_API_KEY)
        val domain = fields.requireDomain()
        val destinationEmail = fields.requireEmail(KEY_DESTINATION_EMAIL)

        val localPart = cryptoGenerator.generateRelayLocalPart()
        val address = "$localPart@$domain"
        createAlias("$baseUrl/api/v1/add/alias", apiKey, address, destinationEmail)
        address
    }

    private suspend fun createAlias(apiUrl: String, apiKey: String, address: String, destinationEmail: String) {
        httpClient.relayClientWithoutRedirects().use { client ->
            val response = client.post(apiUrl) {
                header("X-API-Key", apiKey)
                setRelayJsonBody(MailcowRequest(address = address, destination = destinationEmail, active = true))
            }
            val result = response.relayBodyOrNull<JsonElement>()
            requireAliasCreated(response.status, result, address)
        }
    }

    private fun requireAliasCreated(status: HttpStatusCode, result: JsonElement?, address: String) {
        val entries = when (result) {
            is JsonObject -> listOf(result)
            is JsonArray -> result.mapNotNull { it as? JsonObject }.takeIf { it.size == result.size }.orEmpty()
            else -> emptyList()
        }
        val failure = entries.firstOrNull { it["type"].nonBlankStringOrNull() != "success" }
        if (!status.isSuccess() || failure != null) {
            val message = failure?.get("msg").messageOrNull()
                ?: status.description.takeUnless { status.isSuccess() }
            requestFailed(message)
        }
        val confirmed = entries.any { entry ->
            val message = entry["msg"] as? JsonArray
            message?.getOrNull(0).nonBlankStringOrNull() == "alias_added" &&
                    message?.getOrNull(1).nonBlankStringOrNull() == address
        }
        if (!confirmed) {
            requestFailed()
        }
    }

    private fun JsonElement?.messageOrNull(): String? = when (this) {
        is JsonArray -> mapNotNull { it.nonBlankStringOrNull() }.joinToString(": ").takeIf { it.isNotBlank() }
        else -> nonBlankStringOrNull()
    }

    @Serializable
    private data class MailcowRequest(
        val address: String,
        @SerialName("goto") val destination: String,
        val active: Boolean,
    )
}
