package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.UriRowFactory
import com.artemchep.keyguard.feature.home.vault.add.detailChanges
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorChange.Kind
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RowChangesTest {
    private val a = RowDescriptor("field.initial.0", "text")
    private val b = RowDescriptor("field.initial.1", "text")
    private val c = RowDescriptor("field.items.new", "text")

    @Test
    fun equalValuesAndReorderKeepTheEditedRowAndMember() = runTest {
        val parent = AddStateTestScope(backgroundScope)
        fun restore() = DraftFieldScope(parent, backgroundScope, emptySet(), "").apply {
            registerRows(DraftRows("field", listOf(a, b), listOf("A", "B")))
            mutablePersistedFlow("field.keys") { listOf(a, b) }
            textFieldHandle("${a.key}.text", "same")
            textFieldHandle("${b.key}.text", "same")
        }
        val draft = restore()
        draft.textFieldHandle("${b.key}.text").onChange("private")
        val keys = draft.mutablePersistedFlow("field.keys") { listOf(a, b) }
        keys.value = listOf(b, a)
        val expected = listOf(
            EditorChange("field", Kind.Reordered),
            EditorChange("field", rowKey = b.key, member = "text", elementId = "B"),
        )
        assertEquals(expected, draft.describe(draft.edits()))
        val restored = restore()
        assertEquals(expected, restored.describe(restored.edits()))
        keys.value = listOf(a, b)
        restored.textFieldHandle("${b.key}.text").onChange("same")
        assertTrue(restored.describe(restored.edits()).isEmpty())
    }

    @Test
    fun appendAndRemoveAreDistinctFromReorderAndSuppressNestedEdits() {
        val rows = DraftRows("field", listOf(a, b), listOf("duplicate", "duplicate"))
        fun changes(vararg keys: RowDescriptor): List<EditorChange> {
            val edits = mapOf("field.keys" to keys.toList(), "${a.key}.text" to "old", "${c.key}.text" to "new")
            return rows.changes(DraftEdits(edits), edits.keys.toMutableSet())
        }
        val structural = listOf(
            EditorChange("field", Kind.Removed, rowKey = a.key),
            EditorChange("field", Kind.Added, rowKey = c.key),
        )
        assertEquals(structural, changes(b, c))
        assertEquals(structural, changes(c, b))
        val added = EditorChange("field", Kind.Added, rowKey = c.key)
        assertEquals(listOf(added), changes(a, c, b).filter { it.kind != Kind.Edited })
        assertEquals(
            listOf(added, EditorChange("field", Kind.Reordered)),
            changes(b, c, a).filter { it.kind != Kind.Edited },
        )
    }

    @Test
    fun incomingChangesUseTheSameIdsAsIndividualControls() {
        val before = createSecret("id").copy(card = DSecret.Card(expMonth = "01"))
        val now = before.copy(card = DSecret.Card(expMonth = "02"), passport = DSecret.Passport(surname = "Private"))
        assertEquals(
            listOf(EditorChange("card.exp.month"), EditorChange("passport.surname")),
            before.detailChanges(now),
        )
    }

    @Test
    fun storedRowsUseOnlyUnambiguousDurableIds() {
        val first = DSecret.Link("first")
        val second = DSecret.Link("second")
        val before = createSecret("id").copy(links = listOf(first, second))
        assertEquals(
            listOf(EditorChange("link", Kind.Reordered)),
            before.detailChanges(before.copy(links = listOf(second, first))),
        )
        assertEquals(
            listOf(EditorChange("link", Kind.Removed, elementId = "first")),
            before.detailChanges(before.copy(links = listOf(second))),
        )
        assertEquals(
            listOf(EditorChange("link")),
            before.detailChanges(before.copy(links = listOf(first, first))),
        )
    }

    @Test
    fun releasingUriAlsoForgetsItsMatchSetting() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val factory = UriRowFactory(
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            getAutofillDefaultMatchDetection = object : GetAutofillDefaultMatchDetection {
                override fun invoke() = flowOf(DSecret.Uri.MatchType.Domain)
            },
            cipherUnsecureUrlCheck = object : CipherUnsecureUrlCheck {
                override fun invoke(uri: String) = false
            },
        )
        val key = "uri.initial.0"
        scope.mutablePersistedFlow("$key.match_detection") { MatchDetection.Exact }
        with(factory) { scope.release(key) }
        val reopened = scope.mutablePersistedFlow("$key.match_detection") { MatchDetection.Default }
        assertEquals(MatchDetection.Default, reopened.value)
    }
}
