package com.artemchep.keyguard.feature.sharing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One JSON command per encrypted record. Binary attachment chunks have a separate, fixed header. */
@Serializable
sealed class ShareMessage {
    @Serializable
    @SerialName("hello")
    data class Hello(
        val profile: String,
        val min: Int,
        val version: Int,
        val capabilities: List<String>,
        val limits: WebLimits? = null,
    ) : ShareMessage()

    @Serializable
    @SerialName("hello_ack")
    data class HelloAck(
        val profile: String,
        val version: Int,
        val capabilities: List<String>,
        val limits: WebLimits? = null,
    ) : ShareMessage() {
        val typedFields get() = profile == ShareProfile.Web.prefix && ShareProtocol.TYPED_FIELDS in capabilities
    }

    @Serializable
    @SerialName("error")
    data class Error(val code: ShareError) : ShareMessage()

    @Serializable
    @SerialName("verified")
    data object Verified : ShareMessage()

    @Serializable
    @SerialName("ready")
    data object Ready : ShareMessage()

    @Serializable
    @SerialName("ping")
    data object Ping : ShareMessage()

    @Serializable
    @SerialName("pong")
    data object Pong : ShareMessage()

    @Serializable
    @SerialName("end")
    data object End : ShareMessage()

    @Serializable
    @SerialName("fill")
    class Fill(
        val id: Int,
        val url: String,
        val fields: List<String>,
    ) : ShareMessage() {
        val username get() = "username" in fields
        val password get() = "password" in fields

        init {
            require(url.length <= MAX_URL && url.all { it in '!'..'~' && it != '\\' && it != '"' })
            val path = url.indexOf('/', startIndex = "https://".length)
            require(path in 1..MAX_ORIGIN && originPattern.matches(url.substring(0, path)))
            require(id > 0 && fields.isNotEmpty() && fields.distinct().size == fields.size)
            if (fields.any { it != "username" && it != "password" }) {
                throw ShareViolation(ShareError.UNSUPPORTED_OPERATION)
            }
        }

        private companion object {
            const val MAX_ORIGIN = 267
            const val MAX_URL = 8192
            val originPattern = Regex("https://[a-z0-9-]+(?:[.][a-z0-9-]+)*(?::[1-9][0-9]{0,4})?")
        }
    }

    @Serializable
    @SerialName("fill_result")
    class FillResult(
        val id: Int,
        val remaining: Long,
        val values: Values,
    ) : ShareMessage()

    @Serializable
    class Values(
        val username: String?,
        val password: String?,
    )

    @Serializable
    @SerialName("preparing")
    data object Preparing : ShareMessage()

    @Serializable
    @SerialName("transfer_start")
    data class TransferStart(val manifestBytes: Int) : ShareMessage()

    @Serializable
    @SerialName("ack")
    data class Ack(val bytes: Int) : ShareMessage()

    @Serializable
    @SerialName("finish")
    data object Finish : ShareMessage()

    @Serializable
    @SerialName("received")
    data object Received : ShareMessage()
}
