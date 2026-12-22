package com.artemchep.keyguard.common.service.relays.api.migadu

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.EmailRelaySchema
import com.artemchep.keyguard.common.service.relays.api.KEY_API_KEY
import com.artemchep.keyguard.common.service.relays.api.KEY_DESTINATION_EMAIL
import com.artemchep.keyguard.common.service.relays.api.KEY_DOMAIN
import com.artemchep.keyguard.common.service.relays.api.RelayConfig
import com.artemchep.keyguard.common.service.relays.api.apiKeySchema
import com.artemchep.keyguard.common.service.relays.api.destinationEmailSchema
import com.artemchep.keyguard.common.service.relays.api.domainSchema
import com.artemchep.keyguard.common.service.relays.api.firstNonBlankString
import com.artemchep.keyguard.common.service.relays.api.generateRelayLocalPart
import com.artemchep.keyguard.common.service.relays.api.nonBlankStringOrNull
import com.artemchep.keyguard.common.service.relays.api.relayBasicAuth
import com.artemchep.keyguard.common.service.relays.api.relayBodyOrNull
import com.artemchep.keyguard.common.service.relays.api.requestFailed
import com.artemchep.keyguard.common.service.relays.api.setRelayJsonBody
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.http.isSuccess
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.DrawableResource

class MigaduEmailRelay(
    private val base64Service: Base64Service,
    private val httpClient: HttpClient,
    private val cryptoGenerator: CryptoGenerator,
) : EmailRelay {
    companion object {
        private const val ENDPOINT_BASE_URL = "https://api.migadu.com/v1/domains"
        private const val KEY_EMAIL = "email"
    }

    override val type = "Migadu"

    override val name = "Migadu"

    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_migadu

    override val docUrl = "https://www.migadu.com/api/"

    override val schema = persistentMapOf(
        KEY_EMAIL to EmailRelaySchema(
            title = TextHolder.Res(Res.string.email),
            hint = TextHolder.Value("admin@example.net"),
            canBeEmpty = false,
        ),
        KEY_API_KEY to apiKeySchema(),
        KEY_DOMAIN to domainSchema(),
        KEY_DESTINATION_EMAIL to destinationEmailSchema(),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val fields = RelayConfig(this, config)
        val email = fields.requireEmail(KEY_EMAIL)
        val apiKey = fields.requireValue(KEY_API_KEY)
        val domain = fields.requireDomain()
        val destinationEmail = fields.requireEmail(KEY_DESTINATION_EMAIL)

        val localPart = cryptoGenerator.generateRelayLocalPart()
        val address = "$localPart@$domain"
        val response = httpClient.post("$ENDPOINT_BASE_URL/$domain/aliases") {
            relayBasicAuth(base64Service, username = email, password = apiKey)
            setRelayJsonBody(
                MigaduRequest(
                    localPart = localPart,
                    destinations = listOf(destinationEmail),
                    isInternal = false,
                ),
            )
        }
        val result = response.relayBodyOrNull<JsonObject>()
        if (!response.status.isSuccess()) {
            requestFailed(result?.firstNonBlankString("message", "error") ?: response.status.description)
        }

        if (result?.get("address").nonBlankStringOrNull() != address) {
            requestFailed()
        }
        address
    }

    @Serializable
    private data class MigaduRequest(
        @SerialName("local_part") val localPart: String,
        val destinations: List<String>,
        @SerialName("is_internal") val isInternal: Boolean,
    )
}
