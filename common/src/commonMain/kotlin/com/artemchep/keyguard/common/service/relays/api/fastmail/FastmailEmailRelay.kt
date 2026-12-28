package com.artemchep.keyguard.common.service.relays.api.fastmail

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.JMAP_CORE
import com.artemchep.keyguard.common.service.relays.api.KEY_API_KEY
import com.artemchep.keyguard.common.service.relays.api.MISSING_RELAY_ALIAS
import com.artemchep.keyguard.common.service.relays.api.apiKeySchema
import com.artemchep.keyguard.common.service.relays.api.firstPrimitiveContent
import com.artemchep.keyguard.common.service.relays.api.jmapCreateRequest
import com.artemchep.keyguard.common.service.relays.api.jmapEntryOrNull
import com.artemchep.keyguard.common.service.relays.api.primitiveContentOrNull
import com.artemchep.keyguard.common.service.relays.api.relayBodyOrNull
import com.artemchep.keyguard.common.service.relays.api.requireRelaySuccess
import com.artemchep.keyguard.common.service.relays.api.requireTrimmedRelayValue
import com.artemchep.keyguard.common.service.relays.api.setRelayJsonBody
import com.artemchep.keyguard.common.service.relays.api.trimmedOrNull
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.DrawableResource

class FastmailEmailRelay(
    private val httpClient: HttpClient,
) : EmailRelay {
    companion object {
        private const val ENDPOINT_SESSION = "https://api.fastmail.com/jmap/session"

        private const val CAPABILITY_MASKED_EMAIL = "https://www.fastmail.com/dev/maskedemail"
        private const val METHOD = "MaskedEmail/set"
        private const val CREATE_ID = "new-masked-email"

        private const val HINT_API_KEY =
            "xxxx-xxxxxxxx-xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx-x-xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
    }

    override val type = "Fastmail"

    override val name = "Fastmail"

    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_fastmail

    override val docUrl =
        "https://bitwarden.com/help/generator/#tab-fastmail-3Uj911RtQsJD9OAhUuoKrz"

    override val schema = persistentMapOf(
        KEY_API_KEY to apiKeySchema(HINT_API_KEY),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val apiKey = config[KEY_API_KEY].requireTrimmedRelayValue("API key")

        val sessionResponse = httpClient
            .get(ENDPOINT_SESSION) {
                bearerAuth(apiKey)
            }
        sessionResponse.requireFastmailSuccess()

        val session = sessionResponse
            .body<JsonObject>()
        val apiUrl = session["apiUrl"]
            .primitiveContentOrNull()
            ?.takeIf { it.isNotEmpty() }
        requireNotNull(apiUrl) {
            "Fastmail JMAP API URL is missing from the session response. " +
                    "Please report this to the developer."
        }
        val accountId = (session["primaryAccounts"] as? JsonObject)
            ?.get(CAPABILITY_MASKED_EMAIL)
            .primitiveContentOrNull()
            ?.takeIf { it.isNotEmpty() }
        requireNotNull(accountId) {
            "Fastmail Masked Email account ID is missing. " +
                    "Make sure your API token has Masked Email access."
        }

        val response = httpClient
            .post(apiUrl) {
                bearerAuth(apiKey)
                setRelayJsonBody(
                    jmapCreateRequest(
                        capabilities = listOf(CAPABILITY_MASKED_EMAIL, JMAP_CORE),
                        method = METHOD,
                        createId = CREATE_ID,
                        address = addressFields(context.host),
                        accountId = accountId,
                    ),
                )
            }
        response.requireFastmailSuccess()

        readAlias(response.body<JsonObject>())
    }

    private fun readAlias(result: JsonObject): String {
        val call = (result["methodResponses"] as? JsonArray)?.firstOrNull() as? JsonArray
        val payload = call?.getOrNull(1) as? JsonObject
        val error = when (call?.getOrNull(0).primitiveContentOrNull()) {
            METHOD -> {
                val alias = payload.jmapEntryOrNull("created", CREATE_ID)?.get("email").primitiveContentOrNull()
                if (alias != null) return alias
                payload.jmapEntryOrNull("notCreated", CREATE_ID)?.get("description").primitiveContentOrNull()
            }

            "error" -> payload?.get("description").primitiveContentOrNull()
                ?: "Fastmail failed to create an email alias."

            else -> null
        }
        throw if (error != null) IllegalArgumentException(error) else IllegalStateException(MISSING_RELAY_ALIAS)
    }

    private fun addressFields(host: String?) = buildJsonObject {
        put("state", "enabled")
        put("description", "")
        put("forDomain", host.toForDomain())
        put("url", JsonNull)
        put("emailPrefix", JsonNull)
    }

    private suspend fun HttpResponse.requireFastmailSuccess() {
        if (status == HttpStatusCode.Unauthorized) {
            throw IllegalArgumentException("Invalid Fastmail API token.")
        }
        requireRelaySuccess {
            relayBodyOrNull<JsonObject>()?.firstPrimitiveContent("description", "detail", "message", "error")
        }
    }

    private fun String?.toForDomain(): String {
        val host = trimmedOrNull() ?: return ""
        return when {
            host.startsWith("http://", ignoreCase = true) ||
                    host.startsWith("https://", ignoreCase = true) -> host

            else -> "https://$host"
        }
    }
}
