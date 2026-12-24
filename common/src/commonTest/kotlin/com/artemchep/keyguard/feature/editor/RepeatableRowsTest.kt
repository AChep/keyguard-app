package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditorChange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RepeatableRowsTest {
    private class Row(
        val job: Job,
        val value: MutableStateFlow<String>,
    )

    private class Factory : RowFactory<Row, String> {
        override val type = "row"
        val released = mutableListOf<String>()

        override suspend fun RememberStateFlowScope.bind(
            key: String,
            initial: String?,
        ): BoundRow<Row, String> {
            val sink = mutablePersistedFlow(key) { initial.orEmpty() }
            return BoundRow(Row(screenScope.coroutineContext.job, sink)) { sink.value }
        }

        override fun RememberStateFlowScope.release(key: String) {
            released += key
            clearPersistedFlow(key)
        }
    }

    @Test
    fun appendedAutofillAddressIsAnAdditionUntilRemoved() = runTest {
        val draft = DraftFieldScope(AddStateTestScope(backgroundScope), backgroundScope, emptySet(), "")
        val factory = Factory()
        draft.repeatableRows(
            scope = "uri",
            actionPrefix = "test",
            initial = listOf("stored", "suggested"),
            initialType = { factory.type },
            baselineSize = 1,
            factories = listOf(factory),
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            decorate = { row, _ -> row },
            afterList = {},
        )
        runCurrent()
        val keys = draft.mutablePersistedFlow("uri.keys") { emptyList<RowDescriptor>() }
        val proposed = keys.value.last()
        assertEquals(
            listOf(EditorChange("uri", EditorChange.Kind.Added, rowKey = proposed.key)),
            draft.describe(draft.edits()),
        )
        keys.value = keys.value.dropLast(1)
        runCurrent()
        assertTrue(draft.edits().isEmpty())
    }

    @Test
    fun remoteOrderIsValidatedAcrossListsBeforeSynchronousCapture() = runTest {
        val draft = DraftFieldScope(AddStateTestScope(backgroundScope), backgroundScope, emptySet(), "")
        val factory = Factory()
        suspend fun list(id: String) = draft.repeatableRows(
            scope = id,
            actionPrefix = "test",
            initial = listOf("a", "b"),
            initialType = { factory.type },
            elementId = { it },
            keyByElementId = true,
            factories = listOf(factory),
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            decorate = { row, _ -> row },
            afterList = {},
        )
        val fields = list("field")
        val addresses = list("uri")
        runCurrent()
        val moved = listOf("b", "a")
        for (invalid in listOf(listOf("a"), listOf("a", "c"), listOf("a", "a"))) {
            assertFalse(draft.reorder(mapOf("field" to moved, "uri" to invalid)))
            assertEquals(listOf("a", "b"), fields.capture())
            assertTrue(draft.edits().isEmpty())
        }
        assertTrue(draft.reorder(mapOf("field" to moved, "uri" to moved)))
        // Save can run before the renderer receives either new order.
        assertEquals(moved, fields.capture())
        assertEquals(moved, addresses.capture())
        assertTrue(draft.edits().isEmpty())
        runCurrent()
        assertTrue(factory.released.isEmpty())
    }

    @Test
    fun reorderKeepsJobsAndDraftsAndRemovingTheLastRowReleasesThem() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val factory = Factory()
        lateinit var actions: RowActions<String>
        val list = scope.repeatableRows(
            scope = "test",
            actionPrefix = "test",
            initial = listOf("a", "b"),
            initialType = { factory.type },
            factories = listOf(factory),
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            decorate = { row, _ -> row },
            afterList = {},
            extra = {
                actions = this
                flowOf(emptyList())
            },
        )
        var rows = emptyList<Row>()
        backgroundScope.launch { list.items.collect { rows = it } }
        runCurrent()
        val first = rows.first()
        first.value.value = "edited"
        val keys = scope.mutablePersistedFlow("test.keys") { emptyList<RowDescriptor>() }
        val firstKey = keys.value.first()
        keys.value = keys.value.reversed()
        assertEquals(listOf("b", "edited"), list.capture())
        runCurrent()
        assertSame(first, rows.last())
        assertEquals("edited", rows.last().value.value)
        assertFalse(first.job.isCancelled)
        keys.value = emptyList()
        assertEquals(emptyList(), list.capture())
        runCurrent()
        assertTrue(rows.isEmpty())
        assertTrue(first.job.isCancelled)
        assertEquals(2, factory.released.size)
        assertEquals("new", scope.mutablePersistedFlow(firstKey.key) { "new" }.value)
        actions.add(factory.type, "new row")
        assertNull(list.capture())
        runCurrent()
        assertTrue(list.ready.first())
        assertEquals(listOf("new row"), list.capture())
        assertEquals("new row", rows.single().value.value)
    }
}
