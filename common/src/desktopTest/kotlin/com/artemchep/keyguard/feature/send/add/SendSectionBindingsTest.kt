package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.presentation.editor.ValidationResult
import com.artemchep.keyguard.test.MediumDateFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

class SendSectionBindingsTest {
    @Test
    fun renderingUsesTheControlsOwnedByTheForm() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val args = SendAddRoute.Args(DSend.Type.Text, text = "Initial")
        val form = SendForm(scope, args, MutableStateFlow(SendOwnershipData("account")))
        form.text.setText("Refreshed")
        val items = scope.produceTextSection(form)
        val text = items.filterIsInstance<EditorItem.Text>().single().state.value.value
        assertEquals("Refreshed", text.text)
        assertNotNull(text.onChange)("Refreshed!")
        assertNotNull(items.filterIsInstance<EditorItem.Switch>().single().state.value.onChange)(true)
        assertEquals("Refreshed!", form.capture().text)
        assertTrue(form.capture().hidden)
    }

    @Test
    fun customDatesAndNeverUseIndependentControls() = runTest {
        val scope = object : RememberStateFlowScope by AddStateTestScope(backgroundScope) {
            override val context = LeContext()
        }
        val args = SendAddRoute.Args(DSend.Type.Text)
        val form = SendForm(scope, args, MutableStateFlow(SendOwnershipData("account")))
        val options = scope.produceOptionsSection(
            form,
            args,
            false,
            MediumDateFormatter,
            flowOf(true),
            flowOf(ValidationResult()),
        )
        val selectors = options.first().filterIsInstance<EditorItem.Enum>().associateBy { it.id }
        val deletion = selectors.getValue(SendFields.deletionId).state.value.dropdown
        val expiration = selectors.getValue(SendFields.expirationId).state.value.dropdown
        assertFalse(deletion.any { it.id.endsWith(".infinite") })
        assertNotNull(deletion.single { it.id == "sendAdd.deletionDate.custom" }.onClick)()
        assertNull(form.capture().deletion.duration)
        assertEquals(Duration.INFINITE, form.capture().expiration.duration)
        val date = options.first().filterIsInstance<EditorItem.DateTime>().single()
        assertEquals(SendFields.deletion.id, date.id)
        assertNotNull(expiration.single { it.id == "sendAdd.expirationDate.duration.86400" }.onClick)()
        assertEquals(1.days, form.capture().expiration.duration)
        assertNotNull(expiration.single { it.id == "sendAdd.expirationDate.infinite" }.onClick)()
        assertEquals(Duration.INFINITE, form.capture().expiration.duration)
        assertEquals(date.state.value.value, form.capture().deletion.date)
    }
}
