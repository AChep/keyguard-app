package com.artemchep.keyguard.common.service.settings.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsRepositoryAutofillKeyboardTest {
    @Test
    fun `move to the next field defaults on and round trips`() = runTest {
        val repository = createRepository()
        assertTrue(repository.getAutofillKeyboardMoveToNextField().first())

        repository.setAutofillKeyboardMoveToNextField(false).bind()
        assertFalse(repository.getAutofillKeyboardMoveToNextField().first())
        repository.setAutofillKeyboardMoveToNextField(true).bind()
        assertTrue(repository.getAutofillKeyboardMoveToNextField().first())
    }

    @Test
    fun `switch back defaults on and round trips`() = runTest {
        val repository = createRepository()
        assertTrue(repository.getAutofillKeyboardSwitchBack().first())

        repository.setAutofillKeyboardSwitchBack(false).bind()
        assertFalse(repository.getAutofillKeyboardSwitchBack().first())
        repository.setAutofillKeyboardSwitchBack(true).bind()
        assertTrue(repository.getAutofillKeyboardSwitchBack().first())
    }

    @Test
    fun `both are part of the exported settings`() = runTest {
        val repository = createRepository()
        repository.setAutofillKeyboardMoveToNextField(false).bind()
        repository.setAutofillKeyboardSwitchBack(false).bind()
        val keys = repository.getPrefs(includeInternalPrefs = false).map { it.key }
        assertTrue("autofill.keyboard_move_to_next_field" in keys)
        assertTrue("autofill.keyboard_switch_back" in keys)

        val restored = createRepository()
        restored.restore(repository.backup().bind()).bind()
        assertFalse(restored.getAutofillKeyboardMoveToNextField().first())
        assertFalse(restored.getAutofillKeyboardSwitchBack().first())
    }

    private fun createRepository() = SettingsRepositoryImpl(
        store = JsonKeyValueStore(),
        json = Json,
        base64Service = Base64ServiceImpl(),
    )
}
