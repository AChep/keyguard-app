package com.artemchep.keyguard.common.service.settings.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.VaultSettingsKeyValueStore
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkProxyPreferenceTest {
    @Test
    fun `defaults to the system proxy`() = runTest {
        val repository = createRepository()
        assertEquals(NetworkProxyConfig(), repository.getNetworkProxy().first())
    }

    @Test
    fun `round-trips the proxy`() = runTest {
        val store = JsonKeyValueStore()
        val config = NetworkProxyConfig(
            mode = NetworkProxyConfig.Mode.SOCKS5,
            host = "proxy.example.com",
            port = 1080,
            username = "user",
            password = Password("secret"),
        )
        createRepository(store).setNetworkProxy(config).bind()
        // A new repository reads what the first one stored.
        assertEquals(config, createRepository(store).getNetworkProxy().first())
    }

    @Test
    fun `hides the password in the string form`() {
        val text = NetworkProxyConfig(
            mode = NetworkProxyConfig.Mode.HTTP,
            host = "proxy.example.com",
            port = 8080,
            username = "user",
            password = Password("secret"),
        ).toString()
        assertFalse("secret" in text)
        assertTrue("user" in text)
    }

    private fun createRepository(
        store: KeyValueStore = JsonKeyValueStore(),
    ) = VaultSettingsRepositoryImpl(
        store = object : VaultSettingsKeyValueStore, KeyValueStore by store {},
        json = Json,
    )
}
