package com.artemchep.keyguard.common.service.relays.api.stalwart

import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.browser.BrowserPage
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.EmailRelaySchema
import com.artemchep.keyguard.common.service.relays.api.relayBaseUrlOrNull
import com.artemchep.keyguard.feature.auth.common.util.REGEX_DOMAIN
import com.artemchep.keyguard.feature.auth.common.util.REGEX_EMAIL
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.compose.resources.DrawableResource

class StalwartEmailRelay(
    private val httpClient: HttpClient,
) : EmailRelay {
    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_KEY = "apiKey"
        private const val KEY_DOMAIN = "domain"
        private const val METHOD = "x:MaskedEmail/set"
        private const val CALL_ID = "0"
        private const val CREATE_ID = "new"
    }

    override val type = "Stalwart"
    override val name = "Stalwart"
    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_stalwart
    override val docUrl = "https://stalw.art/docs/email/addresses/masked-email/"

    override val schema = persistentMapOf(
        KEY_BASE_URL to EmailRelaySchema(
            title = TextHolder.Res(Res.string.emailrelay_base_env_server_url_label),
            hint = TextHolder.Value("https://mail.example.com"),
            description = TextHolder.Res(Res.string.emailrelay_base_env_note),
            canBeEmpty = false,
        ),
        KEY_API_KEY to EmailRelaySchema(
            title = TextHolder.Res(Res.string.api_key),
            hint = TextHolder.Value("API_…"),
            description = TextHolder.Res(Res.string.emailrelay_stalwart_api_key_note),
            type = ConfirmationRoute.Args.Item.StringItem.Type.Token,
            canBeEmpty = false,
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
        val baseUrl = config.requireValue(KEY_BASE_URL).relayBaseUrlOrNull()
            ?: throw StalwartException(TextHolder.Res(Res.string.error_invalid_url))
        val apiKey = config.requireValue(KEY_API_KEY)
        val domain = config[KEY_DOMAIN]?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()?.removePrefix("@")
        if (domain != null && !REGEX_DOMAIN.matches(domain)) {
            throw StalwartException(TextHolder.Res(Res.string.error_invalid_domain))
        }

        httpClient.config {
            followRedirects = false
            expectSuccess = false
        }.use { client ->
            val response = client.post("$baseUrl/jmap/") {
                // Replaying a create call can consume another masked address.
                retry { noRetry() }
                bearerAuth(apiKey)
                contentType(ContentType.Application.Json)
                setBody(createRequest(context.host, domain))
            }
            val result = runCatchingNonFatal { response.body<JsonObject>() }.getOrNull()
            if (!response.status.isSuccess()) {
                val detail = result?.get("detail").stringOrNull() ?: response.status.description
                throw StalwartException(text = TextHolder.Value(detail))
            }
            readAddress(result)
        }
    }

    private fun createRequest(host: String?, domain: String?): JsonObject {
        val address = buildJsonObject {
            if (domain != null) put("emailDomain", domain)
            val site = host?.trim()?.takeIf { it.isNotEmpty() }
            if (site != null) {
                val url = if ("://" in site) site else "https://$site"
                BrowserPage.parse(url)?.let { put("forDomain", it.origin) }
            }
        }
        return buildJsonObject {
            putJsonArray("using") {
                add("urn:ietf:params:jmap:core")
                add("urn:stalwart:jmap")
            }
            putJsonArray("methodCalls") {
                addJsonArray {
                    add(METHOD)
                    addJsonObject {
                        putJsonObject("create") { put(CREATE_ID, address) }
                    }
                    add(CALL_ID)
                }
            }
        }
    }

    private fun readAddress(result: JsonObject?): String {
        val responses = result?.get("methodResponses") as? JsonArray
        val call = (responses?.singleOrNull() as? JsonArray)
            ?.takeIf { it.getOrNull(2).stringOrNull() == CALL_ID }
        val method = call?.getOrNull(0).stringOrNull()
        val payload = call?.getOrNull(1) as? JsonObject ?: throw StalwartException()
        if (method != METHOD) {
            throw if (method == "error") payload.toException() else StalwartException()
        }
        return createdAddress(payload)
    }

    private fun createdAddress(payload: JsonObject): String {
        val failure = (payload["notCreated"] as? JsonObject)?.get(CREATE_ID) as? JsonObject
        if (failure != null) throw failure.toException()
        val created = payload["created"] as? JsonObject
        val address = created?.get(CREATE_ID) as? JsonObject
        return address?.get("email").stringOrNull()?.takeIf { REGEX_EMAIL.matches(it) }
            ?: throw StalwartException()
    }

    private fun JsonObject.toException(): StalwartException {
        val message = get("description").stringOrNull() ?: get("type").stringOrNull()
        return StalwartException(text = message?.let(TextHolder::Value))
    }

    private fun ImmutableMap<String, String>.requireValue(key: String): String =
        this[key]?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw StalwartException(
                title = schema.getValue(key).title,
                text = TextHolder.Res(Res.string.error_must_not_be_blank),
            )

    private fun JsonElement?.stringOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private class StalwartException(
        override val title: TextHolder = TextHolder.Res(Res.string.error_failed_unknown),
        override val text: TextHolder? = null,
    ) : IllegalArgumentException("Stalwart email alias request failed"), Readable
}
