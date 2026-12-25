package com.artemchep.keyguard.feature.auth.nativeaccount.people

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.SyncById
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountChanges
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeOwnDevices
import com.artemchep.keyguard.feature.auth.nativeaccount.inviteNativePerson
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDevicesHeader
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDevicesNowFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeHosts
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeOwnDevices
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePeopleInOrder
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTokenFlow
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_account_too_old
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeAccountPeopleScreenState(accountId: String): Loadable<NativeAccountPeopleState> =
    with(currentKoinScope()) {
        produceNativeAccountPeopleScreenState(
            accountId = accountId,
            db = get(),
            getCollections = get(),
            people = get(),
            host = get(),
            presence = get(),
            syncById = get(),
            dateFormatter = get(),
            confirmationRouteFactory = get(),
        )
    }

@Suppress("LongParameterList") // What the screen reads the account with, and changes it with.
@Composable
internal fun produceNativeAccountPeopleScreenState(
    accountId: String,
    db: VaultDatabaseManager,
    getCollections: GetCollections,
    people: NativeAccountPeople,
    host: NativeHostStatements,
    presence: NativeDevicePresence,
    syncById: SyncById,
    dateFormatter: DateFormatter,
    confirmationRouteFactory: ConfirmationRouteFactory,
): Loadable<NativeAccountPeopleState> = produceScreenState(
    initial = Loadable.Loading,
    key = "native_account_people:$accountId",
    args = arrayOf(
        accountId,
        db,
        getCollections,
        people,
        host,
        presence,
        syncById,
        dateFormatter,
        confirmationRouteFactory,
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
        presence = presence.presence(accountId),
    )
    val tokenFlow = db.nativeTokenFlow(accountId)
    nativeAccountPeopleStateProducer(
        changes = NativeAccountChanges(
            actions = actions,
            collections = getCollections().map { list -> list.filter { it.accountId == accountId } },
            syncById = syncById,
        ),
        tokenFlow = tokenFlow,
    )
}

/**
 * Show people and their devices only to an active host device of a shareable account. The screen
 * waits for the local device before checking that role.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun RememberStateFlowScope.nativeAccountPeopleStateProducer(
    changes: NativeAccountChanges,
    tokenFlow: Flow<NativeAccountToken?>,
): Flow<Loadable<NativeAccountPeopleState>> = tokenFlow
    .distinctUntilChanged()
    .flatMapLatest { token ->
        if (token == null) return@flatMapLatest flowOf(Loadable.Loading)
        var previous: NativePeopleBlocks? = null
        combine(
            nativeDevicesNowFlow(changes.actions),
            changes.collections.distinctUntilChanged(),
            changes.state,
        ) { now, collectionList, change ->
            if (!nativeHosts(token, now.people)) {
                return@combine Loadable.Ok(NativeAccountPeopleState.Empty)
            }
            val own = nativeOwnDevices(token, now.people, now.thisDevice)
                ?: return@combine Loadable.Loading
            val context = NativePeopleContext(
                changes = changes,
                change = change,
                presence = now.presence,
                names = previous?.takeIf { it.people === now.people }?.context?.names ?: nativeShownNames(now.people),
                collections = collectionList,
                tooOld = own.tooOld,
            )
            val blocks = NativePeopleBlocks(context, now.people, own)
            val cached = previous?.takeIf { it.matches(blocks) }
            val state = nativeAccountPeopleState(blocks, cached)
            previous = blocks
            Loadable.Ok(state)
        }
    }

/** Only presence changes can reuse menus. A new token also starts a new subscription. */
private class NativePeopleBlocks(
    val context: NativePeopleContext,
    val people: List<NativePerson>,
    val own: NativeOwnDevices,
) {
    val guests = mutableMapOf<Id, NativeGuestBlock>()
    var owner: NativeAccountPeopleState.Person? = null

    fun matches(other: NativePeopleBlocks) = people === other.people &&
        context.collections === other.context.collections && context.change == other.context.change &&
        own == other.own
}

private suspend fun RememberStateFlowScope.nativeAccountPeopleState(
    blocks: NativePeopleBlocks,
    cached: NativePeopleBlocks?,
): NativeAccountPeopleState {
    val context = blocks.context
    val own = blocks.own
    val ordered = nativePeopleInOrder(blocks.people)
    fun unchanged(person: NativePerson) = cached != null && person.devices.all {
        context.presence[it.id] == cached.context.presence[it.id]
    }
    val you = ordered.firstOrNull { it.isOwn }?.let { person ->
        cached?.owner?.takeIf { unchanged(person) } ?: nativeYou(context, person, own)
    }
    blocks.owner = you
    suspend fun block(person: NativePerson): NativeGuestBlock {
        val old = cached?.guests?.get(person.id)?.takeIf { unchanged(person) }
        val block = old ?: nativeGuestBlock(context, person)
        blocks.guests[person.id] = block
        return block
    }
    val (active, removed) = ordered.filterNot { it.isOwn }.partition { it.active }
    val guests = active.map { block(it) }
    val former = removed.map { block(it).person }
    // How this device reaches the guests' devices.
    val guestDevices = guests.flatMap { it.activeDevices }
    val changes = context.changes
    val accountId = changes.actions.accountId
    val confirmationRouteFactory = changes.actions.confirmationRouteFactory
    return NativeAccountPeopleState(
        header = if (guestDevices.isNotEmpty()) nativeDevicesHeader(guestDevices) else null,
        people = (listOfNotNull(you) + guests.map { it.person }).toPersistentList(),
        removed = former.toPersistentList(),
        notes = if (context.tooOld) {
            persistentListOf(SimpleNote(translate(Res.string.native_account_too_old), SimpleNote.Type.ERROR))
        } else {
            persistentListOf()
        },
        onInvite = if (context.tooOld) {
            null
        } else {
            onClick {
                changes.run { inviteNativePerson(accountId, confirmationRouteFactory) }
            }
        },
        busy = context.change.busy,
    )
}
