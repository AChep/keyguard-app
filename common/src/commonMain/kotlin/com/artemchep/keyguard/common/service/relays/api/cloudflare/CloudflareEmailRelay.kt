package com.artemchep.keyguard.common.service.relays.api.cloudflare

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.EmailRelaySchema
import com.artemchep.keyguard.common.service.relays.api.KEY_DESTINATION_EMAIL
import com.artemchep.keyguard.common.service.relays.api.KEY_DOMAIN
import com.artemchep.keyguard.common.service.relays.api.destinationEmailSchema
import com.artemchep.keyguard.common.service.relays.api.domainSchema
import com.artemchep.keyguard.common.service.relays.api.firstPrimitiveContent
import com.artemchep.keyguard.common.service.relays.api.generateRelayLocalPart
import com.artemchep.keyguard.common.service.relays.api.primitiveContentOrNull
import com.artemchep.keyguard.common.service.relays.api.relayBodyOrNull
import com.artemchep.keyguard.common.service.relays.api.relayDomainOrNull
import com.artemchep.keyguard.common.service.relays.api.relayEmailOrNull
import com.artemchep.keyguard.common.service.relays.api.requireRelaySuccess
import com.artemchep.keyguard.common.service.relays.api.requireTrimmedRelayValue
import com.artemchep.keyguard.common.service.relays.api.setRelayJsonBody
import com.artemchep.keyguard.common.service.relays.api.successOrNull
import com.artemchep.keyguard.common.service.relays.api.trimmedOrNull
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.DrawableResource

class CloudflareEmailRelay(
    private val httpClient: HttpClient,
    private val cryptoGenerator: CryptoGenerator,
) : EmailRelay {
    companion object {
        private const val ENDPOINT_BASE_URL = "https://api.cloudflare.com/client/v4/zones"

        private const val KEY_API_TOKEN = "apiToken"
        private const val HINT_API_TOKEN = "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
        private const val KEY_ZONE_ID = "zoneId"
        private const val HINT_ZONE_ID = "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
    }

    override val type = "CloudflareEmailRouting"

    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_cloudflare

    override val name = "Cloudflare Email Routing"

    override val docUrl =
        "https://developers.cloudflare.com/email-service/configuration/email-routing-addresses/"

    override val schema = persistentMapOf(
        KEY_API_TOKEN to EmailRelaySchema(
            title = TextHolder.Res(Res.string.api_token),
            hint = TextHolder.Value(HINT_API_TOKEN),
            type = ConfirmationRoute.Args.Item.StringItem.Type.Token,
            canBeEmpty = false,
        ),
        KEY_ZONE_ID to EmailRelaySchema(
            title = TextHolder.Res(Res.string.zone_id),
            hint = TextHolder.Value(HINT_ZONE_ID),
            canBeEmpty = false,
        ),
        KEY_DOMAIN to domainSchema(),
        KEY_DESTINATION_EMAIL to destinationEmailSchema(),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val apiToken = config[KEY_API_TOKEN].requireTrimmedRelayValue("API token")
        val zoneId = config[KEY_ZONE_ID].requireTrimmedRelayValue("Zone ID")
        val domain = config[KEY_DOMAIN].requireTrimmedRelayValue("Domain")
            .relayDomainOrNull() ?: throw IllegalArgumentException("Invalid domain.")
        val destinationEmail = config[KEY_DESTINATION_EMAIL].requireTrimmedRelayValue("Destination email")
            .relayEmailOrNull() ?: throw IllegalArgumentException("Invalid destination email.")

        val alias = "${cryptoGenerator.generateRelayLocalPart()}@$domain"
        val endpoint = "$ENDPOINT_BASE_URL/$zoneId/email/routing/rules"
        val response = httpClient
            .post(endpoint) {
                bearerAuth(apiToken)
                setRelayJsonBody(
                    CloudflareRoutingRuleRequest(
                        name = context.ruleName(),
                        enabled = true,
                        actions = listOf(
                            CloudflareRoutingRuleAction(
                                type = "forward",
                                value = listOf(destinationEmail),
                            ),
                        ),
                        matchers = listOf(
                            CloudflareRoutingRuleMatcher(
                                type = "literal",
                                field = "to",
                                value = alias,
                            ),
                        ),
                    ),
                )
            }

        val responseBody = response.relayBodyOrNull<JsonObject>()
        response.requireRelaySuccess { responseBody?.errorMessageOrNull() }
        require(responseBody.successOrNull() == true) {
            responseBody?.errorMessageOrNull()
                ?: "Cloudflare failed to create an email routing rule."
        }

        alias
    }

    private fun GeneratorContext.ruleName(): String {
        val host = host.trimmedOrNull()
        return if (host != null) {
            "Keyguard: $host"
        } else {
            "Generated by Keyguard"
        }
    }

    private fun JsonObject.errorMessageOrNull(): String? {
        val errors = (this["errors"] as? JsonArray)
            ?.mapNotNull { it.errorEntryOrNull() }
            .orEmpty()
        if (errors.isNotEmpty()) {
            return errors.joinToString(separator = "; ")
        }

        return firstPrimitiveContent("message", "error")
    }

    private fun JsonElement?.errorEntryOrNull(): String? {
        val obj = this as? JsonObject
            ?: return primitiveContentOrNull()
        val code = obj["code"].primitiveContentOrNull()
        val message = obj["message"].primitiveContentOrNull()
        return when {
            code != null && message != null -> "$message ($code)"
            message != null -> message
            code != null -> code
            else -> null
        }
    }

    @Serializable
    private data class CloudflareRoutingRuleRequest(
        val name: String,
        val enabled: Boolean,
        val actions: List<CloudflareRoutingRuleAction>,
        val matchers: List<CloudflareRoutingRuleMatcher>,
    )

    @Serializable
    private data class CloudflareRoutingRuleAction(
        val type: String,
        val value: List<String>,
    )

    @Serializable
    private data class CloudflareRoutingRuleMatcher(
        val type: String,
        val field: String,
        val value: String,
    )
}
