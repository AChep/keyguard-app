package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.FORMAT_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.formatOf
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** Filter before fitting, so BundledIds, charges and outbox cleanup describe the same objects. */
fun HandOver.forFormats(
    formats: Collection<ULong>,
    bytes: ObjectBytes,
    nameFormat: (Id) -> ULong?,
    owners: MutableMap<PublicBytes, ULong>,
): HandOver {
    val supported = formats.toSet()
    fun listed(value: PublicBytes?): Boolean = value != null && formatOf(value.toByteArray()) in supported
    fun header(
        id: Id,
        addition: Id?,
    ) = listed(bytes.header(id)) &&
        (addition == null || listed(bytes.statement(addition)))
    fun owned(
        version: ULong?,
        value: () -> PublicBytes?,
    ): Boolean {
        if (version == null || version !in supported) return false
        return value()?.also { owners[it] = version } != null
    }
    val eligible = entries.filter { row ->
        header(row.entry, row.deviceAdd) && row.named.all { header(it.header, it.deviceAdd) }
    }
    // A statement in no listed format is left out whether spared or not.
    val readable = packed.filter { listed(bytes.statement(it)) }
    return HandOver(
        basis = basis,
        host = host,
        statements = readable.filter { it !in spared },
        entries = eligible,
        payloads = payloads.filter { id ->
            owned(bytes.header(id)?.let { formatOf(it.toByteArray()) }) { bytes.payload(id) }
        },
        asks = asks,
        writers = writers,
        removals = removals,
        lacking = lacking,
        names = names.filter { id -> owned(nameFormat(id)) { bytes.nameRecord(id) } },
        giveIcon = giveIcon && owned(FORMAT_VERSION, bytes::vaultIcon),
        boxes = boxes.filter { listed(bytes.recoveryBox(it)) },
        peerShowsMore = peerShowsMore,
        answered = answered,
        ahead = ahead,
        transitions = transitions,
        packed = readable,
        spared = readable.filterTo(HashSet()) { it in spared },
    )
}

/** Withheld objects cannot retire an ask or charge the peer for an answer. */
fun BundledIds.answers(asks: Set<Ask>): Set<Ask> {
    if (asks.isEmpty()) return emptySet()
    val headers = (entries + named).toHashSet()
    val bodies = payloads.toHashSet()
    val changes = statements.toHashSet()
    return asks.filterTo(LinkedHashSet()) { ask ->
        when (ask.kind) {
            AskKind.Header -> ask.entry in headers
            AskKind.Payload -> ask.entry in bodies
            AskKind.Statement -> ask.entry in changes
        }
    }
}
