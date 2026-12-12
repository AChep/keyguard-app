package com.artemchep.keyguard.common.service.settings.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.impl.GetPasskeyRelayServerImpl
import com.artemchep.keyguard.common.usecase.impl.PutPasskeyRelayServerImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SettingsRepositoryPasskeyRelayTest {
    @Test
    fun missingOrUnknownRelayUsesGoogle() = runTest {
        val store = JsonKeyValueStore()
        val repository = createRepository(store)
        val get = GetPasskeyRelayServerImpl(repository)
        assertNull(repository.getPasskeyRelayServer().first())
        assertEquals(PasskeyRelayServer.Google, get().first())

        store.getString("passkey.relay_server", "").setAndCommit("unknown").bind()
        assertEquals(PasskeyRelayServer.Google, get().first())
    }

    @Test
    fun customRelayRequiresAnUnassignedDecimalId() {
        for (input in listOf("", "0", "1", "255", "65536", "4294967807", "+511", "-511", "5.11", "host.net")) {
            assertNull(PasskeyRelayServer.parseCustom(input))
            assertNull(PasskeyRelayServer.fromKey("custom:$input"))
        }
        assertEquals(PasskeyRelayServer.Custom(256), PasskeyRelayServer.parseCustom("256"))
        assertEquals(PasskeyRelayServer.Custom(65535), PasskeyRelayServer.parseCustom("65535"))
        assertEquals("custom:511", PasskeyRelayServer.Custom(511).key)
        assertEquals(PasskeyRelayServer.Apple, PasskeyRelayServer.fromKey("apple"))
        assertEquals(PasskeyRelayServer.Google, PasskeyRelayServer.fromKey("google"))
    }

    @Test
    fun keyguardUsesTheSameSettingAsItsManuallyEnteredDomainId() {
        assertEquals("custom:273", PasskeyRelayServer.KEYGUARD.key)
        assertEquals(PasskeyRelayServer.KEYGUARD, PasskeyRelayServer.fromKey("custom:273"))
        assertEquals(PasskeyRelayServer.KEYGUARD, PasskeyRelayServer.parseCustom("273"))
    }

    @Test
    fun relayChoiceSurvivesBackupAndRestore() = runTest {
        val store = JsonKeyValueStore()
        val repository = createRepository(store)
        val put = PutPasskeyRelayServerImpl(repository)
        val servers = listOf(
            PasskeyRelayServer.Apple,
            PasskeyRelayServer.KEYGUARD,
            PasskeyRelayServer.Custom(511),
            PasskeyRelayServer.Google,
        )
        for (server in servers) {
            put(server).bind()
            assertEquals(server.key, store.getString("passkey.relay_server", "").first())
            val restored = createRepository(JsonKeyValueStore())
            restored.restore(repository.backup().bind()).bind()
            assertEquals(server, restored.getPasskeyRelayServer().first())
        }
    }

    private fun createRepository(store: JsonKeyValueStore) = SettingsRepositoryImpl(
        store = store,
        json = Json,
        base64Service = Base64ServiceImpl(),
    )
}
