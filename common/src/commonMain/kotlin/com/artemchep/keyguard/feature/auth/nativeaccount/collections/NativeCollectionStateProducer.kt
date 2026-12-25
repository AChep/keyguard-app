package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.RenameCollection
import com.artemchep.keyguard.common.usecase.SyncById
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountChanges
import com.artemchep.keyguard.feature.auth.nativeaccount.editNativeAccess
import com.artemchep.keyguard.feature.auth.nativeaccount.inviteNativePerson
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeCollectionId
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePersonName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTokenFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativePersonAvatar
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactory
import com.artemchep.keyguard.feature.home.vault.by
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingSubject
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.delete
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_collection_access_ended
import com.artemchep.keyguard.res.native_collection_deleted
import com.artemchep.keyguard.res.native_collection_only_you_title
import com.artemchep.keyguard.res.native_grant_title
import com.artemchep.keyguard.res.native_pair_invite_title
import com.artemchep.keyguard.res.native_people_access_plural
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.native_revoke_title
import com.artemchep.keyguard.res.rename
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeCollectionScreenState(
    accountId: String,
    collectionId: String,
): Loadable<NativeCollectionState> = with(currentKoinScope()) {
    produceNativeCollectionScreenState(
        accountId = accountId,
        collectionId = collectionId,
        db = get(),
        getCollections = get(),
        getCiphers = get(),
        people = get(),
        host = get(),
        renameCollection = get(),
        syncById = get(),
        dateFormatter = get(),
        confirmationRouteFactory = get(),
        vaultRouteFactory = get(),
    )
}

