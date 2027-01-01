package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountItems
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.NativeCollectionsCardState
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollectionsCard
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativeCollectionsNowFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeAccountItemsFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeSharingItemsFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeVaultHeroState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeVaultHeroFlow
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopyDiscard
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWaitingKit
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprints
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncStatus
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

internal class AccountNativeRows(
    val items: NativeAccountItems = NativeAccountItems(),
    val sharing: List<VaultViewItem> = emptyList(),
    val hero: NativeVaultHeroState? = null,
    val collections: NativeCollectionsCardState? = null,
)

/** Only platforms that offer native accounts resolve their services. */
internal class AccountNativeServices(
    private val host: NativeHostStatements,
    private val people: NativeAccountPeople,
    private val kit: NativeWaitingKit,
    private val discard: NativeKeptCopyDiscard,
    private val presence: NativeDevicePresence,
    private val sync: NativeSyncStatus,
    private val hasLinkedDevices: Flow<Boolean>,
    private val fingerprints: NativeVaultFingerprints,
    private val storage: NativeStorageUsage,
    private val getCollections: GetCollections,
    private val getCiphers: GetCiphers,
    private val dateFormatter: DateFormatter,
) {
    fun observe(
        detail: AccountDetail,
        actions: AccountDetailActions,
    ): Flow<AccountNativeRows> {
        val token = detail.token as? NativeAccountToken ?: return flowOf(AccountNativeRows())
        val id = token.id
        val tokenFlow = flowOf(token)
        return flow {
            // Share just for this visible collection. Leaving the screen stops both observations.
            coroutineScope {
                val peopleNow = people.peopleNow(id).shareIn(this, SharingStarted.Lazily, replay = 1)
                val presenceNow = presence.presence(id).shareIn(this, SharingStarted.Lazily, replay = 1)
                with(detail.binding) {
                    val items = nativeAccountItemsFlow(
                        actions = NativeAccountActions(
                            accountId = id,
                            people = people,
                            host = host,
                            kit = kit,
                            discard = discard,
                            formatDate = dateFormatter::formatDateTime,
                            confirmationRouteFactory = actions.confirmations,
                            peopleNow = peopleNow,
                            presence = presenceNow,
                            fingerprints = fingerprints,
                            storage = storage,
                            formatDay = dateFormatter::formatDate,
                        ),
                        tokenFlow = tokenFlow,
                    )
                    val sharing = nativeSharingItemsFlow(id, tokenFlow, peopleNow)
                    val collections = nativeCollectionsNowFlow(
                        accountId = id,
                        tokenFlow = tokenFlow,
                        people = peopleNow,
                        collections = getCollections(),
                        ciphers = getCiphers(),
                    ).map { nativeCollectionsCard(id, it, host, actions.confirmations) }
                    val hero = nativeVaultHeroFlow(
                        people = peopleNow,
                        snapshots = sync.status(id, presenceNow),
                        tokenFlow = tokenFlow,
                        hasLinkedDevices = hasLinkedDevices,
                        onSyncNow = actions::retry,
                    )
                    emitAll(combine(items, sharing, hero, collections, ::AccountNativeRows))
                }
            }
        }
    }
}
