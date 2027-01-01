package com.artemchep.keyguard.feature.auth.nativeaccount.activity

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddToQueue
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.PhonelinkErase
import androidx.compose.material.icons.outlined.PhonelinkOff
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.people.ActivityChange
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeActivity
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_activity_added_device
import com.artemchep.keyguard.res.native_activity_collection_created
import com.artemchep.keyguard.res.native_activity_collection_deleted
import com.artemchep.keyguard.res.native_activity_created
import com.artemchep.keyguard.res.native_activity_cut_device
import com.artemchep.keyguard.res.native_activity_grant_edit
import com.artemchep.keyguard.res.native_activity_grant_view
import com.artemchep.keyguard.res.native_activity_icon_changed
import com.artemchep.keyguard.res.native_activity_icon_removed
import com.artemchep.keyguard.res.native_activity_invited
import com.artemchep.keyguard.res.native_activity_keys
import com.artemchep.keyguard.res.native_activity_lost_device
import com.artemchep.keyguard.res.native_activity_minimum
import com.artemchep.keyguard.res.native_activity_purged
import com.artemchep.keyguard.res.native_activity_purged_from
import com.artemchep.keyguard.res.native_activity_removed
import com.artemchep.keyguard.res.native_activity_removed_device
import com.artemchep.keyguard.res.native_activity_renamed
import com.artemchep.keyguard.res.native_activity_revoke_edit
import com.artemchep.keyguard.res.native_activity_revoke_view
import com.artemchep.keyguard.res.native_people_you
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.currentKoinScope

private const val PAGE_SIZE = 100

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun produceNativeActivityState(accountId: String): NativeActivityState = with(currentKoinScope()) {
    val people = get<NativeAccountPeople>()
    val collections = get<GetCollections>()
    val dates = get<DateFormatter>()
    produceScreenState<NativeActivityState>(
        initial = NativeActivityState.Loading,
        key = "native_activity:$accountId",
        args = arrayOf(accountId, people, collections, dates),
    ) {
        val retry = MutableStateFlow(0)
        val limit = MutableStateFlow(PAGE_SIZE)
        retry.flatMapLatest {
            val names = collections().map { rows ->
                rows.filter { it.accountId == accountId && !it.hidden }.associate { it.id to it.name }
            }.distinctUntilChanged()
            combine(people.activity(accountId), names, limit) { activity, labels, count ->
                nativeActivityState(activity, labels, dates, count) { limit.update { it + PAGE_SIZE } }
            }.onStart { emit(NativeActivityState.Loading) }
                .catch { emit(NativeActivityState.Failed { retry.update { it + 1 } }) }
        }.flowOn(Dispatchers.Default)
    }
}

internal suspend fun RememberStateFlowScope.nativeActivityState(
    activity: NativeActivity,
    collections: Map<String, String>,
    dates: DateFormatter,
    limit: Int,
    more: () -> Unit,
): NativeActivityState {
    val people = nativeShownNames(activity.people, includeRemoved = true)
    val own = activity.people.firstOrNull { it.isOwn }?.id
    val devices = activity.people.flatMap { it.devices }.associateBy { it.id }
    val zone = TimeZone.currentSystemDefault()
    val you = translate(Res.string.native_people_you)
    val authors = activity.people.associateBy { it.id }
    val avatars = authors.mapValues { (id, person) ->
        nativePersonAvatar(person, person.name ?: people[id] ?: shortId(id))
    }
    val days = activity.events.take(limit).groupBy { it.receivedAt.toLocalDateTime(zone).date }
        .map { (day, events) ->
            val rows = events.map { event ->
                val actor = if (event.actor == own) you else people[event.actor] ?: shortId(event.actor)
                val time = dates.formatTimeShort(event.receivedAt.toLocalDateTime(zone).time)
                val change = event.change
                val person = authors[event.actor]
                NativeActivityState.Row(
                    id = event.id.toString(),
                    actor = actor,
                    time = time,
                    description = activityTitle(change, people, collections) { id ->
                        nativeDeviceName(devices[id]?.label, id)
                    },
                    icon = change.icon,
                    avatar = avatars[event.actor],
                    active = person?.active != false,
                    deviceId = (change as? ActivityChange.Device)?.device
                        ?.takeIf { devices[it]?.label != null }
                        ?.let(::shortId),
                )
            }
            NativeActivityState.Day(dates.formatDateMedium(day), rows)
        }
    return NativeActivityState.Content(days, more.takeIf { activity.events.size > limit })
}

