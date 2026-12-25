package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The objects and devices of one replayed trace, and the snapshots the trace gives for them.
 *
 * A device is compared after every event where its snapshot in the trace, or what it holds or
 * answers here, changed: elsewhere neither side can differ from the last comparison. So every
 * device the trace has shown is compared after every event, as `replay.py --strict` does.
 */
class TraceWorld(
    private val account: Account,
    private val fail: (String) -> Nothing,
) {
    val statements = mutableMapOf<Id, Statement>()
    val future = mutableMapOf<Id, StatementBase>()
    val entries = mutableMapOf<Id, EntryHeader>()

    /** Every object of the trace as one holder, for the giver side, which reads the world. */
    val asHolder = holdings(account.host).copy(statements = statements, headers = entries)

    private val devices = mutableMapOf<Int, ReplayedDevice>()
    private val expected = mutableMapOf<Int, Snapshot>()
    private val shown = mutableSetOf<Int>()
    private val changed = mutableSetOf<Int>()

    var snapshotsCompared = 0
        private set

    /** Judges, beside each snapshot compared, what the module keeps no record of (the mailbox's state). */
    var onCompare: (handle: Int, device: ReplayedDevice, expected: Snapshot) -> Unit = { _, _, _ -> }

    /** By device, the snapshot the trace gives for it now. */
    val snapshots: Map<Int, Snapshot> get() = expected

    fun device(handle: Int): ReplayedDevice = devices[handle] ?: fail("no device $handle")

    /** What each device holds now, by its handle. */
    fun holdings(): Map<Int, Holdings> = devices.mapValues { it.value.holdings }

    fun addObject(event: JsonObject) {
        val id = traceId(event.string("id"))
        if (id in statements || id in entries || id in future) fail("an id made twice")
        putObject(id, event)
    }

    /** A script changed an object after it entered: a device that holds it holds the new one. */
    fun amendObject(event: JsonObject) {
        val id = traceId(event.string("id"))
        putObject(id, event)
        for ((handle, device) in devices) {
            val held = device.holdings
            device.holdings = held.copy(
                statements = held.statements.replacing(id, statements),
                keptBeside = held.keptBeside.replacing(id, statements),
                headers = held.headers.replacing(id, entries),
            )
            changed += handle
        }
    }

    /** A new device of [person], holding nothing yet. */
    fun addDevice(
        handle: Int,
        person: Id,
    ) {
        val holdings = holdings(person)
        devices[handle] = ReplayedDevice(holdings, DeviceAnswers.of(holdings))
        expected[handle] = emptyMap()
        changed += handle
    }

    /**
     * Sets what device [handle] holds as [delta], a snapshot delta of the trace, says; its chain
     * ends (`tip`) too, but where [withChainEnds] is false: the replay works them out.
     */
    fun applyHoldings(
        handle: Int,
        delta: JsonObject?,
        withChainEnds: Boolean = true,
    ): ReplayedDevice {
        val device = device(handle)
        val change = HoldingsDelta(delta ?: JsonObject(emptyMap()), statements, entries)
        device.holdings = change.applyTo(device.holdings)
        if (withChainEnds) device.chainEnds = change.applyToChainEnds(device.chainEnds)
        device.modified = change.modified ?: device.modified
        changed += handle
        return device
    }

    fun changed(handle: Int) {
        changed += handle
    }

    /** Takes in the snapshot deltas of an event's `after`. */
    fun expect(after: JsonObject?) {
        for ((handle, delta) in after.orEmpty()) {
            val h = handle.toInt()
            expected[h] = applyDelta(expected.getValue(h), delta.jsonObject)
            shown += h
            changed += h
        }
    }

    /** Compares every device the trace has shown and that changed; with [all], every device. */
    fun compare(all: Boolean = false) {
        val handles = if (all) devices.keys else changed.filter { it in shown }
        for (handle in handles) {
            val difference = difference(encodeSnapshot(device(handle)), expected.getValue(handle))
            if (difference != null) fail("device $handle differs in $difference")
            onCompare(handle, device(handle), expected.getValue(handle))
            snapshotsCompared += 1
        }
        changed.retainAll { it !in shown }
    }

    private fun putObject(
        id: Id,
        event: JsonObject,
    ) {
        val o = event.getValue("o").jsonObject
        when (event.string("t")) {
            "s" -> {
                val base = statementBase(id, o)
                if (o.string("kind") == "futureKind") {
                    future[id] = base
                } else {
                    statements[id] = decodeStatement(base, o)
                }
            }

            else -> entries[id] = decodeEntry(id, o)
        }
    }

    private fun holdings(person: Id) = Holdings(
        account = account,
        person = person,
        device = null,
        statements = emptyMap(),
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )
}

private fun <T> Map<Id, T>.replacing(
    id: Id,
    world: Map<Id, T>,
): Map<Id, T> = if (id in this) this + (id to world.getValue(id)) else this

private fun JsonObject?.orEmpty(): JsonObject = this ?: JsonObject(emptyMap())
