package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.feature.auth.companion.CompanionBitwardenEnvironment
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.ServerHeader
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BitwardenTokenEnvironmentTest {
    private val json = Json

    @Test
    fun `predefined region round trips without mutual tls`() {
        val env = BitwardenToken.Environment.of(
            ServerEnv(
                region = ServerEnv.Region.EU,
            ),
        )

        val decoded = roundTrip(env)

        assertNull(decoded.mutualTls)
        assertEquals(ServerEnv.Region.EU, decoded.back().region)
        assertNull(decoded.back().mutualTls)
    }

    @Test
    fun `custom environment round trips notifications url and mutual tls`() {
        // Every value differs from the others and from its default.
        val source = ServerEnv(
            baseUrl = "https://vault.example.com",
            webVaultUrl = "https://web.example.com",
            apiUrl = "https://api.example.com",
            identityUrl = "https://identity.example.com",
            iconsUrl = "https://icons.example.com",
            notificationsUrl = "https://notify.example.com",
            region = ServerEnv.Region.EU,
            headers = listOf(
                ServerHeader(
                    key = "X-Test",
                    value = "1",
                ),
            ),
            mutualTls = ServerEnv.MutualTls.ImportedPkcs12(
                pkcs12Base64 = "Zm9v",
            ),
        )
        val env = BitwardenToken.Environment.of(source)

        val decoded = roundTrip(env)

        assertEquals(env, decoded)
        assertEquals(source, decoded.back())
    }

    @Test
    fun `region fallback preserves explicitly configured mutual tls`() {
        val env = BitwardenToken.Environment(
            region = BitwardenToken.Environment.Region.US,
            mutualTls = ServerEnv.MutualTls.ImportedPkcs12(
                pkcs12Base64 = "Zm9v",
            ),
        )

        val decoded = roundTrip(env)
        val back = decoded.back()

        assertEquals(env.mutualTls, decoded.mutualTls)
        assertEquals(env.mutualTls, back.mutualTls)
        assertEquals(ServerEnv.Region.US, back.region)
    }

    @Test
    fun `legacy mutual tls json ignores stored file metadata`() {
        val compatJson = Json {
            ignoreUnknownKeys = true
        }
        val current = BitwardenToken.Environment(
            baseUrl = "https://vault.example.com",
            mutualTls = ServerEnv.MutualTls.ImportedPkcs12(
                pkcs12Base64 = "Zm9v",
            ),
        )
        val legacyJson = compatJson.encodeToJsonElement(
            BitwardenToken.Environment.serializer(),
            current,
        )
        val legacyMutualTls = buildJsonObject {
            for ((key, value) in legacyJson.jsonObject.getValue("mutualTls").jsonObject) {
                put(key, value)
            }
            put("fileName", JsonPrimitive("client.p12"))
            put("fileSize", JsonPrimitive(123))
        }
        val legacyObject = buildJsonObject {
            for ((key, value) in legacyJson.jsonObject) {
                put(key, value)
            }
            put("mutualTls", legacyMutualTls)
        }
        val decoded = compatJson.decodeFromString(
            BitwardenToken.Environment.serializer(),
            legacyObject.toString(),
        )

        val mutualTls = decoded.mutualTls as? ServerEnv.MutualTls.ImportedPkcs12
        assertTrue(mutualTls != null)
        assertEquals("Zm9v", mutualTls.pkcs12Base64)
    }

    @Test
    fun `legacy accounts decode without a certificate`() {
        val decoded = json.decodeFromString<BitwardenToken.Environment>("{}")
        assertNull(decoded.mutualTls)
        assertEquals("", decoded.notificationsUrl)
    }

    @Test
    fun `companion transfer preserves certificate and notification endpoint`() {
        val env = ServerEnv(
            baseUrl = "https://vault.example.test",
            notificationsUrl = "https://notify.example.test",
            mutualTls = ServerEnv.MutualTls.ImportedPkcs12("test-bundle"),
        )
        val encoded = json.encodeToString(
            CompanionBitwardenEnvironment.serializer(),
            CompanionBitwardenEnvironment.of(env),
        )
        val restored = json.decodeFromString(CompanionBitwardenEnvironment.serializer(), encoded).toServerEnv()
        assertEquals(env, restored)
    }

    @Test
    fun `system store certificate round trips as its alias`() {
        val env = BitwardenToken.Environment.of(
            ServerEnv(
                baseUrl = "https://vault.example.com",
                mutualTls = ServerEnv.MutualTls.SystemStore(alias = "work laptop"),
            ),
        )

        val decoded = roundTrip(env)

        assertEquals(env.mutualTls, decoded.mutualTls)
        assertEquals(env.mutualTls, decoded.back().mutualTls)
    }

    @Test
    fun `stored certificates keep their type names`() {
        // An account saved by one version of the app must stay readable by the next.
        fun stored(mutualTls: ServerEnv.MutualTls) = json.encodeToJsonElement(
            BitwardenToken.Environment.serializer(),
            BitwardenToken.Environment(mutualTls = mutualTls),
        ).jsonObject.getValue("mutualTls")

        assertEquals(
            buildJsonObject {
                put("type", JsonPrimitive("imported_pkcs12"))
                put("pkcs12Base64", JsonPrimitive("Zm9v"))
            },
            stored(ServerEnv.MutualTls.ImportedPkcs12(pkcs12Base64 = "Zm9v")),
        )
        assertEquals(
            buildJsonObject {
                put("type", JsonPrimitive("system_store"))
                put("alias", JsonPrimitive("work laptop"))
            },
            stored(ServerEnv.MutualTls.SystemStore(alias = "work laptop")),
        )
    }

    @Test
    fun `companion transfer rejects a certificate of the system store`() {
        // Its private key stays on the phone, so the watch could not use it.
        val env = ServerEnv(
            baseUrl = "https://vault.example.test",
            mutualTls = ServerEnv.MutualTls.SystemStore(alias = "work laptop"),
        )

        assertFailsWith<IllegalArgumentException> {
            CompanionBitwardenEnvironment.of(env)
        }
    }

    private fun roundTrip(
        env: BitwardenToken.Environment,
    ): BitwardenToken.Environment =
        json.decodeFromString(
            BitwardenToken.Environment.serializer(),
            json.encodeToString(
                BitwardenToken.Environment.serializer(),
                env,
            ),
        )
}
