@file:Suppress("ReturnCount") // An opening stops at the first wrapping that does not open.

package com.artemchep.keyguard.provider.nativeaccount.keys

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.codec.NATIVE_ACCOUNT_LABEL_PREFIX
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.nativecrypto.NativeCryptoErrorCode
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import com.artemchep.keyguard.nativecrypto.NativePasswordWrapCost
import com.artemchep.keyguard.nativecrypto.NativePasswordWrapParameters
import kotlin.io.encoding.Base64

/** What a wrapping is for: the `purpose` byte of its context. */
enum class NativeWrapPurpose(val byte: Byte) {
    /** The person's signing seed. */
    SigningSeed(0x01),

    /** A recovery kit's code while it waits to be saved. */
    KitCode(0x02),
}

/**
 * A secret opened with the app password, for one command: [close] wipes it, on every way out.
 */
class NativeOpenedSecret(val secret: ByteArray) : AutoCloseable {
    override fun close() {
        secret.fill(0)
    }

    override fun toString(): String = "NativeOpenedSecret([redacted])"
}

/**
 * Keys at rest: the person's signing seed and a
 * recovery kit's code are stored only wrapped under the app password, by Argon2id at no less
 * than 64 MiB, 3 passes and 4 lanes, with a salt the native library draws for each wrapping,
 * `hw` of the [hardwareKey], and the context `acct ‖ person ‖ purpose`. Argon2id is slow by
 * design: never call these under the vault's lock.
 */
class NativeKeyWrapping(private val hardwareKey: NativeHardwareKey) {
    /** Wraps [secret] of [person] in [account] for [purpose] under [password]. */
    fun wrap(
        account: Id,
        person: Id,
        purpose: NativeWrapPurpose,
        password: String,
        secret: ByteArray,
    ): NativeAccountToken.WrappedSecret {
        val hardware = hardwareKey.create()
        return try {
            wrap(account, person, purpose, password, secret, hardware?.hw ?: byteArrayOf(), hardware?.stored)
        } finally {
            hardware?.hw?.fill(0)
        }
    }

    /**
     * Opens [wrapped] with [password], or null where it does not open: another password, or a
     * wrapping made with a hardware key this device does not have.
     */
    fun open(
        account: Id,
        person: Id,
        purpose: NativeWrapPurpose,
        password: String,
        wrapped: NativeAccountToken.WrappedSecret,
    ): NativeOpenedSecret? {
        val hw = hardwareOf(wrapped) ?: return null
        return try {
            unwrap(account, person, purpose, password, wrapped, hw)
        } finally {
            hw.fill(0)
        }
    }

    /**
     * The `hw` of [wrapped], opened once: empty where it was made with no hardware key, null
     * where this device cannot open the one it was made with. The caller wipes it.
     */
    private fun hardwareOf(wrapped: NativeAccountToken.WrappedSecret): ByteArray? {
        val stored = wrapped.hardwareKey ?: return byteArrayOf()
        return hardwareKey.open(stored)
    }

    /** Opens [wrapped] with [password] and the [hw] it was made with; null where it does not open. */
    @Suppress("LongParameterList") // Each is its own binding of the wrapping.
    private fun unwrap(
        account: Id,
        person: Id,
        purpose: NativeWrapPurpose,
        password: String,
        wrapped: NativeAccountToken.WrappedSecret,
        hw: ByteArray,
    ): NativeOpenedSecret? {
        val passwordBytes = password.encodeToByteArray()
        return try {
            NativeCryptoPrimitives.passwordUnwrap(
                labelPrefix = NATIVE_ACCOUNT_LABEL_PREFIX,
                password = passwordBytes,
                hw = hw,
                context = context(account, person, purpose),
                parameters = NativePasswordWrapParameters(
                    salt = Base64.decode(wrapped.salt),
                    cost = NativePasswordWrapCost(
                        memoryKib = wrapped.memoryKib,
                        iterations = wrapped.passes,
                        parallelism = wrapped.lanes,
                    ),
                ),
                wrapped = Base64.decode(wrapped.wrapped),
            ).let(::NativeOpenedSecret)
        } catch (e: NativeCryptoException) {
            if (e.code != NativeCryptoErrorCode.AUTHENTICATION_FAILED) throw e
            null
        } finally {
            passwordBytes.fill(0)
        }
    }

