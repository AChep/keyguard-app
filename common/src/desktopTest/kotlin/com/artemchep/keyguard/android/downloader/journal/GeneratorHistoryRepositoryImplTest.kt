package com.artemchep.keyguard.android.downloader.journal

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.model.KeyPairRaw
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.crypto.NativeKeyPairGenerator
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class GeneratorHistoryRepositoryImplTest {
    @Test
    fun `cleanup deletes expired rows beyond the visible limit and keeps the cutoff`() = runTest {
        val database = createUploadTestDatabase()
        val dao = database.generatorHistoryQueries
        val base64 = Base64ServiceImpl()
        val repository = GeneratorHistoryRepositoryImpl(
            databaseManager = UploadTestVaultDatabaseManager(database),
            base64Service = base64,
            keyPairGenerator = NativeKeyPairGenerator(base64),
            json = Json,
            dispatcher = UnconfinedTestDispatcher(),
        )

        dao.transaction {
            repeat(1002) { index ->
                dao.insert(
                    value_ = "value-$index",
                    createdAt = Instant.fromEpochMilliseconds(index.toLong()),
                    isPassword = true,
                    isUsername = false,
                    isEmailRelay = null,
                    isSshKey = null,
                    isGpgKey = null,
                )
            }
        }
        repository.removeOlderThan(Instant.fromEpochMilliseconds(1000)).bind()

        val remaining = dao.get(Long.MAX_VALUE).executeAsList()
        assertEquals(listOf("value-1001", "value-1000"), remaining.map { it.value_ })
    }

    @Test
    fun `a key pair entity keeps its type through json`() {
        val base64 = Base64ServiceImpl()
        val serialNames = mapOf(
            KeyPair.Type.ED25519 to "ed25519",
            KeyPair.Type.RSA to "rsa",
            KeyPair.Type.MLDSA44_ED25519 to "mldsa44-ed25519",
            KeyPair.Type.ECDSA_P256 to "ecdsa-p256",
            KeyPair.Type.ECDSA_P384 to "ecdsa-p384",
            KeyPair.Type.ECDSA_P521 to "ecdsa-p521",
        )
        assertEquals(KeyPair.Type.entries.toSet(), serialNames.keys)
        for ((type, serialName) in serialNames) {
            val raw = KeyPairRaw(
                type = type,
                privateKey = KeyPairRaw.KeyParameter(byteArrayOf(1, 2, 3)),
                publicKey = KeyPairRaw.KeyParameter(byteArrayOf(4, 5)),
            )
            val text = Json.encodeToString(with(base64) { KeyPairEntity.of(raw) })
            assertTrue(text.contains(""""type":"$serialName""""), text)

            val decoded = with(base64) {
                Json.decodeFromString<KeyPairEntity>(text).toDomain()
            }
            assertEquals(type, decoded.type)
            assertContentEquals(raw.privateKey.encoded, decoded.privateKey.encoded)
            assertContentEquals(raw.publicKey.encoded, decoded.publicKey.encoded)
        }
    }
}