@Suppress("CyclomaticComplexMethod") // Each event has its own localized sentence.
private suspend fun RememberStateFlowScope.activityTitle(
    change: ActivityChange,
    people: Map<Id, String>,
    collections: Map<String, String>,
    device: suspend (Id) -> String,
): String {
    fun person(id: Id) = people[id] ?: shortId(id)
    fun collection(id: Id) = collections[id.toString()] ?: shortId(id)
    return when (change) {
        ActivityChange.Created -> translate(Res.string.native_activity_created)

        is ActivityChange.Invited -> translate(Res.string.native_activity_invited, person(change.person))

        is ActivityChange.Removed -> translate(Res.string.native_activity_removed, person(change.person))

        is ActivityChange.Renamed -> translate(Res.string.native_activity_renamed, person(change.person))

        is ActivityChange.Device -> translate(change.action.title, device(change.device))

        is ActivityChange.Access -> translate(change.title, person(change.person), collection(change.collection))

        is ActivityChange.CollectionCreated -> translate(
            Res.string.native_activity_collection_created,
            collection(change.collection),
        )

        is ActivityChange.CollectionDeleted -> translate(
            Res.string.native_activity_collection_deleted,
            collection(change.collection),
        )

        is ActivityChange.Purged -> if (change.collection == null) {
            translate(Res.plurals.native_activity_purged, change.count, change.count)
        } else {
            translate(
                Res.plurals.native_activity_purged_from,
                change.count,
                change.count,
                collection(change.collection),
            )
        }

        is ActivityChange.Icon -> translate(
            if (change.removed) Res.string.native_activity_icon_removed else Res.string.native_activity_icon_changed,
        )

        is ActivityChange.Minimum -> translate(Res.string.native_activity_minimum, change.version.toString())

        ActivityChange.KeysUpdated -> translate(Res.string.native_activity_keys)
    }
}

private val ActivityChange.Device.Action.title
    get() = when (this) {
        ActivityChange.Device.Action.Added -> Res.string.native_activity_added_device
        ActivityChange.Device.Action.Removed -> Res.string.native_activity_removed_device
        ActivityChange.Device.Action.Lost -> Res.string.native_activity_lost_device
        ActivityChange.Device.Action.Cut -> Res.string.native_activity_cut_device
    }

private val ActivityChange.Access.title
    get() = when {
        revoked && level == GrantLevel.Edit -> Res.string.native_activity_revoke_edit
        revoked -> Res.string.native_activity_revoke_view
        level == GrantLevel.Edit -> Res.string.native_activity_grant_edit
        else -> Res.string.native_activity_grant_view
    }

private val ActivityChange.icon
    get() = when (this) {
        ActivityChange.Created -> Icons.Outlined.Lock
        is ActivityChange.Invited -> Icons.Outlined.PersonAdd
        is ActivityChange.Removed -> Icons.Outlined.PersonRemove
        is ActivityChange.Renamed -> Icons.Outlined.Edit
        is ActivityChange.Device -> action.icon
        is ActivityChange.Access -> if (revoked) Icons.Outlined.Block else Icons.Outlined.VpnKey
        is ActivityChange.CollectionCreated -> Icons.Outlined.Add
        is ActivityChange.CollectionDeleted, is ActivityChange.Purged -> Icons.Outlined.Delete
        is ActivityChange.Icon -> Icons.Outlined.Image
        is ActivityChange.Minimum -> Icons.Outlined.Update
        ActivityChange.KeysUpdated -> Icons.Outlined.Key
    }

private val ActivityChange.Device.Action.icon
    get() = when (this) {
        ActivityChange.Device.Action.Added -> Icons.Outlined.AddToQueue
        ActivityChange.Device.Action.Removed -> Icons.Outlined.PhonelinkOff
        ActivityChange.Device.Action.Lost -> Icons.Outlined.PhonelinkErase
        ActivityChange.Device.Action.Cut -> Icons.Outlined.LinkOff
    }
