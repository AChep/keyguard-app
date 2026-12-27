package com.artemchep.keyguard.ui.selection

import com.artemchep.keyguard.feature.attachments.SelectableItemState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SelectionUtilTest {
    private data class Item(
        val id: String?,
    )

    private class FakeSelectionHandle(
        ids: Set<String>,
    ) : SelectionHandle {
        val sink = MutableStateFlow(ids)

        /** Calls to [setSelection], and updates that changed the selection. */
        var setSelectionCount = 0

        override val idsFlow: StateFlow<Set<String>> get() = sink

        override fun clearSelection() {
            sink.value = emptySet()
        }

        override fun toggleSelection(itemId: String) {
            sink.value = if (itemId in sink.value) sink.value - itemId else sink.value + itemId
        }

        override fun setSelection(ids: Set<String>) {
            setSelectionCount += 1
            sink.value = ids
        }

        override fun updateSelection(transform: (Set<String>) -> Set<String>) {
            val ids = transform(sink.value)
            if (ids != sink.value) {
                setSelectionCount += 1
                sink.value = ids
            }
        }
    }

    @Test
    fun `missing returns the ids that do not exist`() {
        val result = missingSelection(
            selectedIds = linkedSetOf("c", "b", "a"),
            existingIds = setOf("a", "c"),
        )
        assertEquals(setOf("b"), result)
    }

    @Test
    fun `missing is empty if every item exists`() {
        val result = missingSelection(
            selectedIds = setOf("a", "b"),
            existingIds = setOf("a", "b", "c"),
        )
        assertEquals(emptySet(), result)
    }

    @Test
    fun `missing returns everything if no items exist`() {
        val result = missingSelection(
            selectedIds = setOf("a", "b"),
            existingIds = emptySet(),
        )
        assertEquals(setOf("a", "b"), result)
    }

    @Test
    fun `remove missing selection reacts to deleted items`() = runTest {
        val itemsFlow = MutableStateFlow(listOf(Item("a"), Item("b"), Item(null)))
        val handle = FakeSelectionHandle(setOf("a", "b"))
        val job = handle.removeMissingSelection(
            scope = backgroundScope,
            itemsFlow = itemsFlow,
        ) { it.id }
        runCurrent()
        assertEquals(setOf("a", "b"), handle.sink.value)
        assertEquals(0, handle.setSelectionCount)

        itemsFlow.value = listOf(Item("b"), Item(null))
        runCurrent()
        assertEquals(setOf("b"), handle.sink.value)
        assertEquals(1, handle.setSelectionCount)

        // Selecting an item that does not exist removes it.
        handle.toggleSelection("x")
        runCurrent()
        assertEquals(setOf("b"), handle.sink.value)
        assertEquals(2, handle.setSelectionCount)

        itemsFlow.value = emptyList()
        runCurrent()
        assertEquals(emptySet(), handle.sink.value)
        job.cancel()
    }

    @Test
    fun `deselect removes the item and a repeated call does not select it again`() {
        val handle = FakeSelectionHandle(setOf("a", "b"))
        handle.deselect("a")
        assertEquals(setOf("b"), handle.sink.value)
        assertEquals(1, handle.setSelectionCount)

        handle.deselect("a")
        assertEquals(setOf("b"), handle.sink.value)
        assertEquals(1, handle.setSelectionCount)
    }

    @Test
    fun `removing missing ids keeps the user's later changes`() = runTest {
        val handle = FakeSelectionHandle(setOf("a", "b"))
        var changed = false
        handle.removeMissingSelection(
            scope = backgroundScope,
            itemsFlow = flowOf(listOf(Item("b"), Item("c"))),
        ) { item ->
            // Cleanup is about to find "a" missing while "a" and "b" are selected.
            // Meanwhile the user de-selects "b" and selects "c".
            if (!changed) {
                changed = true
                handle.deselect("b")
                handle.toggleSelection("c")
            }
            item.id
        }
        runCurrent()
        assertTrue(changed)
        assertEquals(setOf("c"), handle.sink.value)
    }

    @Test
    fun `a row starts and extends the selection with the right gesture`() {
        val handle = FakeSelectionHandle(emptySet())
        val state = handle.selectableState("a")
        assertFalse(state.value.selecting)
        assertFalse(state.value.selected)
        assertNull(state.value.onClick)

        assertNotNull(state.value.onLongClick).invoke()
        assertEquals(setOf("a"), handle.sink.value)
        assertTrue(state.value.selecting)
        assertTrue(state.value.selected)
        assertNull(state.value.onLongClick)

        val other = handle.selectableState("b")
        assertTrue(other.value.selecting)
        assertFalse(other.value.selected)
        assertNotNull(other.value.onClick).invoke()
        assertEquals(setOf("a", "b"), handle.sink.value)

        assertNotNull(state.value.onClick).invoke()
        assertEquals(setOf("b"), handle.sink.value)
        assertFalse(state.value.selected)
    }

    @Test
    fun `a row returns equal states until the selection changes`() {
        val handle = FakeSelectionHandle(emptySet())
        val state = handle.selectableState("a")
        assertEquals(state.value, state.value)
        assertEquals(listOf(state.value), state.replayCache)
        val idle = state.value

        handle.toggleSelection("a")
        assertEquals(state.value, state.value)
        assertNotEquals(idle, state.value)
    }

    @Test
    fun `a row without an id is never selected`() {
        val handle = FakeSelectionHandle(setOf(""))
        assertFalse(handle.selectableState(null).value.selected)
    }

    @Test
    fun `a row follows the selection only while it is collected`() = runTest {
        val handle = FakeSelectionHandle(emptySet())
        val state = handle.selectableState("a")
        assertEquals(0, handle.sink.subscriptionCount.value)

        val states = mutableListOf<SelectableItemState>()
        val job = state
            .onEach { states += it }
            .launchIn(backgroundScope)
        runCurrent()
        assertEquals(1, handle.sink.subscriptionCount.value)

        // The second and the third id do not change the row.
        for (id in listOf("b", "c", "d", "a")) {
            handle.toggleSelection(id)
            runCurrent()
        }
        assertEquals(listOf(false, true, true), states.map { it.selecting })
        assertEquals(listOf(false, false, true), states.map { it.selected })

        job.cancelAndJoin()
        assertEquals(0, handle.sink.subscriptionCount.value)
    }

    @Test
    fun `the selection creates its content only for selected items`() = runTest {
        val handle = FakeSelectionHandle(emptySet())
        val items = listOf(Item("a"), Item(null), Item("b"))
        val created = mutableListOf<List<Item>>()
        val selections = handle.selectionFlow(
            scope = backgroundScope,
            itemsFlow = flowOf(items),
            getId = { it.id },
        ) { selectedItems ->
            created += selectedItems
            SelectionContent(actions = persistentListOf(), items = { persistentListOf() })
        }
        assertNull(selections.first())
        assertEquals(emptyList(), created)

        handle.toggleSelection("b")
        val selection = assertNotNull(selections.first())
        assertEquals(1, selection.count)
        assertEquals(listOf(listOf(Item("b"))), created)

        // An item without an id cannot be selected.
        assertNotNull(selection.onSelectAll).invoke()
        assertEquals(setOf("a", "b"), handle.sink.value)
        assertNotNull(selection.onDeselect).invoke("a")
        assertEquals(setOf("b"), handle.sink.value)
        assertNotNull(selection.onClear).invoke()
        assertNull(selections.first())
    }
}
