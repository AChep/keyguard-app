package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import kotlin.io.encoding.Base64
import kotlin.time.Instant
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/** The two stores share a schema and migration rules. Only the outside record carries display metadata. */
internal object BrowserPairingCodec {
    private val vaultJson = Json { ignoreUnknownKeys = true }

    fun readVault(value: String): List<BrowserPairingIdentity>? = if (value.isEmpty()) {
        emptyList()
    } else {
        vaultJson.decodePairingsOrNull<VaultRow>(value)?.map { it.identity() }
            ?.takeUnless { rows -> rows.any { it.signing is BrowserSigningPin.Pending } }
    }

    fun writeVault(records: List<BrowserPairingIdentity>): String {
        val rows = records.map {
            require(it.signing !is BrowserSigningPin.Pending)
            VaultRow(it.id, it.publicKey, it.origin, it.minimumSecurityGeneration, it.signing.encoded())
        }
        return vaultJson.encodeToString(PairingList(rows, pairingSchema(records)))
    }

    fun readOutside(json: Json, value: String): List<BrowserPairingRecord>? {
        // Dropping a damaged row would look like a removal and allow the vault copy to be pruned.
        val rows = json.decodePairingsOrNull<OutsideRow>(value) ?: return null
        return rows.takeIf { list -> list.all { it.id.isNotEmpty() && validKey(it.publicKey) } }
            ?.map { it.record() }
    }

    fun writeOutside(json: Json, records: List<BrowserPairingRecord>): String {
        val rows = records.map { (pairing, identity) ->
            OutsideRow(
                identity.id, pairing.name, identity.publicKey, identity.origin,
                pairing.createdAt.toEpochMilliseconds(), pairing.lastUsedAt.toEpochMilliseconds(),
                identity.minimumSecurityGeneration, identity.signing.encoded(),
            )
        }
        return json.encodeToString(PairingList(rows, pairingSchema(records.map { it.identity })))
    }

    private fun validKey(key: String) = runCatchingNonFatal { Base64.decode(key).size == KEY_SIZE }.getOrDefault(false)

    private const val KEY_SIZE = 32
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class PairingList<T>(
    val pairings: List<T> = emptyList(),
    @EncodeDefault val schemaVersion: Int = 1,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class VaultRow(
    val id: String,
    val publicKey: String,
    val origin: String,
    @EncodeDefault val minimumSecurityGeneration: Int = BrowserSuite.XX.generation,
    val identityPin: String? = null,
) {
    fun identity() = BrowserPairingIdentity(id, publicKey, origin, minimumSecurityGeneration, decodePin(identityPin))
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class OutsideRow(
    val id: String,
    val name: String,
    val publicKey: String,
    val origin: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    @EncodeDefault val minimumSecurityGeneration: Int = BrowserSuite.XX.generation,
    val identityPin: String? = null,
) {
    fun record() = BrowserPairingRecord(
        pairing = BrowserPairing(
            id = id,
            name = name,
            origin = origin,
            createdAt = Instant.fromEpochMilliseconds(createdAt),
            lastUsedAt = Instant.fromEpochMilliseconds(lastUsedAt),
        ),
        identity = BrowserPairingIdentity(id, publicKey, origin, minimumSecurityGeneration, decodePin(identityPin)),
    )
}

private fun BrowserSigningPin.encoded(): String? = when (this) {
    BrowserSigningPin.Classical -> null
    is BrowserSigningPin.Pending -> PENDING + digest
    is BrowserSigningPin.Verified -> digest
}

private fun decodePin(value: String?): BrowserSigningPin = when {
    value == null -> BrowserSigningPin.Classical
    value.startsWith(PENDING) -> BrowserSigningPin.Pending(value.removePrefix(PENDING))
    else -> BrowserSigningPin.Verified(value)
}

/** Older builds refuse schema 2 instead of silently dropping a pairing's minimum. */
private fun pairingSchema(records: List<BrowserPairingIdentity>): Int =
    when {
        records.any { it.profile.requiresSigningPin } -> SIGNED_SCHEMA
        records.any { it.minimumSecurityGeneration > BrowserSuite.XX.generation } -> 2
        else -> 1
    }

private const val PENDING = "pending:"
private const val SIGNED_SCHEMA = 3
private const val PIN_SIZE = 32

/** Validate policy before decoding. Both decoders accept quoted primitives and one coerces null. */
private inline fun <reified T> Json.decodePairingsOrNull(value: String): List<T>? = runCatchingNonFatal {
    val entity = parseToJsonElement(value) as JsonObject
    decodeFromJsonElement<PairingList<T>>(normalizePairings(entity)).pairings
}.getOrNull()

private fun normalizePairings(entity: JsonObject): JsonObject {
    val version = entity["schemaVersion"] ?: JsonPrimitive(1)
    require(version in (1..SIGNED_SCHEMA).map(::JsonPrimitive))
    val rows = entity["pairings"] ?: return entity
    require(rows is JsonArray)
    val normalized = rows.map { row ->
        row as JsonObject
        val generation = row["minimumSecurityGeneration"]
        val legacy = row["hybridRequired"]
        when {
            version != JsonPrimitive(1) -> {
                require(legacy == null)
                val minimum = BrowserSuite.storedProfiles.keys.first { generation == JsonPrimitive(it) }
                validatePin(version, row["identityPin"], minimum)
                row
            }
            else -> {
                require(generation == null || generation == JsonPrimitive(BrowserSuite.XX.generation))
                require(legacy == null || legacy == JsonPrimitive(false) || legacy == JsonPrimitive(true))
                val minimum = if (legacy == JsonPrimitive(true)) {
                    BrowserSuite.RETIRED_GENERATION
                } else {
                    BrowserSuite.XX.generation
                }
                validatePin(version, row["identityPin"], minimum)
                JsonObject(row - "hybridRequired" + ("minimumSecurityGeneration" to JsonPrimitive(minimum)))
            }
        }
    }
    return JsonObject(entity + ("pairings" to JsonArray(normalized)))
}

private fun validatePin(version: JsonElement, pin: JsonElement?, generation: Int) {
    if (BrowserSuite.storedProfiles.getValue(generation).requiresSigningPin) {
        require(version == JsonPrimitive(SIGNED_SCHEMA) && pin is JsonPrimitive && pin.isString)
        val digest = pin.content.removePrefix(PENDING)
        val bytes = Base64.decode(digest)
        require(bytes.size == PIN_SIZE && Base64.encode(bytes) == digest)
    } else {
        require(pin == null || pin == JsonNull)
    }
}
