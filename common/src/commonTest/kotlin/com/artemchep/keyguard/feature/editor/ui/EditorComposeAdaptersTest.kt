package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.ui.text.input.KeyboardType
import com.artemchep.keyguard.feature.editor.RowActions
import com.artemchep.keyguard.feature.editor.RowType
import com.artemchep.keyguard.feature.editor.buildAddRowActions
import com.artemchep.keyguard.feature.editor.buildEditorActions
import com.artemchep.keyguard.feature.editor.section
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EditorComposeAdaptersTest {
    @Test
    fun rowActionIdentityUsesTheTypeEvenWhenTranslatedTitlesMatch() = runTest {
        val additions = mutableListOf<String>()
        val owner = object : RowActions<String> {
            override fun add(
                type: String,
                arg: String?,
            ) {
                additions += type
            }
        }
        val types = flowOf(listOf(RowType("first", "Label"), RowType("second", "Label")))
        val rows = owner.buildAddRowActions(types, "login.add") { it }.first().single()
        val actions = rows.asContextItems().filterIsInstance<FlatItemAction>()
        assertEquals(listOf("login.add.first", "login.add.second"), actions.map { it.id })
        assertNotNull(actions.last().onClick).invoke()
        assertEquals(listOf("second"), additions)
        assertTrue(owner.buildAddRowActions(flowOf(emptyList()), "login.add") { it }.first().isEmpty())
    }

    @Test
    fun menuSectionsPreserveSelectedAndDestructiveActions() {
        val items = buildEditorActions {
            section { add(EditorAction("choice", "Label", selected = true, onClick = {})) }
            section {}
            section { add(EditorAction("remove", "Label", danger = true, onClick = {})) }
        }.asContextItems()
        assertEquals(3, items.size)
        assertTrue(assertIs<FlatItemAction>(items.first()).selected)
        assertIs<ContextItem.Section>(items[1])
        assertTrue(assertIs<FlatItemAction>(items.last()).danger)
    }

    @Test
    fun purposesSelectTheInputKeyboard() {
        assertEquals(KeyboardType.Number, EditorTextPurpose.CardNumber.keyboardOptions().keyboardType)
        assertEquals(KeyboardType.Number, EditorTextPurpose.Digits.keyboardOptions().keyboardType)
        assertEquals(KeyboardType.Email, EditorTextPurpose.Email.keyboardOptions().keyboardType)
        assertEquals(KeyboardType.Phone, EditorTextPurpose.Phone.keyboardOptions().keyboardType)
    }
}
