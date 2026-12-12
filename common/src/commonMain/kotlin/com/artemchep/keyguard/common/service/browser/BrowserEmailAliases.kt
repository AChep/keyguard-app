package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DGeneratorHistory
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.model.GetPasswordResult
import com.artemchep.keyguard.common.model.PasswordGeneratorConfig
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.relays.EmailRelayRegistry
import com.artemchep.keyguard.common.usecase.AddGeneratorHistory
import com.artemchep.keyguard.common.usecase.GetEmailRelays
import com.artemchep.keyguard.common.usecase.GetPassword
import com.artemchep.keyguard.feature.auth.common.util.REGEX_EMAIL
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json

/** The session remembers a fingerprint, never the provider's configuration or credentials. */
internal data class BrowserAliasProviderHandle(
    val vaultId: String,
    val origin: String,
    val id: String,
    val type: String,
    val name: String,
    val fingerprint: String,
) : BrowserHandle

class BrowserEmailAliases(
    private val getEmailRelays: GetEmailRelays,
    private val registry: EmailRelayRegistry,
    private val getPassword: GetPassword,
    private val addHistory: AddGeneratorHistory,
) {
    internal suspend fun providers(
        vaultId: String,
        origin: String,
        crypto: CryptoGenerator,
        onlyId: String? = null,
    ): Map<BrowserAliasProviderHandle, PasswordGeneratorConfig.EmailRelay> = buildMap {
        for (config in getEmailRelays().first()) {
            val id = config.id?.takeIf { onlyId == null || it == onlyId }
            val relay = registry.values.firstOrNull { it.type == config.type }
            if (id == null || relay == null) continue
            val data = Json.encodeToString<Map<String, String>>(config.data).encodeToByteArray()
            val fingerprint = Base64.encode(crypto.hashSha256(data))
            val key = BrowserAliasProviderHandle(vaultId, origin, id, config.type, config.name, fingerprint)
            put(key, PasswordGeneratorConfig.EmailRelay(relay, config))
        }
    }

    internal suspend fun create(
        config: PasswordGeneratorConfig.EmailRelay,
        privateWindow: Boolean,
    ): String? {
        // The provider does not learn which site the user is visiting.
        val result = getPassword(GeneratorContext(host = null), config).bind() as? GetPasswordResult.Value
        if (result == null || !REGEX_EMAIL.matches(result.value)) return null
        if (!privateWindow) {
            // A failed history write must not make the user create a second alias.
            val entry = DGeneratorHistory(
                value = result,
                createdDate = Clock.System.now(),
                isUsername = true,
                isEmailRelay = true,
                isPassword = false,
                isSshKey = false,
                isGpgKey = false,
            )
            addHistory(entry).attempt().bind()
        }
        return result.value
    }
}
