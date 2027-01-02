package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.di.LocalVaultSessionId
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeDeviceName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigateToDetail
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDeviceRecord
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceTransfers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeOutgoing
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePersonUsage
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSending
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeTransferPeer
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.native_sending_device_removal
import com.artemchep.keyguard.res.native_sending_other_vault
import com.artemchep.keyguard.res.native_sending_person_removal
import com.artemchep.keyguard.res.native_sending_protected
import com.artemchep.keyguard.res.native_sending_revocation
import com.artemchep.keyguard.res.native_transfer_reset
import com.artemchep.keyguard.res.native_transfer_usage
import com.artemchep.keyguard.res.native_transfer_usage_own
import com.artemchep.keyguard.res.untitled
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.currentKoinScope

private const val PAGE_SIZE = 30

@Composable
internal fun produceNativeTransferState(route: NativeTransferRoute): NativeTransferState = with(currentKoinScope()) {
    val sessionId = LocalVaultSessionId.current ?: return@with NativeTransferState.Unavailable
    val people = get<NativeAccountPeople>()
    val transfers = get<NativeDeviceTransfers>()
    val dates = get<DateFormatter>()
    produceScreenState<NativeTransferState>(
        initial = NativeTransferState.Loading,
        key = "native_transfer:${route.kind}",
        args = arrayOf(route, sessionId, people, transfers, dates),
    ) {
        nativeTransferStates(route, people, transfers, dates) {
            navigateToDetail(NativeTransferRoute.ROUTER_NAME, it)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun RememberStateFlowScope.nativeTransferStates(
    route: NativeTransferRoute,
    people: NativeAccountPeople,
    transfers: NativeDeviceTransfers,
    dates: DateFormatter,
    open: (VaultViewRoute) -> Unit,
): Flow<NativeTransferState> {
    val peer = NativeTransferPeer(route.accountId, route.local, route.device)
    val retry = MutableStateFlow(0)
    val limit = MutableStateFlow(PAGE_SIZE)
    return retry.flatMapLatest {
        people.deviceRecord(route.accountId, route.device).flatMapLatest device@{ record ->
            if (record == null || !record.syncs || record.local.id != route.local) {
                return@device flowOf(NativeTransferState.Unavailable)
            }
            val person = if (record.person.isOwn) {
                translate(Res.string.native_people_you)
            } else {
                nativeShownNames(record.people, includeRemoved = true)[record.person.id] ?: shortId(record.person.id)
            }
            when (route.kind) {
                NativeTransferRoute.Kind.Limits -> transfers.usage(peer).map { usage ->
                    if (usage == null) {
                        NativeTransferState.Unavailable
                    } else {
                        limitsState(usage, usageTitle(person, record.person.isOwn), dates)
                    }
                }

                NativeTransferRoute.Kind.Sending -> limit.flatMapLatest { transfers.sending(peer, it) }.map { sending ->
                    if (sending == null) {
                        NativeTransferState.Unavailable
                    } else {
                        sendingState(route.accountId, record, person, sending, open) { limit.update { it + PAGE_SIZE } }
                    }
                }
            }
        }.buffer(0).onStart<NativeTransferState> { emit(NativeTransferState.Loading) }
            .catch { emit(NativeTransferState.Failed { retry.update { it + 1 } }) }
    }.flowOn(Dispatchers.Default)
}

internal fun NativeOutgoing.summary() = NativeTransferState.Summary(count, oldest, includesRemoval)

private suspend fun RememberStateFlowScope.sendingState(
    accountId: String,
    record: NativeDeviceRecord,
    person: String,
    sending: NativeSending,
    open: (VaultViewRoute) -> Unit,
    showMore: () -> Unit,
): NativeTransferState.Sending {
    val device = record.device
    val platform = device.platform.orEmpty()
    val outgoing = sending.outgoing
    val vault = listOf(
        NativeTransferState.VaultChange(Res.string.native_sending_device_removal, outgoing.deviceRemovals),
        NativeTransferState.VaultChange(Res.string.native_sending_person_removal, outgoing.personRemovals),
        NativeTransferState.VaultChange(Res.string.native_sending_revocation, outgoing.revocations),
        NativeTransferState.VaultChange(Res.string.native_sending_other_vault, outgoing.otherStatements),
    ).filter { it.count > 0 }
    val items = sending.items.map { item ->
        val title = when {
            item.reprompt -> translate(Res.string.native_sending_protected)
            item.name.isNullOrBlank() -> translate(Res.string.untitled)
            else -> item.name
        }
        NativeTransferState.Item(
            id = item.id,
            collectionId = item.collectionId,
            title = title,
            type = item.type,
            collection = item.collection,
            count = item.count,
            open = { open(VaultViewRoute(item.id, accountId, expectedCollectionId = item.collectionId)) },
        )
    }
    return NativeTransferState.Sending(
        device = nativeDeviceName(device.label, device.id),
        platform = platform,
        subtitle = deviceSubtitle(person, platform),
        summary = outgoing.summary(),
        items = items.toImmutableList(),
        otherCount = sending.otherChanges,
        vault = vault.toImmutableList(),
        showMore = showMore.takeIf { sending.hasMore },
    )
}

internal suspend fun RememberStateFlowScope.usageTitle(
    person: String,
    own: Boolean,
): String =
    if (own) translate(Res.string.native_transfer_usage_own) else translate(Res.string.native_transfer_usage, person)

internal suspend fun RememberStateFlowScope.limitsState(
    usage: NativePersonUsage,
    title: String,
    dates: DateFormatter,
): NativeTransferState.Limits {
    val amounts = usage.amounts.map { amount ->
        NativeTransferState.Amount(amount.kind, amount.used, amount.limit)
    }
    val (received, sent) = amounts.partition {
        when (it.kind) {
            IntakeKind.Statements, IntakeKind.Entries -> true
            IntakeKind.Answers, IntakeKind.BlobRanges -> false
        }
    }
    val reset = usage.reset.toLocalDateTime(TimeZone.currentSystemDefault())
    return NativeTransferState.Limits(
        title = title,
        reset = translate(
            Res.string.native_transfer_reset,
            dates.formatTimeShort(reset.time),
            dates.formatDateMedium(reset.date),
        ),
        resetAt = usage.reset,
        received = received.toImmutableList(),
        sent = sent.toImmutableList(),
    )
}
