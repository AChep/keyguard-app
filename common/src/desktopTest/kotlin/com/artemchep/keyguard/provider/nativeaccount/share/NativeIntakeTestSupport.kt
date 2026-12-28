package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import kotlin.random.Random

// What the tests of the intake weigh and send.

private val Id.hex: String get() = toString().uppercase()

/** TEST ONLY: [bytes] in hex, as SQLite's `hex` writes them. */
internal fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it) }

/** TEST ONLY: what the entries of [this] bundle weigh: its headers and payloads, not the statements beside them. */
internal fun Bundle.entriesWeigh(): Long = entries.sumOf { row ->
    row.header.size.toLong() + (row.payload?.size ?: 0) + row.named.sumOf { it.header.size.toLong() }
} + payloads.sumOf { it.size.toLong() }

/** TEST ONLY: what the `deviceAdd` statements beside the rows of [this] bundle weigh. */
internal fun Bundle.besideWeigh(): Long = entries.sumOf { row ->
    (row.deviceAdd?.size ?: 0).toLong() + row.named.sumOf { (it.deviceAdd?.size ?: 0).toLong() }
}

/** TEST ONLY: rows whose headers and payloads do not read, as [like] would carry them: refused, the sender's. */
internal fun garbage(like: Bundle): Bundle = like.copy(
    removals = emptyMap(),
    statements = emptyList(),
    names = emptyList(),
    boxes = emptyList(),
    payloads = emptyList(),
    entries = List(GARBAGE_ROWS) { index ->
        BundleEntry(
            header = PublicBytes(Random(index).nextBytes(GARBAGE_BYTES)),
            payload = PublicBytes(Random(-index).nextBytes(GARBAGE_BYTES)),
        )
    },
)

private const val GARBAGE_ROWS = 4
private const val GARBAGE_BYTES = 700

/** TEST ONLY: the statements of [signer] [this] device holds, by id in hex, each with its length in bytes. */
internal fun SyncDevice.statementSizes(signer: Id): Map<String, Long> {
    val signed = locked { store().statements() }
        .let { it.statements.values + it.keptBeside.values }
        .filter { it.by == signer }
        .mapTo(HashSet()) { it.id.hex }
    return rows("SELECT hex(statementId), length(bytes) FROM nativeStatement WHERE accountId = ?", 2)
        .map { it.split("|") }
        .filter { it[0] in signed && it[1] != "NULL" }
        .associate { it[0] to it[1].toLong() }
}
