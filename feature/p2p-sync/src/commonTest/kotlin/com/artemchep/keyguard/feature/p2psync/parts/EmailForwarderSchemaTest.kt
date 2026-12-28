package com.artemchep.keyguard.feature.p2psync.parts

import com.artemchep.keyguard.feature.p2psync.merge.EntryMerger
import com.artemchep.keyguard.feature.p2psync.model.EntryKind
import com.artemchep.keyguard.feature.p2psync.testing.EntryEdits
import com.artemchep.keyguard.feature.p2psync.testing.ForwarderBodies.forwarder
import kotlin.test.Test
import kotlin.test.assertEquals

class EmailForwarderSchemaTest {
    private val edits = EntryEdits(EntryKind.EMAIL_FORWARDER)
    private val merger = EntryMerger

    @Test
    fun `concurrent config edits never mix their keys`() {
        val a = edits.clock("a")
        val b = edits.clock("b")
        val base = edits.create(forwarder("Work", "anonaddy", "apiKey" to "a", "domain" to "a.com"), a)
        val first = edits.edit(base, forwarder("Work", "anonaddy", "apiKey" to "b", "domain" to "a.com"), a)
        val second = edits.edit(base, forwarder("Work", "simplelogin", "apiKey" to "c"), b)

        val merged = merger.merge(first, second)
        assertEquals(merged, merger.merge(second, first))
        // The newer config wins whole: its service and all of its keys.
        assertEquals(forwarder("Work", "simplelogin", "apiKey" to "c"), merged.body)
    }
}
