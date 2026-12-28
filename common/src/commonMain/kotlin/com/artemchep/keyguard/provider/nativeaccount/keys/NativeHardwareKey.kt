package com.artemchep.keyguard.provider.nativeaccount.keys

/**
 * `hw` of a wrapping: 32 random bytes that the device stores only
 * encrypted under a key its hardware holds and does not give out.
 *
 * @property hw the 32 bytes, the caller's to wipe.
 * @property stored what the token keeps, which only that hardware opens.
 */
class NativeHardwareSecret(
    val hw: ByteArray,
    val stored: String,
) {
    override fun toString(): String = "NativeHardwareSecret([redacted])"
}

/**
 * The platform's key that does not leave its hardware, for wrapping. Where a platform has
 * none, `hw` is empty, and a copy of the storage can be tried against the app password,
 * slowed only by Argon2id.
 */
interface NativeHardwareKey {
    /** A new `hw`, or null where the platform has no such key. */
    fun create(): NativeHardwareSecret?

    /** The `hw` that [stored] holds, or null where this device cannot open it. */
    fun open(stored: String): ByteArray?

    /** Deletes what [stored] needs on the platform; `true` once nothing of it is left. */
    fun delete(stored: String): Boolean
}

/**
 * The platform has no hardware key, so `hw` is empty. It is bound on every platform today:
 * Android's and Apple's key stores are not wired yet.
 */
class NoNativeHardwareKey : NativeHardwareKey {
    override fun create(): NativeHardwareSecret? = null

    override fun open(stored: String): ByteArray? = null

    override fun delete(stored: String): Boolean = true
}
