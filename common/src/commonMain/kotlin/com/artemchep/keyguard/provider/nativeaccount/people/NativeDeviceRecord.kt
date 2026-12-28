package com.artemchep.keyguard.provider.nativeaccount.people

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.time.Instant

/** Times are local receipts. Neither the registration nor its removal has a trusted wall clock. */
internal data class NativeDeviceRecord(
    val local: NativeThisDevice,
    val people: List<NativePerson>,
    val person: NativePerson,
    val device: NativePersonDevice,
    val firstSeen: Instant?,
    val removal: Receipt?,
) {
    data class Receipt(
        val by: Id,
        val at: Instant,
    )
}

internal fun NativeAccountStore.deviceRecord(
    database: Database,
    people: List<NativePerson>,
    local: NativeThisDevice,
    id: Id,
): NativeDeviceRecord? {
    val state = giverState().state
    val person = people.firstOrNull { it.id == state.devices[id]?.person } ?: return null
    val device = person.devices.first { it.id == id }

    fun received(statement: Id) = database.nativeStatementQueries
        .getByStatementId(accountId, statement.toByteArray()).executeAsOneOrNull()
        ?.receivedAt?.let(Instant::fromEpochMilliseconds)

    // Only attribute the effective removal. A host cut supersedes an earlier loss report.
    val removal = when (device.removal) {
        NativeDeviceRemoval.Cut, NativeDeviceRemoval.PendingCut -> state.countingOf<DeviceCut>()
            .filter { it.device == id && (it.pages != null) == (device.removal == NativeDeviceRemoval.PendingCut) }

        NativeDeviceRemoval.Lost, NativeDeviceRemoval.Removed -> state.countingOf<DeviceRemove>()
            .filter { it.device == id && it.by == person.id && it.lost == (device.removal == NativeDeviceRemoval.Lost) }

        null -> if (person.active) emptyList() else state.countingOf<PersonRemove>().filter { it.person == person.id }
    }
    val receipt = removal.mapNotNull { statement ->
        received(statement.id)?.let { NativeDeviceRecord.Receipt(statement.by, it) }
    }.minByOrNull { it.at }
    return NativeDeviceRecord(local, people, person, device, received(id), receipt)
}
