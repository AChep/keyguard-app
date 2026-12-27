package com.artemchep.keyguard.provider.keyguard

import com.artemchep.keyguard.common.model.Argon2Mode
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.crypto.NativeCryptoGenerator

/**
 * TEST ONLY: the real crypto, with Argon2 at the least cost it takes: a test device seals its
 * authority key several times, and each one takes a fraction of a second at the cost of the app.
 * A key sealed with it opens only with it.
 */
internal class CheapArgon2CryptoGenerator(
    private val delegate: CryptoGenerator = NativeCryptoGenerator(),
) : CryptoGenerator by delegate {
    override fun argon2(
        mode: Argon2Mode,
        seed: ByteArray,
        salt: ByteArray,
        iterations: Int,
        memoryKb: Int,
        parallelism: Int,
    ): ByteArray = delegate.argon2(
        mode = mode,
        seed = seed,
        salt = salt,
        iterations = 1,
        memoryKb = MIN_MEMORY_KB_PER_LANE * parallelism,
        parallelism = parallelism,
    )

    private companion object {
        /** Argon2 takes no less memory than 8 blocks of 1 KiB for each lane. */
        const val MIN_MEMORY_KB_PER_LANE = 8
    }
}
