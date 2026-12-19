@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.feature.editor

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.home.vault.add.openVaultList
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.BiFlatTextField
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EditorFieldRefreshTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    @Test
    fun mountedFieldEditsTheRemoteValueAfterARefreshOfTheSameRow() = runTest {
        val field = DSecret.Field(
            name = "Name",
            value = "old",
            type = DSecret.Field.Type.Text,
            elementId = ElementId("A"),
        )
        val fixture = openVaultList(createSecret("id").copy(fields = listOf(field)))
        val rowId = fixture.items.single().id
        val model = mutableStateOf(fixture.text(0))
        fixture.sync(field.copy(value = "remote"))
        runCurrent()
        assertEquals(rowId, fixture.items.single().id)
        val refreshed = fixture.text(0)
        withScene({
            key(rowId) {
                BiFlatTextField(label = TextFieldModel(text = "Name", onChange = {}), value = model.value)
            }
        }) {
            fun value(text: String) = mergedNodes().single {
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == text
            }
            advanceTimeBy(100)
            value("old")
            model.value = refreshed
            advanceTimeBy(400)
            val insert = value("remote").config[SemanticsActions.InsertTextAtCursor].action
            assertTrue(assertNotNull(insert)(AnnotatedString("!")))
            advanceTimeBy(100)
        }
        runCurrent()
        assertEquals("remote!", fixture.fields.single().value)
    }
}
