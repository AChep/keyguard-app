package com.artemchep.keyguard.feature.p2psync.parts

import com.artemchep.keyguard.feature.p2psync.clock.HlcClock
import com.artemchep.keyguard.feature.p2psync.merge.EntryBudget
import com.artemchep.keyguard.feature.p2psync.merge.EntrySigner
import com.artemchep.keyguard.feature.p2psync.merge.LocalEditPublisher
import com.artemchep.keyguard.feature.p2psync.model.EntryKind
import com.artemchep.keyguard.feature.p2psync.model.EntryVersion
import com.artemchep.keyguard.feature.p2psync.model.SyncEntry
import com.artemchep.keyguard.feature.p2psync.testing.TestCrypto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchtowerReadSchemaTest {
    private val publisher = LocalEditPublisher()
    private val id = "d2c770d8-14ed-8f1d-af4e-8632cf3c47ac"
    private var time = 1_000_000L

    private val crypto = TestCrypto()

    private fun clock(node: String) = HlcClock(node = node, physicalNow = { time++ }, persist = {})

    private val budget get() = EntryBudget.of(emptyList())

    private fun signer(clock: HlcClock) = EntrySigner(crypto, "group", clock.node.encodeToByteArray())

    private fun read(tokens: String): JsonObject = buildJsonObject {
        put("d", "a")
        put("t", tokens)
    }

    private fun publish(
        current: SyncEntry?,
        local: JsonObject,
        clock: HlcClock,
    ): SyncEntry = publisher.publish(
        id,
        EntryKind.WATCHTOWER_READ,
        current = current,
        applied = current?.body,
        local,
        clock,
        signer(clock),
        budget,
    )

    @Test
    fun `the read alerts of a device change whole`() {
        val a = clock("a")
        val entry = publish(current = null, read("AAAAAAAAAP8"), a)
        assertEquals(setOf(EntryVersion.REMAINDER), entry.versions.single().parts.keys)

        val next = publish(entry, read("AAAAAAAAAP8BI0VniavN7w"), a)
        assertEquals(read("AAAAAAAAAP8BI0VniavN7w"), next.body)
        assertEquals(1, next.normalized().versions.size)
    }
}