    /** Opens the person's signing seed of [token] with [password], or null, see [open]. */
    fun openSigningSeed(
        token: NativeAccountToken,
        password: String,
    ): NativeOpenedSecret? = open(
        account = Id.parseHex(token.account),
        person = Id.parseHex(token.person),
        purpose = NativeWrapPurpose.SigningSeed,
        password = password,
        wrapped = token.signingSeed,
    )

    /**
     * Rewrap each usable secret independently. Keep a stale wrapping intact so that
     * it can still be recovered. Return null if neither secret opened.
     */
    fun rewrap(
        token: NativeAccountToken,
        oldPassword: String,
        newPassword: String,
    ): NativeAccountToken? {
        val account = Id.parseHex(token.account)
        val person = Id.parseHex(token.person)
        val signingSeed = token.signingSeed.let { wrapped ->
            rewrap(account, person, NativeWrapPurpose.SigningSeed, wrapped, oldPassword, newPassword)
        }
        val kitCode = token.kitCode?.let { wrapped ->
            rewrap(account, person, NativeWrapPurpose.KitCode, wrapped, oldPassword, newPassword)
        }
        if (signingSeed == null && kitCode == null) return null
        return token.copy(signingSeed = signingSeed ?: token.signingSeed, kitCode = kitCode ?: token.kitCode)
    }

    @Suppress("LongParameterList") // Each is its own binding of the wrapping.
    private fun rewrap(
        account: Id,
        person: Id,
        purpose: NativeWrapPurpose,
        wrapped: NativeAccountToken.WrappedSecret,
        oldPassword: String,
        newPassword: String,
    ): NativeAccountToken.WrappedSecret? {
        // The hardware key is opened once, and the same bytes open the old wrapping and make
        // the new one: it stays on the device it was made on, and nothing can hand back an
        // empty `hw` in between. The bytes and the opened secret are wiped on every way out.
        val hw = hardwareOf(wrapped) ?: return null
        try {
            val opened = unwrap(account, person, purpose, oldPassword, wrapped, hw) ?: return null
            return opened.use {
                wrap(account, person, purpose, newPassword, it.secret, hw, wrapped.hardwareKey)
            }
        } finally {
            hw.fill(0)
        }
    }

    @Suppress("LongParameterList") // Each is its own binding of the wrapping.
    private fun wrap(
        account: Id,
        person: Id,
        purpose: NativeWrapPurpose,
        password: String,
        secret: ByteArray,
        hw: ByteArray,
        hardwareStored: String?,
    ): NativeAccountToken.WrappedSecret {
        val passwordBytes = password.encodeToByteArray()
        val wrapping = try {
            NativeCryptoPrimitives.passwordWrap(
                labelPrefix = NATIVE_ACCOUNT_LABEL_PREFIX,
                password = passwordBytes,
                hw = hw,
                context = context(account, person, purpose),
                secret = secret,
            )
        } finally {
            passwordBytes.fill(0)
        }
        val parameters = wrapping.parameters
        return NativeAccountToken.WrappedSecret(
            salt = Base64.encode(parameters.salt),
            memoryKib = parameters.cost.memoryKib,
            passes = parameters.cost.iterations,
            lanes = parameters.cost.parallelism,
            wrapped = Base64.encode(wrapping.wrapped),
            hardwareKey = hardwareStored,
        )
    }

    /** `acct ‖ person ‖ purpose`. */
    private fun context(
        account: Id,
        person: Id,
        purpose: NativeWrapPurpose,
    ): ByteArray = account.toByteArray() + person.toByteArray() + byteArrayOf(purpose.byte)
}
