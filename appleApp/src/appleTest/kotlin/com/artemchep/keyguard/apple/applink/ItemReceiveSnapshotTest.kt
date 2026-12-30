package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.common.service.browser.ReceiveField
import com.artemchep.keyguard.common.service.browser.ReceiveFile
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.common.service.browser.ReceiveState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ItemReceiveSnapshotTest {
    @Test
    fun onlyRevealedValuesAndFileMetadataReachTheNativeRows() {
        val receipt = ReceiveState(
            ReceiveStage.RECEIVED,
            fields = listOf(ReceiveField("Same"), ReceiveField("Same", "shown")),
            files = listOf(ReceiveFile("empty", "0 B"), ReceiveFile("file", "4 KiB")),
        )
        val snapshot = ItemReceiveSnapshot(receipt, canSave = true)
        assertEquals("RECEIVED", snapshot.stage)
        assertTrue(snapshot.canSave)
        assertNull(snapshot.invitation)
        assertEquals(listOf(0, 1), snapshot.fields.map { it.index })
        assertEquals(listOf(null, "shown"), snapshot.fields.map { it.revealed })
        assertEquals(listOf(0, 1), snapshot.files.map { it.index })
        assertEquals(listOf("empty", "file"), snapshot.files.map { it.name })
        assertEquals("4 KiB", snapshot.files.last().size)
        val cleared = ItemReceiveSnapshot(ReceiveState(ReceiveStage.CLEARED), canSave = false)
        assertTrue(cleared.fields.isEmpty() && cleared.files.isEmpty())
        assertFalse(cleared.canSave)
    }

    @Test
    fun longNamesKeepTheirOriginalLabelAndASeparatePreview() {
        val prefix = "a".repeat(511)
        val name = prefix + "🙂name"
        val state = ReceiveState(ReceiveStage.RECEIVED, fields = listOf(ReceiveField(name)))
        val row = ItemReceiveSnapshot(state, canSave = true).fields.single()
        assertEquals("$prefix…", row.labelPreview)
        assertEquals(name, row.label)
        assertNull(row.revealed)
    }

    @Test
    fun progressRemainsIndeterminateUntilTheManifestArrives() {
        fun progress(value: Int?) =
            ItemReceiveSnapshot(ReceiveState(ReceiveStage.RECEIVING, progress = value), false).progress
        assertEquals(-1, progress(null))
        assertEquals(0, progress(0))
        assertEquals(100, progress(100))
    }
}
