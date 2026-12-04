@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.settings

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.bindBlocking
import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineAllImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineNetworkImpl
import com.artemchep.keyguard.common.usecase.impl.PutAttachmentsOfflineNetworkImpl
import com.artemchep.keyguard.feature.home.settings.component.SettingIi
import com.artemchep.keyguard.feature.home.settings.component.settingAttachmentsOfflineNetworkProvider
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.nodeWithText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttachmentsOfflineNetworkSettingTest {
    private val settings = SettingsRepositoryImpl(JsonKeyValueStore(), Json, Base64ServiceImpl())

    private val windowCoroutineScope = object : WindowCoroutineScope {
        override val coroutineContext = Dispatchers.Unconfined
    }

    private val getAttachmentsOfflineNetwork = GetAttachmentsOfflineNetworkImpl(settings)

    private val provider = settingAttachmentsOfflineNetworkProvider(
        getAttachmentsOfflineAll = GetAttachmentsOfflineAllImpl(settings),
        getAttachmentsOfflineNetwork = getAttachmentsOfflineNetwork,
        putAttachmentsOfflineNetwork = PutAttachmentsOfflineNetworkImpl(settings),
        windowCoroutineScope = windowCoroutineScope,
    )

    @Test
    fun `picker is shown only while attachments are kept offline`() = runBlocking {
        // One collector for the whole test, as the settings pane has.
        val items = Channel<SettingIi?>(Channel.UNLIMITED)
        val job = launch {
            provider.collect { items.send(it) }
        }
        try {
            assertNull(items.next())

            settings.setAttachmentsOfflineAll(true).bind()
            val item = assertNotNull(items.next())
            assertEquals("about", item.search?.group)
            assertTrue("unmetered" in item.search!!.tokens)

            settings.setAttachmentsOfflineAll(false).bind()
            assertNull(items.next())
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `picker saves the chosen network and marks it selected`() {
        settings.setAttachmentsOfflineAll(true).bindBlocking()

        val initial = runBlocking { assertNotNull(provider.first()) }
        withPicker(initial) { picker ->
            assertEquals(listOf("any", "unmetered"), picker.optionIds(OPTION_ID_PREFIX))
            assertEquals(listOf(AttachmentsOfflineNetwork.UNMETERED.code), picker.selectedIds(OPTION_ID_PREFIX))
            nodeWithText("Unmetered networks only")
            clickText(TITLE)
            advanceTimeBy(1_000L)
            clickMenuOption("Any network")
        }
        assertEquals(AttachmentsOfflineNetwork.ANY, runBlocking { getAttachmentsOfflineNetwork().first() })

        val updated = runBlocking { assertNotNull(provider.first()) }
        withPicker(updated) { picker ->
            assertEquals(listOf(AttachmentsOfflineNetwork.ANY.code), picker.selectedIds(OPTION_ID_PREFIX))
            nodeWithText("Any network")
            clickText(TITLE)
            advanceTimeBy(1_000L)
            clickMenuOption("Unmetered networks only")
        }
        assertEquals(AttachmentsOfflineNetwork.UNMETERED, runBlocking { getAttachmentsOfflineNetwork().first() })
    }
}

private const val TITLE = "Download over"

private const val OPTION_ID_PREFIX = "settings.attachmentsOfflineNetwork."
