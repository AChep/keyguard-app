package com.artemchep.keyguard.util.yubikey

// HMAC_LT64 reserves the final byte of the 64-byte payload for padding.
internal const val YUBIKEY_MAX_CHALLENGE_LENGTH = 63
internal const val YUBIKEY_SECRET_LENGTH = 20
internal const val YUBIKEY_RESPONSE_LENGTH = 20

/** Device operations only: no vault, account, UI, or persistence policy. */
sealed class YubiKeyOperation(val slot: Int, val kind: Kind) {
    /** Safe to retain for reporting errors without retaining the operation payload. */
    enum class Kind { Inspect, ChallengeResponse, Provision }

    init { require(slot == 1 || slot == 2) }

    class Inspect(slot: Int) : YubiKeyOperation(slot, Kind.Inspect)
    /**
     * @param requireTouchWait only accept a response if this USB challenge
     * first reported waiting for touch.
     */
    class ChallengeResponse(
        slot: Int,
        val challenge: ByteArray,
        val requireTouchWait: Boolean = false,
    ) : YubiKeyOperation(slot, Kind.ChallengeResponse) {
        init { require(challenge.size in 1..YUBIKEY_MAX_CHALLENGE_LENGTH) }
    }
    class Provision(
        slot: Int,
        val challenge: ByteArray,
        val secret: ByteArray,
        val overwrite: Boolean,
        val requireTouch: Boolean = true,
    ) : YubiKeyOperation(slot, Kind.Provision) {
        init {
            require(challenge.size in 1..YUBIKEY_MAX_CHALLENGE_LENGTH)
            require(secret.size == YUBIKEY_SECRET_LENGTH)
        }
    }
}

sealed interface YubiKeyResult {
    data class SlotStatus(val configured: Boolean) : YubiKeyResult
    class Response(val bytes: ByteArray) : YubiKeyResult
}

/** A canceled coroutine must cancel an in-flight device operation. */
fun interface YubiKeyClient {
    suspend fun execute(operation: YubiKeyOperation): YubiKeyResult
}
