package com.artemchep.keyguard.common.service.settings.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStoreStore
import com.artemchep.keyguard.common.service.state.impl.toJson
import com.artemchep.keyguard.common.service.state.impl.toMap
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AttachmentsOfflineAllPreferenceTest {
    @Test
    fun `defaults off and preserves restored true`() = runTest {
        val repository = createRepository()
        assertFalse(repository.getAttachmentsOfflineAll().first())
        repository.restore(mapOf("attachments_offline_all" to true)).bind()
        assertTrue(repository.getAttachmentsOfflineAll().first())
    }

    @Test
    fun `is part of the exported settings`() = runTest {
        val repository = createRepository()
        repository.setAttachmentsOfflineAll(true).bind()
        val prefs = repository.getPrefs(includeInternalPrefs = false)
        assertTrue(prefs.any { it.key == "attachments_offline_all" })
    }

    @Test
    fun `max size defaults to 8 MB and preserves a restored value`() = runTest {
        val repository = createRepository()
        assertEquals(8_000_000L, repository.getAttachmentsOfflineMaxSize().first())
        repository.restore(mapOf("attachments_offline_all.max_size" to 32_000_000L)).bind()
        assertEquals(32_000_000L, repository.getAttachmentsOfflineMaxSize().first())
    }

    @Test
    fun `max size round trips no limit across a reload`() = runTest {
        val backing = JsonTextStore()
        createRepository(JsonKeyValueStore(backing))
            .setAttachmentsOfflineMaxSize(AttachmentsOfflineMaxSize.NO_LIMIT)
            .bind()
        assertTrue(backing.text.orEmpty().contains(Long.MAX_VALUE.toString()))

        // A new store reads the text back, as after a restart.
        val reloaded = createRepository(JsonKeyValueStore(backing))
        assertEquals(AttachmentsOfflineMaxSize.NO_LIMIT, reloaded.getAttachmentsOfflineMaxSize().first())
    }

    @Test
    fun `max size reads a value that is not positive as the default`() = runTest {
        val repository = createRepository()
        listOf(0L, -5L).forEach { value ->
            repository.restore(mapOf("attachments_offline_all.max_size" to value)).bind()
            assertEquals(AttachmentsOfflineMaxSize.DEFAULT, repository.getAttachmentsOfflineMaxSize().first())
        }
    }

    @Test
    fun `max size is part of the exported settings`() = runTest {
        val repository = createRepository()
        repository.setAttachmentsOfflineMaxSize(128_000_000L).bind()
        val prefs = repository.getPrefs(includeInternalPrefs = false)
        assertTrue(prefs.any { it.key == "attachments_offline_all.max_size" })

        val restored = createRepository()
        restored.restore(repository.backup().bind()).bind()
        assertEquals(128_000_000L, restored.getAttachmentsOfflineMaxSize().first())
    }

    @Test
    fun `network defaults to unmetered and preserves a restored value`() = runTest {
        val repository = createRepository()
        assertEquals(AttachmentsOfflineNetwork.UNMETERED, repository.getAttachmentsOfflineNetwork().first())
        repository.restore(mapOf("attachments_offline_all.network" to "any")).bind()
        assertEquals(AttachmentsOfflineNetwork.ANY, repository.getAttachmentsOfflineNetwork().first())
    }

    @Test
    fun `network round trips its code across a reload`() = runTest {
        val backing = JsonTextStore()
        createRepository(JsonKeyValueStore(backing))
            .setAttachmentsOfflineNetwork(AttachmentsOfflineNetwork.ANY)
            .bind()
        assertTrue(backing.text.orEmpty().contains("\"attachments_offline_all.network\":\"any\""))

        // A new store reads the text back, as after a restart.
        val reloaded = createRepository(JsonKeyValueStore(backing))
        assertEquals(AttachmentsOfflineNetwork.ANY, reloaded.getAttachmentsOfflineNetwork().first())
    }

    @Test
    fun `network reads an unknown code as unmetered`() = runTest {
        val repository = createRepository()
        // For example, a code that a newer version writes.
        listOf("wifi_only", "").forEach { code ->
            repository.setAttachmentsOfflineNetwork(AttachmentsOfflineNetwork.ANY).bind()
            repository.restore(mapOf("attachments_offline_all.network" to code)).bind()
            assertEquals(AttachmentsOfflineNetwork.UNMETERED, repository.getAttachmentsOfflineNetwork().first())
        }
    }

    @Test
    fun `network is part of the exported settings`() = runTest {
        val repository = createRepository()
        repository.setAttachmentsOfflineNetwork(AttachmentsOfflineNetwork.ANY).bind()
        val prefs = repository.getPrefs(includeInternalPrefs = false)
        assertTrue(prefs.any { it.key == "attachments_offline_all.network" })

        val restored = createRepository()
        restored.restore(repository.backup().bind()).bind()
        assertEquals(AttachmentsOfflineNetwork.ANY, restored.getAttachmentsOfflineNetwork().first())
    }

    private fun createRepository(store: JsonKeyValueStore = JsonKeyValueStore()) = SettingsRepositoryImpl(
        store = store,
        json = Json,
        base64Service = Base64ServiceImpl(),
    )
}

/**
 * Keeps the settings as JSON text in memory, converted the way the file
 * store converts them.
 */
private class JsonTextStore : JsonKeyValueStoreStore {
    var text: String? = null

    override fun read(): IO<PersistentMap<String, Any?>> = ioEffect {
        text
            ?.let { Json.decodeFromString<JsonObject>(it).toMap().toPersistentMap() }
            ?: persistentMapOf()
    }

    override fun write(state: PersistentMap<String, Any?>): IO<Unit> = ioEffect {
        text = Json.encodeToString(state.toJson())
    }
}
