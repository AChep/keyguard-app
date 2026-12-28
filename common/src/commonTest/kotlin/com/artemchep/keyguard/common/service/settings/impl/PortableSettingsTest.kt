package com.artemchep.keyguard.common.service.settings.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class PortableSettingsTest {
    @Test
    fun restoredSettingsCannotEnableInstalledFeatures() = runTest {
        val store = JsonKeyValueStore()
        fun settings(portable: Boolean) = SettingsRepositoryImpl(store, Json, Base64ServiceImpl(), portable)
        with(settings(portable = false)) {
            setVaultPersist(true).bind()
            setStartInBackground(true).bind()
            setCloseToTray(true).bind()
            setBrowserExtensionEnabled(true).bind()
            setBrowserExtensionWebSocket(true).bind()
            setGpgAgent(true).bind()
            setSshAgent(true).bind()
        }
        for (portable in listOf(true, false)) {
            with(settings(portable)) {
                assertEquals(!portable, getVaultPersist().first())
                assertEquals(!portable, getStartInBackground().first())
                assertEquals(!portable, getCloseToTray().first())
                assertEquals(!portable, getBrowserExtensionEnabled().first())
                assertEquals(!portable, getBrowserExtensionWebSocket().first())
                assertEquals(!portable, getGpgAgent().first())
                assertEquals(!portable, getSshAgent().first())
            }
        }
    }
}
