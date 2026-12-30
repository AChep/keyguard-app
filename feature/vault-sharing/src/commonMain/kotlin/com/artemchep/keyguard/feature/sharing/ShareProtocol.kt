package com.artemchep.keyguard.feature.sharing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The invitation fixes the profile and handshake. Only the application protocol is negotiated. */
object ShareProtocol {
    val versions = 1..1
    const val TYPED_FIELDS = "typed_fields"
    private const val MAX_CAPABILITIES = 32
    private val capability = Regex("[a-z][a-z0-9_]{0,47}")

    fun webOffer() = ShareMessage.Hello(
        profile = ShareProfile.Web.prefix,
        min = versions.first,
        version = versions.last,
        capabilities = listOf(TYPED_FIELDS),
        limits = WebLimits.local,
    )

    /** Older phones decline the extension. No unsolicited or duplicate selections are valid. */
    fun acceptWebAgreement(reply: ShareMessage): WebLimits {
        require(reply is ShareMessage.HelloAck && reply.profile == ShareProfile.Web.prefix)
        if (reply.version !in versions) throw ShareViolation(ShareError.UNSUPPORTED_VERSION)
        require(reply.capabilities.isEmpty() || reply.capabilities == listOf(TYPED_FIELDS))
        val limits = requireNotNull(reply.limits)
        require(limits == limits.bounded())
        return limits
    }

    fun negotiate(
        offer: ShareMessage.Hello,
        profile: ShareProfile,
        supported: Set<String> = if (profile == ShareProfile.Web) setOf(TYPED_FIELDS) else emptySet(),
        localVersions: IntRange = versions,
    ): ShareMessage.HelloAck {
        require(offer.profile == profile.prefix)
        require(offer.min in 1..offer.version)
        require(offer.capabilities.size <= MAX_CAPABILITIES)
        require(offer.capabilities.distinct().size == offer.capabilities.size)
        require(offer.capabilities.all { capability.matches(it) })
        require((offer.limits != null) == (profile == ShareProfile.Web))
        val version = minOf(offer.version, localVersions.last)
        if (version < maxOf(offer.min, localVersions.first)) throw ShareViolation(ShareError.UNSUPPORTED_VERSION)
        return ShareMessage.HelloAck(
            profile = profile.prefix,
            version = version,
            capabilities = offer.capabilities.filter { it in supported },
            limits = offer.limits?.bounded(),
        )
    }

    fun encode(message: ShareMessage): ByteArray = Json.encodeToString<ShareMessage>(message).encodeToByteArray()

    /** Only the optional metadata object is extensible. Never silently discard a permission or field. */
    fun decode(bytes: ByteArray): ShareMessage {
        val input = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        val fields = if ("meta" in input) {
            require(input["meta"] is JsonObject)
            JsonObject(input - "meta")
        } else {
            input
        }
        val type = fields.getValue("type").jsonPrimitive
        require(type.isString)
        if (type.content !in messageTypes) throw ShareViolation(ShareError.UNSUPPORTED_OPERATION)
        val message = Json.decodeFromJsonElement<ShareMessage>(fields)
        // Also reject quoted numbers, explicit default values and extra keys on singleton commands.
        require(Json.encodeToJsonElement<ShareMessage>(message) == fields)
        return message
    }

    private val messageTypes = setOf(
        "hello", "hello_ack", "error", "verified", "ready", "ping", "pong", "end",
        "fill", "fill_result", "preparing", "transfer_start", "ack", "finish", "received",
    )
}

@Serializable
data class WebLimits(
    val fields: Int,
    val files: Int,
    val fileBytes: Int,
    val manifestBytes: Int,
) {
    init {
        require(fields > 0 && files > 0 && fileBytes > 0 && manifestBytes > 0)
    }

    fun bounded() = WebLimits(
        minOf(fields, local.fields),
        minOf(files, local.files),
        minOf(fileBytes, local.fileBytes),
        minOf(manifestBytes, local.manifestBytes),
    )

    companion object {
        val local =
            WebLimits(WebTransfer.MAX_FIELDS, WebTransfer.MAX_FILES, WebTransfer.MAX_BYTES, WebTransfer.MAX_METADATA)
    }
}

class ShareViolation(val reason: ShareError) : Exception(reason.name)

@Serializable
enum class ShareError {
    @SerialName("unsupported_version")
    UNSUPPORTED_VERSION,

    @SerialName("unsupported_operation")
    UNSUPPORTED_OPERATION,

    @SerialName("invalid_request")
    INVALID_REQUEST,

    @SerialName("limit_exceeded")
    LIMIT_EXCEEDED,

    @SerialName("cancelled")
    CANCELLED,
}
