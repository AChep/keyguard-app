package com.artemchep.keyguard.common.service.relays.api.simplelogin

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.service.relays.api.KEY_API_KEY
import com.artemchep.keyguard.common.service.relays.api.KEY_BASE_URL
import com.artemchep.keyguard.common.service.relays.api.apiKeySchema
import com.artemchep.keyguard.common.service.relays.api.baseUrlSchema
import com.artemchep.keyguard.common.service.relays.api.relayEndpoint
import com.artemchep.keyguard.common.service.relays.api.relayJson
import com.artemchep.keyguard.common.service.relays.api.requireRawApiKey
import com.artemchep.keyguard.common.service.relays.api.requireRelayAlias
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import org.jetbrains.compose.resources.DrawableResource

class SimpleLoginEmailRelay(
    private val httpClient: HttpClient,
) : EmailRelay {
    companion object {
        private const val ENDPOINT_BASE_URL = "https://app.simplelogin.io/"
        private const val ENDPOINT_PATH = "api/alias/random/new"

        private const val HINT_API_KEY =
            "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
        private const val KEY_MODE = "mode"
    }

    override val type = "SimpleLogin"

    override val name = "SimpleLogin"

    override val iconRes: DrawableResource
        get() = Res.drawable.ic_logo_email_relay_simplelogin

    override val docUrl =
        "https://bitwarden.com/help/generator/#tab-simplelogin-3Uj911RtQsJD9OAhUuoKrz"

    override val schema = persistentMapOf(
        KEY_API_KEY to apiKeySchema(HINT_API_KEY),
        KEY_BASE_URL to baseUrlSchema(ENDPOINT_BASE_URL, canBeEmpty = true),
    )

    override fun generate(
        context: GeneratorContext,
        config: ImmutableMap<String, String>,
    ): IO<String> = ioEffect {
        val apiKey = config.requireRawApiKey()
        val apiUrl = config.relayEndpoint(ENDPOINT_BASE_URL, ENDPOINT_PATH)
        // Create a new random alias.
        //
        // - Authentication header that contains the api key
        // - (Optional, query) "hostname"
        // - (Optional, query) "mode": either 'uuid' or 'word'. By default, use the user setting when creating new random alias.
        //
        // Request Message Body in json (Content-Type is application/json)
        // - (Optional) note: alias note
        //
        // https://github.com/simple-login/app/blob/master/docs/api.md#post-apialiasrandomnew
        val response = httpClient
            .post(apiUrl) {
                header("Authentication", apiKey)

                // Optional parameters.
                val hostname = context.host
                if (hostname != null) {
                    parameter("hostname", hostname)
                }
                val mode = config[KEY_MODE]
                if (mode != null) {
                    parameter("mode", mode)
                }
            }
        val result = response.relayJson("error")
        result.requireRelayAlias("alias")
    }
}
