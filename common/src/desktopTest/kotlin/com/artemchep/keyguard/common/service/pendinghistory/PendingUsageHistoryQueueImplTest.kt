package com.artemchep.keyguard.common.service.pendinghistory

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.exposed.TestExposedDatabaseManager
import com.artemchep.keyguard.common.service.database.exposed.createExposedTestDatabase
import com.artemchep.keyguard.common.service.database.exposed.createExposedTestDriver
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import com.artemchep.keyguard.nativecrypto.NativeSshKeyType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PendingUsageHistoryQueueImplTest {
    companion object {
        private const val RSA_KEY_BITS = 2048

        private val keyPair by lazy {
            val material = NativeCrypto.ssh.generate(
                type = NativeSshKeyType.RSA,
                rsaBits = RSA_KEY_BITS,
            )
            val description = NativeCrypto.ssh.describe(
                type = NativeSshKeyType.RSA,
                privateKey = material.privateKey,
                publicKey = material.publicKey,
            )
            val export = NativeCrypto.ssh.exportCxf(
                privateKeyPem = description.privateKeyPem,
                publicKeyOpenSsh = description.publicKeyOpenSsh,
            )
            val privateKeyPkcs8 = export.privateKeyPkcs8
            val publicKeySpki = NativeCryptoPrimitives
                .rsaPublicKeySpkiFromPkcs8(privateKeyPkcs8)
            privateKeyPkcs8 to publicKeySpki
        }
    }

    private val json = Json
    private val settingsRepository = SettingsRepositoryImpl(
        store = JsonKeyValueStore(),
        json = json,
        base64Service = Base64ServiceImpl(),
    )

    private val driver = createExposedTestDriver()
    private val queue = PendingUsageHistoryQueueImpl(
        databaseManager = TestExposedDatabaseManager(createExposedTestDatabase(driver)),
        settingsRepository = settingsRepository,
        json = json,
        dispatcher = Dispatchers.Unconfined,
        logRepository = LogRepositoryBridge(emptyList()),
    )

    // A later enqueue checks row existence, so the queue's output alone cannot
    // tell us whether it still holds a removed caller's key.
    private val indexedIds: Map<*, *>
        get() = queue.javaClass.getDeclaredField("coalescenceIds")
            .apply { isAccessible = true }
            .get(queue) as Map<*, *>

    @AfterTest
    fun close() {
        driver.close()
    }

    private suspend fun provisionPublicKey() {
        val (_, publicKeySpki) = keyPair
        settingsRepository.setExposedContentPublicKey(publicKeySpki)
            .bind()
    }

    @Test
    fun `events are dropped until a public key is provisioned`() = runTest {
        queue.enqueue(event(id = "a")).bind()

        assertTrue(queue.get().bind().isEmpty())
    }

    @Test
    fun `events without a coalescence key accumulate`() = runTest {
        provisionPublicKey()

        queue.enqueue(event(id = "a")).bind()
        queue.enqueue(event(id = "b")).bind()

        assertEquals(listOf("a", "b"), queue.get().bind().map { it.id })
    }

    @Test
    fun `coalesced events overwrite a single row keeping the latest payload`() = runTest {
        provisionPublicKey()

        queue.enqueue(
            event(id = "a", responseType = "FIRST", coalescenceKey = "k", timestamp = 1L),
        ).bind()
        queue.enqueue(
            event(id = "b", responseType = "SECOND", coalescenceKey = "k", timestamp = 2L),
        ).bind()

        val row = queue.get().bind().single()
        assertEquals("a", row.id)
        assertEquals(2L, row.timestampEpochMilliseconds)
        val (privateKeyPkcs8, _) = keyPair
        val plaintext = PendingUsageHistoryEnvelope.open(privateKeyPkcs8, row.payload)
        val payload = json.decodeFromString<PendingUsageHistoryPayload>(plaintext.decodeToString())
        assertEquals("SECOND", payload.responseType)
    }

    @Test
    fun `different coalescence keys keep separate rows`() = runTest {
        provisionPublicKey()

        queue.enqueue(event(id = "a", coalescenceKey = "k1")).bind()
        queue.enqueue(event(id = "b", coalescenceKey = "k2")).bind()

        assertEquals(2, queue.get().bind().size)
    }

    @Test
    fun `a flushed row id is never reused for a later coalesced event`() = runTest {
        provisionPublicKey()

        queue.enqueue(event(id = "a", coalescenceKey = "k")).bind()
        // Simulate the flusher draining the row; its id is now recorded
        // as an eventId in the vault tables and must not be re-issued.
        queue.remove("a").bind()
        assertTrue(indexedIds.isEmpty())
        queue.enqueue(event(id = "b", coalescenceKey = "k")).bind()

        val row = queue.get().bind().single()
        assertNotEquals("a", row.id)
        assertEquals("b", row.id)
    }

    private suspend fun fillQueue() {
        provisionPublicKey()
        // Tied timestamps evict by id, independently of insertion order.
        for (i in 255 downTo 0) {
            queue.enqueue(event(id = "id-$i", coalescenceKey = "key-$i")).bind()
        }
    }

    @Test
    fun `overflow and flushing retain only keys of queued rows`() = runTest {
        fillQueue()
        // Refresh the oldest row, so id-1 is evicted first.
        queue.enqueue(event(id = "refresh", coalescenceKey = "key-0", timestamp = 2L)).bind()
        queue.enqueue(event(id = "id-256", coalescenceKey = "key-256")).bind()

        assertEquals(256, indexedIds.size)
        assertEquals("id-0", indexedIds["key-0"])
        assertEquals("id-256", indexedIds["key-256"])
        assertTrue("key-1" !in indexedIds)

        queue.enqueue(event(id = "keyless")).bind()
        assertEquals(255, indexedIds.size)
        assertTrue("key-10" !in indexedIds)

        queue.enqueue(event(id = "updated", coalescenceKey = "key-0", timestamp = 3L)).bind()
        queue.enqueue(event(id = "fresh", coalescenceKey = "key-1")).bind()
        val rows = queue.get().bind()
        assertEquals(256, rows.size)
        assertEquals(3L, rows.single { it.id == "id-0" }.timestampEpochMilliseconds)
        assertEquals("fresh", indexedIds["key-1"])
        assertEquals(rows.map { it.id }.toSet() - "keyless", indexedIds.values.toSet())

        rows.forEach { queue.remove(it.id).bind() }
        assertTrue(indexedIds.isEmpty())
    }

    @Test
    fun `a failed insert rolls back eviction without changing the index`() = runTest {
        fillQueue()
        val before = indexedIds.toMap()
        driver.execute(
            identifier = null,
            sql = """
                CREATE TRIGGER reject_insert BEFORE INSERT ON pendingUsageHistory
                BEGIN SELECT RAISE(ABORT, 'insert'); END
            """.trimIndent(),
            parameters = 0,
        )

        assertFailsWith<SQLException> {
            queue.enqueue(event(id = "failed", coalescenceKey = "new")).bind()
        }

        assertEquals(before, indexedIds)
        assertEquals(before.values.toSet(), queue.get().bind().map { it.id }.toSet())
    }

    @Test
    fun `a failed removal preserves coalescing`() = runTest {
        provisionPublicKey()
        queue.enqueue(event(id = "a", coalescenceKey = "k")).bind()
        driver.execute(
            identifier = null,
            sql = """
                CREATE TRIGGER reject_delete BEFORE DELETE ON pendingUsageHistory
                BEGIN SELECT RAISE(ABORT, 'delete'); END
            """.trimIndent(),
            parameters = 0,
        )

        assertFailsWith<SQLException> { queue.remove("a").bind() }

        queue.enqueue(event(id = "b", coalescenceKey = "k")).bind()
        assertEquals("a", queue.get().bind().single().id)
    }
}

private fun event(
    id: String,
    responseType: String = "SUCCESS",
    coalescenceKey: String? = null,
    timestamp: Long = 1L,
) = PendingUsageHistory(
    id = id,
    protocol = PendingUsageHistory.Protocol.SSH,
    sessionId = "test-session",
    caller = "caller",
    requestType = "AGENT_LIST_KEYS",
    responseType = responseType,
    cipherId = null,
    fingerprint = null,
    keygrip = null,
    timestampEpochMilliseconds = timestamp,
    coalescenceKey = coalescenceKey,
)
