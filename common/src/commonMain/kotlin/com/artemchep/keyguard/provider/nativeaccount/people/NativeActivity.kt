package com.artemchep.keyguard.provider.nativeaccount.people

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.provider.nativeaccount.people.ActivityChange.Device
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.time.Instant

internal data class NativeActivity(
    val people: List<NativePerson>,
    val events: List<Event>,
) {
    data class Event(
        val id: Id,
        val receivedAt: Instant,
        val actor: Id,
        val change: ActivityChange,
    )
}

/** No keys, signed bytes or item values leave the store for the log. */
internal sealed interface ActivityChange {
    data object Created : ActivityChange
    data class Invited(val person: Id) : ActivityChange
    data class Removed(val person: Id) : ActivityChange
    data class Renamed(val person: Id) : ActivityChange
    data class Device(
        val device: Id,
        val action: Action,
    ) : ActivityChange {
        enum class Action { Added, Removed, Lost, Cut }
    }
    data class Access(
        val person: Id,
        val collection: Id,
        val level: GrantLevel,
        val revoked: Boolean,
    ) : ActivityChange
    data class CollectionCreated(val collection: Id) : ActivityChange
    data class CollectionDeleted(val collection: Id) : ActivityChange
    data class Purged(
        val count: Int,
        val collection: Id?,
    ) : ActivityChange
    data class Icon(val removed: Boolean) : ActivityChange
    data class Minimum(val version: ULong) : ActivityChange
    data object KeysUpdated : ActivityChange
}

internal fun NativeAccountStore.activity(database: Database): List<NativeActivity.Event> {
    val state = giverState().state
    return database.nativeStatementQueries.activityReceipts(accountId).executeAsList().mapNotNull { row ->
        // A stored row alone can be void or merely evidence for another statement.
        val statement = state.counting[Id.of(row.statementId)] ?: return@mapNotNull null
        val change = activityChange(statement) ?: return@mapNotNull null
        NativeActivity.Event(statement.id, Instant.fromEpochMilliseconds(row.receivedAt), statement.by, change)
    }
}

/** Guests see vault settings and their own membership, access and devices. */
@Suppress("CyclomaticComplexMethod") // Exhaustive over protocol statements.
private fun NativeAccountStore.activityChange(statement: Statement): ActivityChange? {
    val state = giverState().state
    val owner = person == account.host
    val shared = account.type == AccountType.Shareable
    fun visible(id: Id) = owner || id == person

    fun access(
        grant: Grant,
        revoked: Boolean,
    ) = ActivityChange.Access(
        person = grant.person,
        collection = grant.collection,
        level = grant.level,
        revoked = revoked,
    ).takeIf { visible(grant.person) }
    return when (statement) {
        is Genesis -> ActivityChange.Created

        is PersonAdd -> ActivityChange.Invited(statement.id).takeIf { visible(statement.id) }

        is PersonRemove -> ActivityChange.Removed(statement.person).takeIf { visible(statement.person) }

        is Rename -> renamedPerson(statement)?.takeIf(::visible)?.let { ActivityChange.Renamed(it) }

        is DeviceAdd -> Device(statement.id, Device.Action.Added)
            .takeIf { visible(statement.by) }

        is DeviceRemove -> {
            val action = if (statement.lost) Device.Action.Lost else Device.Action.Removed
            Device(statement.device, action)
                .takeIf { visible(statement.by) && state.devices[statement.device]?.person == statement.by }
        }

        is DeviceCut -> Device(statement.device, Device.Action.Cut)
            .takeIf { owner || state.devices[statement.device]?.person == person }

        is Grant -> access(statement, revoked = false)

        is Revoke -> (state.counting[statement.grant] as? Grant)?.let { access(it, revoked = true) }

        is Create -> ActivityChange.CollectionCreated(statement.id).takeIf { owner && shared }

        is CollectionDelete -> ActivityChange.CollectionDeleted(statement.collection).takeIf { owner && shared }

        is Purge -> ActivityChange.Purged(statement.items.size, statement.collection.takeIf { shared }).takeIf { owner }

        is Rekey -> ActivityChange.KeysUpdated.takeIf { owner }

        is Settings -> statement.icon?.let { ActivityChange.Icon(it.record == null) }
            ?: ActivityChange.Minimum(statement.version)

        is CutPage -> null
    }
}
