package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class DetailRowShapesTest {
    @Test
    fun keepsOnlyRowsWhoseSourceAndNeighborsStillMatch() {
        val shapes = DetailRowShapes()
        val first = VaultViewItem.Action("a", title = "a")
        val last = VaultViewItem.Action("b", title = "b")
        val rows = shapes.apply(listOf(first, last))
        assertSame(rows, shapes.apply(listOf(first, last)))
        val replacement = last.copy(onClick = { })
        val next = shapes.apply(listOf(first, replacement))
        assertSame(rows[0], next[0])
        assertNotSame(rows[1], next[1])
        assertSame(replacement.onClick, (next[1] as VaultViewItem.Action).onClick)
        assertEquals(ShapeState.START, (next[0] as VaultViewItem.Action).shapeState)
        val split = shapes.apply(listOf(first, VaultViewItem.Section("section"), replacement))
        assertSame(first, split.first())
        assertSame(replacement, split.last())
    }

    @Test
    fun insertingAtTheEndChangesTheOldEndToAMiddleRow() {
        val shapes = DetailRowShapes()
        val original = listOf("a", "b").map { VaultViewItem.Action(it, title = it) }
        val rows = shapes.apply(original)
        val longer = shapes.apply(original + VaultViewItem.Action("c", title = "c"))
        assertSame(rows[0], longer[0])
        assertEquals(ShapeState.END, (rows[1] as VaultViewItem.Action).shapeState)
        assertEquals(ShapeState.CENTER, (longer[1] as VaultViewItem.Action).shapeState)
    }
}
