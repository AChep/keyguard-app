package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.exception.UnsupportedMasterKdfVersionException
import com.artemchep.keyguard.common.io.bindBlocking
import com.artemchep.keyguard.common.model.Argon2Mode
import com.artemchep.keyguard.common.model.CryptoHashAlgorithm
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterPassword
import com.artemchep.keyguard.common.model.MasterPasswordHash
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.test.TestCryptoGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GenerateMasterKeyUseCaseImplTest {
    @Test
    fun `v0 master key uses PBKDF2 10000 iterations`() {
        val cryptoGenerator = RecordingCryptoGenerator()
        val useCase = GenerateMasterKeyUseCaseImpl(
            logRepository = LogRepositoryBridge(emptyList()),
            cryptoGenerator = cryptoGenerator,
        )

        useCase(
            password = MasterPassword.of("password"),
            salt = MasterPasswordHash(
                kdf = MasterKdf.Pbkdf2Legacy,
                byteArray = byteArrayOf(1, 2, 3, 4),
            ),
        ).bindBlocking()

        assertEquals(1, cryptoGenerator.pbkdf2Calls.size)
        assertEquals(10_000, cryptoGenerator.pbkdf2Calls.single().iterations)
        assertEquals(
            KdfInput(seed = "password".encodeToByteArray().toList(), salt = listOf(1, 2, 3, 4)),
            cryptoGenerator.kdfInputs.single(),
        )
        assertEquals(0, cryptoGenerator.argon2Calls.size)
    }

    @Test
    fun `master key output keeps v0 version`() {
        val cryptoGenerator = RecordingCryptoGenerator()
        val useCase = GenerateMasterKeyUseCaseImpl(
            logRepository = LogRepositoryBridge(emptyList()),
            cryptoGenerator = cryptoGenerator,
        )

        val key = useCase(
            password = MasterPassword.of("password"),
            salt = MasterPasswordHash(
                kdf = MasterKdf.Pbkdf2Legacy,
                byteArray = byteArrayOf(9, 8, 7),
            ),
        ).bindBlocking()

        assertEquals(MasterKdfVersion.V0, key.version)
    }

    @Test
    fun `v1 master key uses Argon2 path`() {
        val cryptoGenerator = RecordingCryptoGenerator()
        val useCase = GenerateMasterKeyUseCaseImpl(
            logRepository = LogRepositoryBridge(emptyList()),
            cryptoGenerator = cryptoGenerator,
        )

        val key = useCase(
            password = MasterPassword.of("password"),
            salt = MasterPasswordHash(
                kdf = MasterKdf.Argon2id.V1,
                byteArray = byteArrayOf(5, 6, 7, 8),
            ),
        ).bindBlocking()

        assertEquals(MasterKdfVersion.V1, key.version)
        assertEquals(0, cryptoGenerator.pbkdf2Calls.size)
        assertEquals(1, cryptoGenerator.argon2Calls.size)
        assertEquals(
            KdfInput(seed = "password".encodeToByteArray().toList(), salt = listOf(5, 6, 7, 8)),
            cryptoGenerator.kdfInputs.single(),
        )
        assertEquals(
            Argon2Call(
                mode = Argon2Mode.ARGON2_ID,
                iterations = 3,
                memoryKb = 65536,
                parallelism = 4,
            ),
            cryptoGenerator.argon2Calls.single(),
        )
    }

    @Test
    fun `custom master key uses its Argon2id parameters`() {
        val cryptoGenerator = RecordingCryptoGenerator()
        val useCase = GenerateMasterKeyUseCaseImpl(
            logRepository = LogRepositoryBridge(emptyList()),
            cryptoGenerator = cryptoGenerator,
        )

        val key = useCase(
            password = MasterPassword.of("password"),
            salt = MasterPasswordHash(
                kdf = MasterKdf.Argon2id(
                    iterations = 4,
                    memoryKib = 32768,
                    parallelism = 8,
                ),
                byteArray = byteArrayOf(5, 6, 7, 8),
            ),
        ).bindBlocking()

        assertEquals(
            Argon2Call(
                mode = Argon2Mode.ARGON2_ID,
                iterations = 4,
                memoryKb = 32768,
                parallelism = 8,
            ),
            cryptoGenerator.argon2Calls.single(),
        )
    }

    @Test
    fun `unsupported key version fails with typed exception`() {
        val cryptoGenerator = RecordingCryptoGenerator()
        val useCase = GenerateMasterKeyUseCaseImpl(
            logRepository = LogRepositoryBridge(emptyList()),
            cryptoGenerator = cryptoGenerator,
        )

        assertFailsWith<UnsupportedMasterKdfVersionException> {
            useCase(
                password = MasterPassword.of("password"),
                salt = MasterPasswordHash(
                    kdf = MasterKdf.Unsupported(MasterKdfVersion.fromRaw(999)),
                    byteArray = byteArrayOf(5, 6, 7, 8),
                ),
            ).bindBlocking()
        }
    }
}

internal data class Pbkdf2Call(
    val iterations: Int,
    val length: Int,
)

/** What a PBKDF2 or Argon2 call derives from. */
internal data class KdfInput(
    val seed: List<Byte>,
    val salt: List<Byte>,
)

internal data class Argon2Call(
    val mode: Argon2Mode,
    val iterations: Int,
    val memoryKb: Int,
    val parallelism: Int,
)

internal open class RecordingCryptoGenerator : TestCryptoGenerator() {
    val pbkdf2Calls = mutableListOf<Pbkdf2Call>()
    val argon2Calls = mutableListOf<Argon2Call>()
    val kdfInputs = mutableListOf<KdfInput>()

    override fun hkdf(
        seed: ByteArray,
        salt: ByteArray?,
        info: ByteArray?,
        length: Int,
    ): ByteArray = byteArrayOf()

    override fun pbkdf2(
        seed: ByteArray,
        salt: ByteArray,
        iterations: Int,
        length: Int,
    ): ByteArray {
        pbkdf2Calls += Pbkdf2Call(
            iterations = iterations,
            length = length,
        )
        kdfInputs += KdfInput(seed.toList(), salt.toList())
        return byteArrayOf(0x11)
    }

    override fun argon2(
        mode: Argon2Mode,
        seed: ByteArray,
        salt: ByteArray,
        iterations: Int,
        memoryKb: Int,
        parallelism: Int,
    ): ByteArray {
        argon2Calls += Argon2Call(
            mode = mode,
            iterations = iterations,
            memoryKb = memoryKb,
            parallelism = parallelism,
        )
        kdfInputs += KdfInput(seed.toList(), salt.toList())
        return byteArrayOf(0x22)
    }

    override fun seed(length: Int): ByteArray = byteArrayOf()

    override fun hmac(
        key: ByteArray,
        data: ByteArray,
        algorithm: CryptoHashAlgorithm,
    ): ByteArray = byteArrayOf()

    override fun hashSha1(data: ByteArray): ByteArray = byteArrayOf()

    override fun hashSha256(data: ByteArray): ByteArray = byteArrayOf()

    override fun hashMd5(data: ByteArray): ByteArray = byteArrayOf()

    override fun uuid(): String = "test-uuid"

    override fun random(): Int = 0

    override fun random(range: IntRange): Int = range.first
}
