@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.bindBlocking
import com.artemchep.keyguard.common.model.AttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineAllImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineMaxSizeImpl
import com.artemchep.keyguard.common.usecase.impl.GetAttachmentsOfflineMaxSizeVariantsImpl
import com.artemchep.keyguard.common.usecase.impl.PutAttachmentsOfflineMaxSizeImpl
import com.artemchep.keyguard.feature.home.settings.component.SettingIi
import com.artemchep.keyguard.feature.home.settings.component.formatAttachmentsOfflineMaxSize
import com.artemchep.keyguard.feature.home.settings.component.settingAttachmentsOfflineMaxSizeProvider
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class AttachmentsOfflineMaxSizeSettingTest {
    private val settings = SettingsRepositoryImpl(JsonKeyValueStore(), Json, Base64ServiceImpl())

    private val windowCoroutineScope = object : WindowCoroutineScope {
        override val coroutineContext = Dispatchers.Unconfined
    }

    private val getAttachmentsOfflineMaxSize = GetAttachmentsOfflineMaxSizeImpl(settings)

    private val provider = settingAttachmentsOfflineMaxSizeProvider(
        getAttachmentsOfflineAll = GetAttachmentsOfflineAllImpl(settings),
        getAttachmentsOfflineMaxSize = getAttachmentsOfflineMaxSize,
        getAttachmentsOfflineMaxSizeVariants = GetAttachmentsOfflineMaxSizeVariantsImpl(),
        putAttachmentsOfflineMaxSize = PutAttachmentsOfflineMaxSizeImpl(settings),
        windowCoroutineScope = windowCoroutineScope,
        context = LeContext(),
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
            assertTrue("size" in item.search!!.tokens)

            settings.setAttachmentsOfflineAll(false).bind()
            assertNull(items.next())
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `picker saves the chosen size and marks it selected`() {
        settings.setAttachmentsOfflineAll(true).bindBlocking()

        val initial = runBlocking { assertNotNull(provider.first()) }
        withPicker(initial) { picker ->
            assertEquals(listOf(AttachmentsOfflineMaxSize.DEFAULT), picker.selected())
            nodeWithText("8.0 MB")
            clickText(TITLE)
            advanceTimeBy(1_000L)
            clickMenuOption("32.0 MB")
        }
        assertEquals(32_000_000L, runBlocking { getAttachmentsOfflineMaxSize().first() })

        val updated = runBlocking { assertNotNull(provider.first()) }
        withPicker(updated) { picker ->
            assertEquals(listOf(32_000_000L), picker.selected())
            nodeWithText("32.0 MB")
            clickText(TITLE)
            advanceTimeBy(1_000L)
            clickMenuOption("No limit")
        }
        assertEquals(AttachmentsOfflineMaxSize.NO_LIMIT, runBlocking { getAttachmentsOfflineMaxSize().first() })

        val last = runBlocking { assertNotNull(provider.first()) }
        withPicker(last) { picker ->
            assertEquals(listOf(AttachmentsOfflineMaxSize.NO_LIMIT), picker.selected())
            nodeWithText("No limit")
        }
    }

    @Test
    fun `picker shows a stored size that is not a preset as its text`() {
        settings.setAttachmentsOfflineAll(true).bindBlocking()
        settings.setAttachmentsOfflineMaxSize(16_000_000L).bindBlocking()

        val item = runBlocking { assertNotNull(provider.first()) }
        withPicker(item) { picker ->
            assertEquals(AttachmentsOfflineMaxSize.variants, picker.options())
            assertEquals(emptyList(), picker.selected())
            nodeWithText("16.0 MB")
        }
    }

    @Test
    fun `sizes show in SI units and no limit as text`() = runBlocking {
        val context = LeContext()
        assertEquals("8.0 MB", formatAttachmentsOfflineMaxSize(AttachmentsOfflineMaxSize.DEFAULT, context))
        assertEquals("No limit", formatAttachmentsOfflineMaxSize(AttachmentsOfflineMaxSize.NO_LIMIT, context))
    }

    private suspend fun <T> Channel<T>.next(): T = withTimeout(10.seconds) { receive() }

    private fun withPicker(
        item: SettingIi,
        test: ImageComposeScene.(RecordingPickerComponents) -> Unit,
    ) {
        val components = RecordingPickerComponents()
        withScene({
            CompositionLocalProvider(LocalSettingPaneComponents provides components) {
                item.content()
            }
        }) {
            test(components)
        }
    }
}

private const val TITLE = "Maximum attachment size"

private const val OPTION_ID_PREFIX = "settings.attachmentsOfflineMaxSize."

/** Renders the settings as the pane does, and keeps the dropdown of the picker. */
private class RecordingPickerComponents : SettingPaneComponents by SettingPaneComponentsDefault {
    var dropdown: List<ContextItem> = emptyList()

    /** The sizes the dropdown offers, in bytes. */
    fun options(): List<Long> = dropdown
        .filterIsInstance<FlatItemAction>()
        .map { it.size() }

    /** The sizes the dropdown marks as selected, in bytes. */
    fun selected(): List<Long> = dropdown
        .filterIsInstance<FlatItemAction>()
        .filter { it.selected }
        .map { it.size() }

    private fun FlatItemAction.size() = assertNotNull(id)
        .removePrefix(OPTION_ID_PREFIX)
        .toLong()

    @Composable
    override fun KgPicker(
        icon: ImageVector?,
        subIcon: ImageVector?,
        title: @Composable (RowScope.() -> Unit),
        titleText: String,
        text: @Composable (RowScope.() -> Unit)?,
        trailing: @Composable (RowScope.() -> Unit)?,
        footer: @Composable (ColumnScope.() -> Unit)?,
        dropdown: List<ContextItem>,
    ) {
        this.dropdown = dropdown
        SettingPaneComponentsDefault.KgPicker(
            icon = icon,
            subIcon = subIcon,
            title = title,
            titleText = titleText,
            text = text,
            trailing = trailing,
            footer = footer,
            dropdown = dropdown,
        )
    }
}
