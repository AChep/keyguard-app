package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.map
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.ownershipHandle
import com.artemchep.keyguard.feature.editor.ownershipPickerFlow
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

internal suspend fun RememberStateFlowScope.produceOwnershipFlow(
    args: AddRoute.Args,
    getProfiles: GetProfiles,
    getOrganizations: GetOrganizations,
    getCollections: GetCollections,
    getFolders: GetFolders,
    getCiphers: GetCiphers,
): Pair<StateFlow<VaultOwnershipData>, Flow<AddState.Ownership>> {
    val ro = args.ownershipRo

    val ownershipHandle = ownershipHandle(
        key = "new_item",
        profilesFlow = getProfiles(),
        ciphersFlow = getCiphers(),
        initialValue = args.initialValue
            ?.let { value ->
                VaultOwnershipData(
                    accountId = value.accountId,
                    organizationId = value.organizationId,
                    collectionIds = value.collectionIds,
                    folder = kotlin.run {
                        val folderId = value.folderId
                        if (folderId != null) {
                            FolderInfo.Id(folderId)
                        } else {
                            FolderInfo.None
                        }
                    },
                )
            },
        factory = { accountId ->
            VaultOwnershipData(
                accountId = accountId,
                organizationId = null,
                collectionIds = emptySet(),
                folder = FolderInfo.None,
            )
        },
    )

    return ownershipHandle.stateSink to ownershipPickerFlow(
        ownershipFlow = ownershipHandle.stateSink.map { it.toRequest() },
        profilesFlow = ownershipHandle.profilesFlow,
        organizationsFlow = getOrganizations(),
        collectionsFlow = getCollections(),
        foldersFlow = getFolders(),
        readOnly = ro,
        onChange = { result ->
            val newState = VaultOwnershipData(
                accountId = result.accountId,
                organizationId = result.organizationId,
                collectionIds = result.collectionsIds,
                folder = result.folderId,
            )
            ownershipHandle.stateSink.value = newState
        },
    ) { ownership, ui ->
        val data = AddState.Ownership.Data(
            accountId = ownership.accountId,
            folderId = ownership.folder,
            organizationId = ownership.organizationId,
            collectionIds = ownership.collectionIds,
        )
        AddState.Ownership(
            data = data,
            ui = ui,
        )
    }
}

internal fun VaultOwnershipData.toRequest() = CreateRequest.Ownership2(
    accountId = accountId,
    folder = folder,
    organizationId = organizationId,
    collectionIds = collectionIds,
)
