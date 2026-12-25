package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.nativecrypto.NativePasswordWrapCost
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeHardwareSecret
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Keys at rest, with the real native library. */
class NativeKeyWrappingTest {
    private val crypto = testNativeCrypto
    private val wrapping = NativeKeyWrapping(NoNativeHardwareKey())
    private val account = Id.of(crypto.randomBytes(32))

    @Test
    fun `a wrapping opens with its password and context, and with nothing else`() {
        val secret = crypto.randomBytes(32)
        val wrapped = wrap(NativeWrapPurpose.SigningSeed, "old", secret)
        assertEquals(NativePasswordWrapCost.MIN_MEMORY_KIB, wrapped.memoryKib)
        assertEquals(NativePasswordWrapCost.MIN_ITERATIONS, wrapped.passes)
        assertEquals(NativePasswordWrapCost.MIN_PARALLELISM, wrapped.lanes)
        assertNull(wrapped.hardwareKey)
        assertFalse(wrapped.wrapped in wrapped.toString())
        assertFalse(wrapped.salt in wrapped.toString())

        open(NativeWrapPurpose.SigningSeed, "old", wrapped)!!.use { assertContentEquals(secret, it.secret) }
        assertNull(open(NativeWrapPurpose.SigningSeed, "new", wrapped))
        // The purpose is part of the context: a kit's code is not a signing seed.
        assertNull(open(NativeWrapPurpose.KitCode, "old", wrapped))
        // Each wrapping has a salt of its own.
        assertNotEquals(wrapped.salt, wrap(NativeWrapPurpose.SigningSeed, "old", secret).salt)
    }

    @Test
    fun `a token's seed and kit code are wrapped again under a new password`() {
        val seed = crypto.randomBytes(32)
        val code = crypto.randomBytes(32)
        val token = NativeAccountToken(
            id = "local",
            account = account.toString(),
            type = NativeAccountToken.Type.Private,
            person = account.toString(),
            format = IMPLEMENTED_VERSION,
            sealingSecret = "",
            signingSeed = wrap(NativeWrapPurpose.SigningSeed, "old", seed),
            kitCode = wrap(NativeWrapPurpose.KitCode, "old", code),
        )

        assertNull(wrapping.rewrap(token, oldPassword = "mistyped", newPassword = "new"))
        val rewrapped = checkNotNull(wrapping.rewrap(token, oldPassword = "old", newPassword = "new"))

        assertEquals(token.copy(signingSeed = rewrapped.signingSeed, kitCode = rewrapped.kitCode), rewrapped)
        assertNotEquals(token.signingSeed.salt, rewrapped.signingSeed.salt)
        assertNull(wrapping.openSigningSeed(rewrapped, "old"))
        wrapping.openSigningSeed(rewrapped, "new")!!.use { assertContentEquals(seed, it.secret) }
        open(NativeWrapPurpose.KitCode, "new", checkNotNull(rewrapped.kitCode))!!.use {
            assertContentEquals(code, it.secret)
        }
        assertNull(open(NativeWrapPurpose.KitCode, "old", checkNotNull(rewrapped.kitCode)))
    }

    @Test
    fun `a wrapping made with a hardware key needs it, and keeps it when wrapped again`() {
        val hardware = RecordingHardwareKey()
        val wrapping = NativeKeyWrapping(hardware)
        val secret = crypto.randomBytes(32)
        val purpose = NativeWrapPurpose.SigningSeed
        val wrapped = wrapping.wrap(account, account, purpose, "old", secret)
        assertEquals("hw-1", wrapped.hardwareKey)
        // A copy of the storage alone, without the hardware key, opens nothing.
        assertNull(this.wrapping.open(account, account, purpose, "old", wrapped))
        wrapping.open(account, account, purpose, "old", wrapped)!!.use {
            assertContentEquals(secret, it.secret)
        }
        val token = NativeAccountToken(
            account = account.toString(),
            type = NativeAccountToken.Type.Private,
            person = account.toString(),
            format = IMPLEMENTED_VERSION,
            sealingSecret = "",
            signingSeed = wrapped,
        )
        val rewrapped = checkNotNull(wrapping.rewrap(token, "old", "new"))
        assertEquals("hw-1", rewrapped.signingSeed.hardwareKey)
        assertTrue(hardware.created == 1)
    }

    @Test
    fun `wrapping again opens the hardware key once and wraps with the same bytes`() {
        val hardware = RecordingHardwareKey()
        val wrapping = NativeKeyWrapping(hardware)
        val seed = crypto.randomBytes(32)
        val purpose = NativeWrapPurpose.SigningSeed
        val wrapped = wrapping.wrap(account, account, purpose, "old", seed)
        val token = NativeAccountToken(
            account = account.toString(),
            type = NativeAccountToken.Type.Private,
            person = account.toString(),
            format = IMPLEMENTED_VERSION,
            sealingSecret = "",
            signingSeed = wrapped,
        )
        // The hardware key answers once, and then gives nothing.
        hardware.answers = 1
        val rewrapped = checkNotNull(wrapping.rewrap(token, "old", "new"))
        assertEquals(0, hardware.answers, "The hardware key is opened once.")
        assertEquals("hw-1", rewrapped.signingSeed.hardwareKey)
        // The new wrapping is bound to the hardware key: it opens with it, and only with it.
        hardware.answers = Int.MAX_VALUE
        wrapping.openSigningSeed(rewrapped, "new")!!.use { assertContentEquals(seed, it.secret) }
        assertNull(this.wrapping.openSigningSeed(rewrapped, "new"))
        // A hardware key that gives nothing opens nothing, and wraps nothing again.
        hardware.answers = 0
        assertNull(wrapping.rewrap(rewrapped, "new", "newer"))
    }

    private fun wrap(
        purpose: NativeWrapPurpose,
        password: String,
        secret: ByteArray,
    ) = wrapping.wrap(account, account, purpose, password, secret)

    private fun open(
        purpose: NativeWrapPurpose,
        password: String,
        wrapped: NativeAccountToken.WrappedSecret,
    ) = wrapping.open(account, account, purpose, password, wrapped)

    /** A hardware key in memory: what it stores names its 32 bytes. */
    private class RecordingHardwareKey : NativeHardwareKey {
        private val keys = mutableMapOf<String, ByteArray>()
        var created = 0

        /** How many more times [open] answers. */
        var answers = Int.MAX_VALUE

        override fun create(): NativeHardwareSecret {
            created += 1
            val hw = ByteArray(32) { created.toByte() }
            val stored = "hw-$created"
            keys[stored] = hw.copyOf()
            return NativeHardwareSecret(hw, stored)
        }

        override fun open(stored: String): ByteArray? {
            if (answers <= 0) return null
            answers -= 1
            return keys[stored]?.copyOf()
        }

        override fun delete(stored: String): Boolean = keys.remove(stored) != null || true
    }
}
