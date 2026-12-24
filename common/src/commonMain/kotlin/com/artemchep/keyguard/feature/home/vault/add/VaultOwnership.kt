package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.map
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.PreparedOwnership
import com.artemchep.keyguard.feature.editor.ownershipPickerFlow
import com.artemchep.keyguard.feature.editor.prepareOwnership
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

internal suspend fun RememberStateFlowScope.prepareVaultOwnership(
    args: AddRoute.Args,
    dependencies: VaultEditorDependencies,
) = prepareOwnership(
    key = "new_item",
    profilesFlow = dependencies.getProfiles(),
    ciphersFlow = dependencies.getCiphers(),
    initialValue = args.initialValue?.let { value ->
        VaultOwnershipData(
            accountId = value.accountId,
            organizationId = value.organizationId,
            collectionIds = value.collectionIds,
            folder = value.folderId?.let(FolderInfo::Id) ?: FolderInfo.None,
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

internal suspend fun RememberStateFlowScope.produceOwnershipFlow(
    args: AddRoute.Args,
    prepared: PreparedOwnership<VaultOwnershipData>?,
    dependencies: VaultEditorDependencies,
): Pair<StateFlow<VaultOwnershipData>, Flow<AddState.Ownership>> {
    val ownershipHandle = (prepared ?: prepareVaultOwnership(args, dependencies)).bind(this)
    return ownershipHandle.stateSink to ownershipPickerFlow(
        ownershipFlow = ownershipHandle.stateSink.map { it.toRequest() },
        profilesFlow = ownershipHandle.profilesFlow,
        organizationsFlow = dependencies.getOrganizations(),
        collectionsFlow = dependencies.getCollections(),
        foldersFlow = dependencies.getFolders(),
        readOnly = args.ownershipRo,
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