@Suppress("LongParameterList") // What the screen reads the collection with, and changes it with.
@Composable
internal fun produceNativeCollectionScreenState(
    accountId: String,
    collectionId: String,
    db: VaultDatabaseManager,
    getCollections: GetCollections,
    getCiphers: GetCiphers,
    people: NativeAccountPeople,
    host: NativeHostStatements,
    renameCollection: RenameCollection,
    syncById: SyncById,
    dateFormatter: DateFormatter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    vaultRouteFactory: VaultRouteFactory,
): Loadable<NativeCollectionState> = produceScreenState(
    initial = Loadable.Loading,
    key = "native_collection:$accountId:$collectionId",
    args = arrayOf(
        accountId,
        collectionId,
        db,
        getCollections,
        getCiphers,
        people,
        host,
        renameCollection,
        syncById,
        dateFormatter,
        confirmationRouteFactory,
        vaultRouteFactory,
    ),
) {
    val actions = NativeAccountActions(
        accountId = accountId,
        people = people,
        host = host,
        kit = null,
        discard = null,
        formatDate = dateFormatter::formatDateTime,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    nativeCollectionStateProducer(
        collectionId = collectionId,
        collections = nativeCollectionsNowFlow(
            accountId = accountId,
            tokenFlow = db.nativeTokenFlow(accountId),
            people = actions.peopleNow,
            collections = getCollections(),
            ciphers = getCiphers(),
        ),
        changes = NativeCollectionChanges(
            actions = actions,
            collections = getCollections().map { list -> list.filter { it.accountId == accountId } },
            rename = renameCollection,
            syncById = syncById,
        ),
        vaultRouteFactory = vaultRouteFactory,
    )
}

/**
 * The collection [collectionId] as the account's [collections] change, and the [changes] this
 * device makes. Where it is not one of them any more, the screen closes and says why, unless it
 * was deleted here; it keeps what it showed until then.
 */
internal fun RememberStateFlowScope.nativeCollectionStateProducer(
    collectionId: String,
    collections: Flow<NativeCollectionsNow?>,
    changes: NativeCollectionChanges,
    vaultRouteFactory: VaultRouteFactory,
): Flow<Loadable<NativeCollectionState>> {
    var closed = false
    return combine(collections.filterNotNull(), changes.state) { now, change -> now to change }
        .transform { (now, change) ->
            val collection = now.collections.firstOrNull { it.id.toString() == collectionId }
            if (collection != null) {
                emit(Loadable.Ok(nativeCollectionState(now, collection, changes, change, vaultRouteFactory)))
            } else if (!closed) {
                closed = true
                // The people and the rows change one after the other: only people read after the
                // collection is gone tell why.
                nativeCollectionClosedMessage(changes.actions.peopleNow.first(), collectionId)
                    // Read now: a deletion of this screen's own is known before the collection goes.
                    ?.takeUnless { changes.deleting }
                    ?.let { title -> message(ToastMessage(title = translate(title))) }
                navigatePopSelf()
            }
        }
}

/** Why the collection [collectionId] is not there, by the people as they are [now]; null where the account is gone. */
private fun nativeCollectionClosedMessage(
    now: NativePeopleNow,
    collectionId: String,
): StringResource? {
    val own = now.people.firstOrNull { it.isOwn }
        ?: return null
    val level = nativeCollectionId(collectionId)
        ?.takeIf { now.thisDevice?.stopped == false }
        ?.let { nativeCollectionLevel(it, own) }
    // The access outlives the collection: it is the collection that is gone.
    return if (level != null) {
        Res.string.native_collection_deleted
    } else {
        Res.string.native_collection_access_ended
    }
}

private suspend fun RememberStateFlowScope.nativeCollectionState(
    now: NativeCollectionsNow,
    collection: NativeReadCollection,
    changes: NativeCollectionChanges,
    change: NativeAccountChanges.State,
    vaultRouteFactory: VaultRouteFactory,
): NativeCollectionState {
    val count = collection.readers.size
    val itemsText = nativeCollectionItemsText(collection)
    return NativeCollectionState(
        name = collection.name,
        title = if (collection.shared) {
            translate(Res.plurals.native_people_access_plural, count, count)
        } else {
            translate(Res.string.native_collection_only_you_title)
        },
        // The items are what a deletion waits for.
        itemsText = if (change.syncing == collection.id) {
            translate(Res.string.generic_detail_pair, itemsText, translate(Res.string.syncstatus_status_syncing))
        } else {
            itemsText
        },
        onItems = if (collection.items != null) {
            // lambda
            {
                val route = vaultRouteFactory.by(collection = collection.row)
                navigate(NavigationIntent.NavigateToRoute(route))
            }
        } else {
            null
        },
        people = nativeCollectionPeople(now, collection, changes, change),
        onGiveAccess = if (now.signs) nativeGiveAccess(now, collection, changes) else null,
        actions = nativeCollectionMenu(now, collection, changes),
        busy = change.busy,
    )
}

/** Everyone who can read the [collection], each guest with a menu of levels where this device signs. */
private suspend fun RememberStateFlowScope.nativeCollectionPeople(
    now: NativeCollectionsNow,
    collection: NativeReadCollection,
    changes: NativeCollectionChanges,
    change: NativeAccountChanges.State,
): ImmutableList<NativeCollectionState.Person> {
    val names = nativeShownNames(now.people)
    return collection.readers
        .map { reader ->
            val person = reader.person
            val syncing = change.syncing == person.id
            NativeCollectionState.Person(
                id = person.id.toString(),
                name = names.getValue(person.id),
                avatar = nativePersonAvatar(person, nativePersonName(person)),
                badge = if (person.isOwn) translate(Res.string.native_people_you) else null,
                level = translate(if (syncing) Res.string.syncstatus_status_syncing else reader.level.title),
                levels = if (now.signs && !person.isHost && !syncing) {
                    nativeLevelMenu(collection.id, reader, changes)
                } else {
                    persistentListOf()
                },
            )
        }
        .toPersistentList()
}

/** What the access of the [reader] to the [collection] can change to: another level, or none. */
private fun RememberStateFlowScope.nativeLevelMenu(
    collection: Id,
    reader: NativeCollectionReader,
    changes: NativeCollectionChanges,
): ImmutableList<ContextItem> {
    fun change(
        level: GrantLevel?,
        takesAway: Boolean,
    ) = onClick {
        changes.run {
            val change = NativeAccessChange(collection, reader.person.id, level)
            changeNativeAccess(changes, change, takesAway)
        }
    }
    return buildContextItems {
        section {
            this += FlatItemAction(
                id = "edit",
                title = NativeCollectionLevel.Edit.title.wrap(),
                selected = reader.level == NativeCollectionLevel.Edit,
                onClick = if (reader.level != NativeCollectionLevel.Edit) {
                    change(GrantLevel.Edit, takesAway = false)
                } else {
                    // lambda
                    {}
                },
            )
            this += FlatItemAction(
                id = "view",
                title = NativeCollectionLevel.View.title.wrap(),
                selected = reader.level == NativeCollectionLevel.View,
                onClick = if (reader.level != NativeCollectionLevel.View) {
                    change(GrantLevel.View, takesAway = true)
                } else {
                    // lambda
                    {}
                },
            )
        }
        section {
            this += FlatItemAction(
                id = "revoke",
                icon = Icons.Outlined.PersonRemove,
                title = Res.string.native_revoke_title.wrap(),
                danger = true,
                onClick = change(level = null, takesAway = true),
            )
        }
    }
}

/** Gives access to people who have none; where everyone has it, invites another person into the account. */
private fun RememberStateFlowScope.nativeGiveAccess(
    now: NativeCollectionsNow,
    collection: NativeReadCollection,
    changes: NativeCollectionChanges,
): FlatItemAction {
    val actions = changes.actions
    val readers = collection.readers.mapTo(HashSet()) { it.person.id }
    val everyone = now.people.all { !it.active || it.id in readers }
    return FlatItemAction(
        id = if (everyone) "invite" else "grant",
        icon = Icons.Outlined.PersonAdd,
        title = if (everyone) {
            Res.string.native_pair_invite_title.wrap()
        } else {
            Res.string.native_grant_title.wrap()
        },
        onClick = onClick {
            changes.run {
                if (everyone) {
                    inviteNativePerson(actions.accountId, actions.confirmationRouteFactory)
                } else {
                    editNativeAccess(
                        accountId = actions.accountId,
                        host = actions.host,
                        factory = actions.confirmationRouteFactory,
                        subject = NativeSharingSubject.Collection(collection.id),
                    )
                }
            }
        },
    )
}

/** Renames the [collection], where this device's person can edit it, and deletes it, where it signs. */
private fun RememberStateFlowScope.nativeCollectionMenu(
    now: NativeCollectionsNow,
    collection: NativeReadCollection,
    changes: NativeCollectionChanges,
): ImmutableList<ContextItem> {
    // A row is read-only on a device without the collection's key too.
    val edits = now.active && !now.tooOld && collection.ownLevel != NativeCollectionLevel.View &&
        !collection.row.readOnly
    return buildContextItems {
        section {
            if (edits && collection.named) {
                this += FlatItemAction(
                    id = "rename",
                    icon = Icons.Outlined.Edit,
                    title = Res.string.rename.wrap(),
                    onClick = onClick {
                        changes.run { renameNativeCollection(changes, collection.row) }
                    },
                )
            }
        }
        section {
            if (now.signs) {
                this += FlatItemAction(
                    id = "delete",
                    icon = Icons.Outlined.Delete,
                    title = Res.string.delete.wrap(),
                    danger = true,
                    onClick = onClick {
                        changes.run { deleteNativeCollection(changes, collection.id) }
                    },
                )
            }
        }
    }
}
