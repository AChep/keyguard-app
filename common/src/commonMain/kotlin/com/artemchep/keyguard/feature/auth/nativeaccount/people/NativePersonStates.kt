// One file for how each person of a native account maps to a block of the people screen.
package com.artemchep.keyguard.feature.auth.nativeaccount.people

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonRemove
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountChanges
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeDeviceRow
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeOwnDevices
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeRemoval
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.NativeCollectionRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollectionLevel
import com.artemchep.keyguard.feature.auth.nativeaccount.confirmNativeRemoval
import com.artemchep.keyguard.feature.auth.nativeaccount.grantNativeAccess
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeCollectionId
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeCutActions
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceDropdown
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceOrder
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceState
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeOwnDeviceStates
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePersonName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeRenameItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_grant_title
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.native_person_access_all
import com.artemchep.keyguard.res.native_person_access_edit
import com.artemchep.keyguard.res.native_person_access_view
import com.artemchep.keyguard.res.native_person_no_access
import com.artemchep.keyguard.res.native_person_owner
import com.artemchep.keyguard.res.native_person_remove_title
import com.artemchep.keyguard.res.native_person_removed
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

/**
 * What each person's block is built with: the screen's [changes] and the [change] under way, how
 * this device reaches the devices ([presence]), and the [collections] there are. Below the
 * account's minimum version, [tooOld], nothing that signs is offered.
 */
internal class NativePeopleContext(
    val changes: NativeAccountChanges,
    val change: NativeAccountChanges.State,
    val presence: Map<Id, NativePeerPresence>,
    val names: Map<Id, String>,
    val collections: List<DCollection>,
    val tooOld: Boolean,
)

/** A guest's block, and the guest's active devices in it, whose presence the header counts. */
internal class NativeGuestBlock(
    val person: NativeAccountPeopleState.Person,
    val activeDevices: List<KeyguardDevicesState.Device>,
)

/**
 * This device's person, with their devices as the devices screen maps them: the same rows and
 * menus, this device first. The host can change their own shared name.
 */
internal suspend fun RememberStateFlowScope.nativeYou(
    context: NativePeopleContext,
    person: NativePerson,
    own: NativeOwnDevices,
): NativeAccountPeopleState.Person {
    val states = nativeOwnDeviceStates(context.changes, context.change, own, context.presence)
    return nativePersonState(
        person = person,
        text = nativePersonAccessText(person, context.collections),
        dropdown = if (own.signs && !context.change.busy && person.nameId != null) {
            persistentListOf(nativeRenameItem(context.changes, person))
        } else {
            persistentListOf()
        },
        devices = listOf(states.thisDevice) + states.others + states.removed,
    )
}

/**
 * A guest, with what they may read and their devices: the active ones with how this device
 * reaches them, then the removed ones. An active guest's menu gives access, opens what they may
 * read and removes them, and even a device they removed can be cut off; a removed guest offers
 * nothing, and nobody does while a change is under way.
 */
internal suspend fun RememberStateFlowScope.nativeGuestBlock(
    context: NativePeopleContext,
    person: NativePerson,
): NativeGuestBlock {
    val signs = person.active && !context.tooOld && !context.change.busy
    val (active, removed) = person.devices
        .map { device ->
            NativeDeviceRow(
                device = device.id,
                isThis = false,
                active = device.active && person.active,
                actions = if (signs) device.nativeCutActions(isHost = true) else emptyList(),
                removal = device.removal,
                signs = false,
                label = device.label,
                platform = device.platform,
            )
        }
        .sortedWith(nativeDeviceOrder)
        .partition { it.active }
    suspend fun rows(devices: List<NativeDeviceRow>) = devices.map { row ->
        nativeDeviceState(
            accountId = context.changes.actions.accountId.takeUnless { context.change.busy },
            row = row,
            presence = context.presence[row.device],
            dropdown = nativeDeviceDropdown(context.changes, row),
            syncing = context.change.syncing == row.device,
        )
    }
    val activeDevices = rows(active)
    val state = nativePersonState(
        person = person,
        shownName = context.names[person.id],
        text = nativePersonAccessText(person, context.collections),
        dropdown = if (signs) nativeGuestDropdown(context, person) else persistentListOf(),
        devices = activeDevices + rows(removed),
        syncing = context.change.syncing == person.id,
    )
    return NativeGuestBlock(
        person = state,
        activeDevices = activeDevices,
    )
}

