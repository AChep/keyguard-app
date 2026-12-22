package com.artemchep.keyguard.common.service.relays.api.stalwart

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.browser.BrowserPage
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.EmailRelaySchema
import com.artemchep.keyguard.common.service.relays.api.JMAP_CALL_ID
import com.artemchep.keyguard.common.service.relays.api.JMAP_CORE
import com.artemchep.keyguard.common.service.relays.api.KEY_API_KEY
import com.artemchep.keyguard.common.service.relays.api.KEY_BASE_URL
import com.artemchep.keyguard.common.service.relays.api.KEY_DOMAIN
import com.artemchep.keyguard.common.service.relays.api.RelayConfig
import com.artemchep.keyguard.common.service.relays.api.apiKeySchema
import com.artemchep.keyguard.common.service.relays.api.baseUrlSchema
import com.artemchep.keyguard.common.service.relays.api.firstNonBlankString
import com.artemchep.keyguard.common.service.relays.api.jmapCreateRequest
import com.artemchep.keyguard.common.service.relays.api.jmapEntryOrNull
import com.artemchep.keyguard.common.service.relays.api.nonBlankStringOrNull
import com.artemchep.keyguard.common.service.relays.api.relayBodyOrNull
import com.artemchep.keyguard.common.service.relays.api.relayClientWithoutRedirects
import com.artemchep.keyguard.common.service.relays.api.relayEmailOrNull
import com.artemchep.keyguard.common.service.relays.api.requestFailed
import com.artemchep.keyguard.common.service.relays.api.setRelayJsonBody
import com.artemchep.keyguard.common.service.relays.api.trimmedOrNull
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.plugins.retry
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.http.isSuccess
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.DrawableResource

class StalwartEmailRelay(
    private val httpClient: HttpClient,
) : EmailRelay {
    companion object {
        private const val METHOD = "x:MaskedEmail/set"
        private const val CREATE_ID = "new"
    }

    override val type = "Stalwart"
    override val name = "Stalwart"
    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_stalwart
    override val docUrl = "https://stalw.art/docs/email/addresses/masked-email/"

    override val schema = persistentMapOf(
        KEY_BASE_URL to baseUrlSchema("https://mail.example.com", canBeEmpty = false),
        KEY_API_KEY to apiKeySchema(
            hint = "API_…",
            description = TextHolder.Res(Res.string.emailrelay_stalwart_api_key_note),
        ),
        KEY_DOMAIN to EmailRelaySchema(
            title = TextHolder.Res(Res.string.emailrelay_stalwart_domain_label),
            hint = TextHolder.Value("example.com"),
            description = TextHolder.Res(Res.string.emailrelay_stalwart_domain_note),
            canBeEmpty = true,
        ),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val fields = RelayConfig(this, config)
        val baseUrl = fields.requireBaseUrl()
        val apiKey = fields.requireValue(KEY_API_KEY)
        val domain = fields.optionalDomain()

        httpClient.relayClientWithoutRedirects().use { client ->
            val response = client.post("$baseUrl/jmap/") {
                // Replaying a create call can consume another masked address.
                retry { noRetry() }
                bearerAuth(apiKey)
                setRelayJsonBody(
                    jmapCreateRequest(
                        capabilities = listOf(JMAP_CORE, "urn:stalwart:jmap"),
                        method = METHOD,
                        createId = CREATE_ID,
                        address = addressFields(context.host, domain),
                    ),
                )
            }
            val result = response.relayBodyOrNull<JsonObject>()
            if (!response.status.isSuccess()) {
                requestFailed(result?.get("detail").nonBlankStringOrNull() ?: response.status.description)
            }
            readAddress(result)
        }
    }

    private fun readAddress(result: JsonObject?): String {
        val call = ((result?.get("methodResponses") as? JsonArray)?.singleOrNull() as? JsonArray)
            ?.takeIf { it.getOrNull(2).nonBlankStringOrNull() == JMAP_CALL_ID }
        val payload = call?.getOrNull(1) as? JsonObject
        val failure = when (call?.getOrNull(0).nonBlankStringOrNull()) {
            METHOD -> payload.jmapEntryOrNull("notCreated", CREATE_ID)
            "error" -> payload
            else -> requestFailed()
        }
        if (failure != null) {
            requestFailed(failure.firstNonBlankString("description", "type"))
        }
        val email = payload.jmapEntryOrNull("created", CREATE_ID)?.get("email")
        return email.nonBlankStringOrNull()?.relayEmailOrNull() ?: requestFailed()
    }

    private fun addressFields(host: String?, domain: String?) = buildJsonObject {
        if (domain != null) put("emailDomain", domain)
        val site = host.trimmedOrNull()
        if (site != null) {
            val url = if ("://" in site) site else "https://$site"
            BrowserPage.parse(url)?.let { put("forDomain", it.origin) }
        }
    }
}