private suspend fun RememberStateFlowScope.nativePersonState(
    person: NativePerson,
    text: String?,
    dropdown: ImmutableList<ContextItem>,
    devices: List<KeyguardDevicesState.Device>,
    syncing: Boolean = false,
    shownName: String? = null,
): NativeAccountPeopleState.Person {
    val name = nativePersonName(person)
    val avatar = nativePersonAvatar(person, name)
    return NativeAccountPeopleState.Person(
        id = person.id.toString(),
        name = shownName ?: name,
        initials = avatar.initials,
        accentSeed = avatar.accentSeed,
        badge = if (syncing) translate(Res.string.syncstatus_status_syncing) else nativePersonBadge(person),
        text = text,
        dropdown = dropdown,
        devices = devices.toPersistentList(),
    )
}

/** "You" for this device's person, the host's role for the host, and that a person was removed. */
private suspend fun RememberStateFlowScope.nativePersonBadge(person: NativePerson): String? = when {
    !person.active -> translate(Res.string.native_person_removed)
    person.isOwn -> translate(Res.string.native_people_you)
    person.isHost -> translate(Res.string.native_person_owner)
    else -> null
}

/**
 * What [person] may read: the highest live grant on each of the [collections] there is, a line
 * each; a guest with no grant left says so. The host reads every collection.
 * Nothing for a person removed.
 */
private suspend fun RememberStateFlowScope.nativePersonAccessText(
    person: NativePerson,
    collections: List<DCollection>,
): String? = when {
    !person.active -> null
    person.isHost -> translate(Res.string.native_person_access_all)
    else -> nativeGuestAccessText(person, collections)
}

private suspend fun RememberStateFlowScope.nativeGuestAccessText(
    person: NativePerson,
    collections: List<DCollection>,
): String {
    val names = collections.associate { it.id to it.name }
    val access = person.grants
        .filter { it.live }
        .groupBy { it.collection.toString() }
        .mapNotNull { (collection, grants) ->
            val name = names[collection] ?: return@mapNotNull null
            val level = if (grants.any { it.level == GrantLevel.Edit }) GrantLevel.Edit else GrantLevel.View
            nativeAccessText(name, level)
        }
    return access
        .ifEmpty { listOf(translate(Res.string.native_person_no_access)) }
        .joinToString(separator = "\n")
}

/** For example "Family: can edit". */
private suspend fun RememberStateFlowScope.nativeAccessText(
    collection: String,
    level: GrantLevel,
): String {
    val res = when (level) {
        GrantLevel.Edit -> Res.string.native_person_access_edit
        GrantLevel.View -> Res.string.native_person_access_view
    }
    return translate(res, collection)
}

/**
 * The host's menu of an active guest: rename them, give access, where the account has a collection; open each
 * collection they can read, where their level changes; and remove the person, which shows its
 * preview first ([confirmNativeRemoval]).
 */
private suspend fun RememberStateFlowScope.nativeGuestDropdown(
    context: NativePeopleContext,
    person: NativePerson,
): ImmutableList<ContextItem> {
    val changes = context.changes
    val actions = changes.actions
    return buildContextItems {
        if (person.nameId != null) {
            this += nativeRenameItem(changes, person)
        }
        if (context.collections.isNotEmpty()) {
            this += FlatItemAction(
                id = "grant",
                icon = Icons.Outlined.KeyguardCollection,
                title = Res.string.native_grant_title.wrap(),
                onClick = onClick {
                    changes.run {
                        grantNativeAccess(
                            accountId = actions.accountId,
                            person = person.id,
                            host = actions.host,
                            confirmationRouteFactory = actions.confirmationRouteFactory,
                        )
                    }
                },
            )
        }
        section {
            this += nativeGuestCollections(context, person)
        }
        section {
            this += FlatItemAction(
                id = "remove",
                icon = Icons.Outlined.PersonRemove,
                title = Res.string.native_person_remove_title.wrap(),
                danger = true,
                onClick = onClick {
                    changes.run { confirmNativeRemoval(changes, NativeRemoval.RemovePerson(person.id)) }
                },
            )
        }
    }
}

/**
 * The collections the guest [person] can read, by name, each once with their highest level. One
 * opens its screen: the level changes there, however many grants give it.
 */
private fun RememberStateFlowScope.nativeGuestCollections(
    context: NativePeopleContext,
    person: NativePerson,
): List<FlatItemAction> = context.collections
    .sortedWith(StringComparatorIgnoreCase<DCollection> { it.name }.thenBy { it.id })
    .mapNotNull { collection ->
        val level = nativeCollectionId(collection.id)
            ?.let { nativeCollectionLevel(it, person) }
            ?: return@mapNotNull null
        FlatItemAction(
            id = "collection.${collection.id}",
            title = TextHolder.Value(collection.name),
            text = level.title.wrap(),
            trailing = { ChevronIcon() },
            onClick = {
                val route = NativeCollectionRoute(context.changes.actions.accountId, collection.id)
                navigate(NavigationIntent.NavigateToRoute(route))
            },
        )
    }
